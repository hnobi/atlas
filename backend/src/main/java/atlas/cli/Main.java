package atlas.cli;

import atlas.application.BatchSession;
import atlas.application.Build;
import atlas.application.MappingService;
import atlas.application.Method;
import atlas.application.Methods;
import atlas.application.Outcome;
import atlas.application.RefusedException;
import atlas.application.Replay;
import atlas.domain.Close;
import atlas.domain.CloseResult;
import atlas.domain.DataStatus;
import atlas.domain.InvalidInputException;
import atlas.ingestion.CloseInput;
import atlas.ingestion.InputFiles;
import atlas.ingestion.JsonBookReader;
import atlas.ingestion.SourceFile;
import atlas.integration.Mapping;
import atlas.integration.Reading;
import atlas.ingestion.ValidationResult;
import atlas.report.ReportWriter;
import atlas.report.ValidationWriter;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** Calculates a book file or validates a batch set. Reports go to stdout, the input digest to stderr. */
public final class Main {
  private static final String USAGE = "Usage: atlas <book.json>, atlas validate [--preview] <manifest.json>"
      + ""
      + ", atlas preview-mapping <mapping.json> <export.csv>, atlas close <manifest.json> or atlas replay <manifest.json> <manifest.json>...."
      + " Validate, close and replay take --method 2 as their first option and otherwise use method 1. "
      + StoreCommands.USAGE;

  static final int READY = 0;
  static final int BLOCKED = 1;
  static final int INVALID = 2;
  /** Our fault, not the input's. The JVM would exit 1 by default, which would read as BLOCKED. */
  static final int INTERNAL_ERROR = 3;

  private Main() {}

  public static void main(String[] args) {
    PrintStream out = new PrintStream(new FileOutputStream(FileDescriptor.out), false, StandardCharsets.UTF_8);
    PrintStream err = new PrintStream(new FileOutputStream(FileDescriptor.err), true, StandardCharsets.UTF_8);
    int exit = INTERNAL_ERROR;
    try {
      exit = run(args, out, err);
    } finally {
      System.exit(exit); // Even if reporting the failure fails, for example when memory is exhausted.
    }
  }

  static int run(String[] args, PrintStream out, PrintStream err) {
    return run(args, System.getenv(), out, err);
  }

  static int run(String[] args, Map<String, String> environment, PrintStream out, PrintStream err) {
    int exit;
    try {
      exit = dispatch(args, environment, out, err);
    } catch (InvalidInputException | RefusedException e) {
      out.print(ReportWriter.invalid(e.getMessage()));
      exit = INVALID;
    } catch (RuntimeException | Error e) {
      e.printStackTrace(err);
      return INTERNAL_ERROR;
    }
    // PrintStream hides write failures, and a lost report must not look like a success.
    if (out.checkError()) {
      err.println("Could not write the report");
      return INTERNAL_ERROR;
    }
    return exit;
  }

  private static int dispatch(
      String[] args, Map<String, String> environment, PrintStream out, PrintStream err) {
    if (args.length > 0 && StoreCommands.NAMES.contains(args[0])) {
      return new StoreCommands(environment, out)
          .run(args[0], List.of(args).subList(1, args.length), logDigest(err));
    }
    List<String> rest = List.of(args).subList(Math.min(1, args.length), args.length);
    boolean chosen = rest.size() >= 2 && rest.getFirst().equals("--method");
    require(!chosen || rest.get(1).matches("[1-9][0-9]{0,2}"));
    Method method = Methods.RELEASED.choose(chosen ? Integer.parseInt(rest.get(1)) : Methods.FIRST);
    rest = rest.subList(chosen ? 2 : 0, rest.size());
    return switch (args.length == 0 ? "" : args[0]) {
      case "validate" -> validate(method, rest, out, err);
      case "close" -> closeBatches(method, rest, out, err);
      case "preview-mapping" -> previewMapping(rest, out, err);
      case "replay" -> replay(method, rest, out, err);
      default -> {
        require(args.length == 1);
        yield close(args[0], out, err);
      }
    };
  }

  private static int close(String name, PrintStream out, PrintStream err) {
    SourceFile file = SourceFile.read(path(name));
    logDigest(err).accept(file.sha256());
    CloseInput input = JsonBookReader.read(file.content());
    CloseResult result = Close.run(input.book(), input.control(), input.policy(), input.external());
    out.print(ReportWriter.report(result, file.sha256(), Build.version()));
    return result.dataStatus() == DataStatus.BLOCKED ? BLOCKED : READY;
  }

  private static int validate(Method method, List<String> args, PrintStream out, PrintStream err) {
    boolean preview = args.size() == 2 && args.getFirst().equals("--preview");
    require(args.size() == 1 || preview);
    Path path = path(args.getLast());
    SourceFile manifest = SourceFile.read(path);
    logDigest(err).accept(manifest.sha256());
    ValidationResult result =
        method.validate(manifest, InputFiles.in(path.toAbsolutePath().getParent()), true);
    out.print(ValidationWriter.report(result, manifest.sha256(), Build.version(), preview));
    return result.accepted() ? READY : INVALID;
  }

  /** Shows how a mapping reads an export. Nothing is stored, and no database is needed. */
  private static int previewMapping(List<String> args, PrintStream out, PrintStream err) {
    require(args.size() == 2);
    Mapping mapping = MappingService.read(path(args.getFirst()));
    InvalidInputException.require(!mapping.identifies(),
        "This mapping looks instruments up, so it can only be tried in the browser");
    SourceFile export = SourceFile.read(path(args.getLast()));
    logDigest(err).accept(export.sha256());
    Reading reading = Reading.of(mapping, export, Reading.Context.NONE);
    out.print(ValidationWriter.reading(mapping, reading, export.sha256()));
    return reading.rejected().isEmpty() ? READY : INVALID;
  }

  /** Calculates only an accepted set. Otherwise the output is the validation report, with no figures. */
  private static int closeBatches(Method method, List<String> args, PrintStream out, PrintStream err) {
    require(args.size() == 1);
    BatchSession session = BatchSession.run(method, path(args.getFirst()), logDigest(err));
    out.print(ReportWriter.render(session.report()));
    return exitCode(session.outcome());
  }

  private static int replay(Method method, List<String> args, PrintStream out, PrintStream err) {
    require(args.size() >= 2);
    Replay.Result result = Replay.run(method, args.stream().map(Main::path).toList(), logDigest(err));
    out.print(ReportWriter.render(result.report()));
    return exitCode(result.outcome());
  }

  private static int exitCode(Outcome outcome) {
    return switch (outcome) {
      case READY -> READY;
      case BLOCKED -> BLOCKED;
      case INVALID -> INVALID;
    };
  }

  /** Called before parsing, so a rejected file can be identified too. */
  private static Consumer<String> logDigest(PrintStream err) {
    return sha256 -> err.println("input sha256=" + sha256);
  }

  private static void require(boolean correctUsage) {
    InvalidInputException.require(correctUsage, USAGE);
  }

  static Path path(String name) {
    try {
      return Path.of(name);
    } catch (InvalidPathException e) {
      throw new InvalidInputException("Cannot read input file: " + name);
    }
  }
}
