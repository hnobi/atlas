package atlas.adapters;

import static atlas.domain.InvalidInputException.require;

import atlas.adapters.ScheduleStore.Incident;
import atlas.domain.InvalidInputException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Tells people outside Atlas about an incident: always in the log, and at a web address if one is set. Only IDs,
 * the kind and the session leave Atlas. The address may contain a secret, so it is never logged.
 */
public final class Alerts {
  private static final Logger LOG = LoggerFactory.getLogger(Alerts.class);
  private static final Duration TIMEOUT = Duration.ofSeconds(10);
  private static final ObjectMapper JSON = new ObjectMapper();

  private final URI address;
  private final HttpClient http = HttpClient.newBuilder().connectTimeout(TIMEOUT).build(); // Follows no redirects.

  private Alerts(URI address) {
    this.address = address;
  }

  public static Alerts from(Map<String, String> environment) {
    String text = environment.get("ATLAS_ALERT_URL");
    if (text == null || text.isEmpty()) {
      return new Alerts(null);
    }
    URI uri;
    try {
      uri = URI.create(text);
    } catch (IllegalArgumentException e) {
      throw new InvalidInputException("ATLAS_ALERT_URL is not a URL");
    }
    boolean local = "http".equals(uri.getScheme()) && Set.of("localhost", "127.0.0.1").contains(
        uri.getHost() == null ? "" : uri.getHost());
    require(uri.getHost() != null && (local || "https".equals(uri.getScheme())),
        "ATLAS_ALERT_URL must use https unless it is on localhost");
    return new Alerts(uri);
  }

  /** Returns false if it was not delivered and must be sent again. A receiver may get one twice. */
  public boolean send(Incident incident, boolean resolution) {
    String state = resolution ? "RESOLVED" : "OPENED";
    if (address != null && !post(incident, state)) {
      return false;
    }
    LOG.warn("incident={} kind={} state={} book={} session={} run={}", incident.id(), incident.kind(), state,
        incident.bookId(), incident.session(), incident.runId());
    return true;
  }

  private boolean post(Incident i, String state) {
    String session = i.session() == null ? "" : " for the session closing " + i.session();
    String body = JSON.createObjectNode()
        .put("text", "Atlas: " + i.kind() + " " + state.toLowerCase(java.util.Locale.ROOT) + session)
        .put("incident_id", i.id().toString())
        .put("kind", i.kind().name())
        .put("state", state)
        .put("book_id", i.bookId().toString())
        .put("session", i.session() == null ? null : i.session().toString())
        .put("run_id", i.runId() == null ? null : i.runId().toString())
        .put("at", (state.equals("OPENED") ? i.openedAt() : i.resolvedAt()).toInstant().toString())
        .toString();
    try {
      HttpResponse<Void> answer = http.send(HttpRequest.newBuilder(address).timeout(TIMEOUT)
          .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body)).build(),
          HttpResponse.BodyHandlers.discarding());
      if (answer.statusCode() / 100 == 2) {
        return true;
      }
      LOG.error("alert for incident={} was answered with {}, will retry", i.id(), answer.statusCode());
    } catch (IOException e) {
      LOG.error("alert for incident={} was not delivered: {}, will retry", i.id(), e.getClass().getSimpleName());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
    return false;
  }
}
