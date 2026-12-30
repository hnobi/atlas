package atlas.adapters.http;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.web.filter.OncePerRequestFilter;

/** Gives every request an ID that appears in its response and its log lines. Runs before security. */
@Order(Ordered.HIGHEST_PRECEDENCE)
final class TraceFilter extends OncePerRequestFilter {
  @Override
  protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    String trace = UUID.randomUUID().toString();
    response.setHeader("X-Trace-Id", trace);
    MDC.put("trace", trace);
    try {
      chain.doFilter(request, response);
    } finally {
      MDC.remove("trace");
    }
  }

  static String current() {
    return MDC.get("trace");
  }
}
