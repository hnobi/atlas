package atlas.adapters.http;

import atlas.application.RefusedException;
import atlas.domain.InvalidInputException;
import atlas.ingestion.Problem;
import jakarta.servlet.MultipartConfigElement;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;
import tools.jackson.databind.json.JsonMapper;

/** Turns every failure into the same JSON shape, without repeating input data or internal details. */
@RestControllerAdvice
final class ApiErrors {
  /**
   * One reason a file set was refused. Rows count from 1 after the header. The original row is that of the export, if
   * the file was made from one in another layout.
   */
  record ProblemView(String code, @Nullable String file, @Nullable Integer row, @Nullable Integer line,
      @Nullable String field, String message, @Nullable Integer originalRow) {
    static ProblemView of(Problem p) {
      return of(p, Map.of());
    }

    static ProblemView of(Problem p, Map<String, List<Integer>> origins) {
      List<Integer> rows = p.file() == null || p.row() == null ? null : origins.get(p.file());
      return new ProblemView(p.code().name(), p.file(), p.row(), p.line(), p.column(), p.message(),
          rows == null ? null : rows.get(p.row() - 1));
    }
  }

  /** The file, row and field are those of the first problem. The list has them all. */
  record ErrorView(String code, @Nullable String file, @Nullable Integer row, @Nullable String field, String message,
      String traceId, @Nullable List<ProblemView> problems) {}

  private static final Logger LOG = LoggerFactory.getLogger(ApiErrors.class);
  private static final long MEGABYTE = 1024 * 1024;

  private final MultipartConfigElement uploads;

  ApiErrors(MultipartConfigElement uploads) {
    this.uploads = uploads;
  }

  @ExceptionHandler
  ResponseEntity<ErrorView> refused(RefusedException e) {
    HttpStatus status = switch (e.kind()) {
      case NOT_FOUND -> HttpStatus.NOT_FOUND;
      case FORBIDDEN -> HttpStatus.FORBIDDEN;
      case CONFLICT -> HttpStatus.CONFLICT;
      case REJECTED -> HttpStatus.UNPROCESSABLE_CONTENT;
      case STALE -> HttpStatus.PRECONDITION_FAILED;
      case TOO_MANY -> HttpStatus.TOO_MANY_REQUESTS;
    };
    if (e.problems().isEmpty()) {
      return error(status, e.code(), e.getMessage());
    }
    Problem first = e.problems().getFirst();
    return ResponseEntity.status(status).body(new ErrorView(e.code(), first.file(), first.row(), first.column(),
        e.getMessage(), TraceFilter.current(), e.problems().stream().map(ProblemView::of).toList()));
  }

  @ExceptionHandler
  ResponseEntity<ErrorView> badRequest(InvalidInputException e) {
    return error(HttpStatus.BAD_REQUEST, "BAD_REQUEST", e.getMessage());
  }

  @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class})
  ResponseEntity<ErrorView> unreadable(Exception e) {
    return error(HttpStatus.BAD_REQUEST, "BAD_REQUEST", "The request has a missing, unknown or malformed value");
  }

  @ExceptionHandler
  ResponseEntity<ErrorView> tooLarge(MaxUploadSizeExceededException e) {
    return error(HttpStatus.CONTENT_TOO_LARGE, "CONTENT_TOO_LARGE", "One upload may have at most "
        + uploads.getMaxRequestSize() / MEGABYTE + " MB, and one file in it " + uploads.getMaxFileSize() / MEGABYTE + " MB");
  }

  @ExceptionHandler
  ResponseEntity<ErrorView> other(Exception e) {
    if (e instanceof ErrorResponse known && known.getStatusCode().is4xxClientError()) {
      HttpStatusCode status = known.getStatusCode();
      HttpStatus named = HttpStatus.resolve(status.value());
      return error(status, named == null ? "BAD_REQUEST" : named.name(), "The request was not accepted");
    }
    if (e instanceof MultipartException) {
      return error(HttpStatus.BAD_REQUEST, "BAD_REQUEST", "The upload could not be read");
    }
    // The type and place only: the message could contain input data.
    StackTraceElement[] stack = e.getStackTrace();
    LOG.error("{} at {}", e.getClass().getName(), stack.length == 0 ? "unknown" : stack[0]);
    return error(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "Something failed here. Quote the trace ID");
  }

  private static ResponseEntity<ErrorView> error(HttpStatusCode status, String code, String message) {
    return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).body(view(code, message));
  }

  private static ErrorView view(String code, String message) {
    return new ErrorView(code, null, null, null, message, TraceFilter.current(), null);
  }

  /** For refusals made before a request reaches a controller. */
  static void write(HttpServletResponse response, JsonMapper json, HttpStatus status, String code, String message)
      throws IOException {
    response.setStatus(status.value());
    response.setContentType(MediaType.APPLICATION_JSON_VALUE);
    response.getOutputStream().write(json.writeValueAsBytes(view(code, message)));
  }
}
