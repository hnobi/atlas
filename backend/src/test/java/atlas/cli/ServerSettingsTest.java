package atlas.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import atlas.adapters.http.Server;
import atlas.domain.InvalidInputException;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Each refusal comes before anything is contacted, so none of these needs a database or a sign-in server. */
class ServerSettingsTest {
  private static final Map<String, String> HOSTED = Map.of(
      "ATLAS_ENVIRONMENT", "test",
      "ATLAS_OIDC_ISSUER", "https://login.example.com",
      "ATLAS_OIDC_CLIENT_ID", "atlas",
      "ATLAS_OIDC_CLIENT_SECRET", "not-a-real-secret");

  @ParameterizedTest
  @ValueSource(strings = {"demo", "test", "operational"})
  void aHostedServerNeedsRealSignIn(String environment) {
    Map<String, String> hosted = with("ATLAS_ENVIRONMENT", environment);
    String https = "Outside local, ATLAS_OIDC_ISSUER must be an https address of a sign-in service, and not this machine";
    for (String issuer : new String[] {"http://localhost:55433/atlas", "http://login.example.com",
        "https://localhost/atlas", "https://127.0.0.1/atlas", "https://[::1]/atlas", "https:///atlas"}) {
      hosted.put("ATLAS_OIDC_ISSUER", issuer);
      assertEquals(https, refusal(hosted), issuer);
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"development", "Development only", " ", ""})
  void aHostedServerRefusesASecretEveryoneKnows(String secret) {
    assertEquals("Outside local, ATLAS_OIDC_CLIENT_SECRET must be the secret that your sign-in service gave you",
        refusal(with("ATLAS_OIDC_CLIENT_SECRET", secret)));
  }

  /** A misspelt name must not fall back to the development rules. */
  @ParameterizedTest
  @ValueSource(strings = {"production", "Operational", "", "local "})
  void anUnknownEnvironmentIsRefused(String environment) {
    assertEquals("ATLAS_ENVIRONMENT must be local, demo, test or operational",
        refusal(with("ATLAS_ENVIRONMENT", environment)));
  }

  @ParameterizedTest
  @CsvSource({"PORT,http", "PORT,65536", "ATLAS_PORT,-1"})
  void aPortMustBeAPort(String name, String value) {
    assertEquals(name + " must be a port number", refusal(with(name, value)));
  }

  /** With good settings the next thing missing is the database. */
  @Test
  void theOwnPortSettingComesFirst() {
    Map<String, String> both = with("PORT", "http");
    both.put("ATLAS_PORT", "8080");
    assertEquals("Set ATLAS_DB_URL, ATLAS_DB_USER and ATLAS_DB_PASSWORD", refusal(both));
  }

  private static Map<String, String> with(String name, String value) {
    Map<String, String> settings = new HashMap<>(HOSTED);
    settings.put(name, value);
    return settings;
  }

  private static String refusal(Map<String, String> settings) {
    return assertThrows(InvalidInputException.class, () -> Server.start(settings)).getMessage();
  }
}
