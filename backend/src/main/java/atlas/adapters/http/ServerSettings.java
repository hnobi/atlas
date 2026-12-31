package atlas.adapters.http;

import static atlas.domain.InvalidInputException.require;

import atlas.domain.InvalidInputException;
import java.net.URI;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;

/** What the server is told by its environment, checked before anything is contacted. */
record ServerSettings(Environment environment, String address, int port, SignIn signIn) {
  /** Every environment but LOCAL is reached by other people, through a proxy that ends HTTPS. */
  enum Environment {
    LOCAL, DEMO, TEST, OPERATIONAL;

    boolean hosted() {
      return this != LOCAL;
    }
  }

  /** Settings of the identity provider. A development one runs on this machine, without HTTPS. */
  record SignIn(String issuer, String clientId, String clientSecret, boolean development) {}

  static ServerSettings from(Map<String, String> environment) {
    Environment kind = environment(environment.get("ATLAS_ENVIRONMENT"));
    return new ServerSettings(kind, address(environment.get("ATLAS_LISTEN")), port(environment), signIn(kind, environment));
  }

  /** A misspelt name is refused, because falling back to LOCAL would allow development sign-in. */
  private static Environment environment(String name) {
    if (name == null) {
      return Environment.LOCAL;
    }
    return Arrays.stream(Environment.values()).filter(e -> e.name().toLowerCase(Locale.ROOT).equals(name)).findFirst()
        .orElseThrow(() -> new InvalidInputException("ATLAS_ENVIRONMENT must be local, demo, test or operational"));
  }

  private static SignIn signIn(Environment kind, Map<String, String> environment) {
    String issuer = environment.get("ATLAS_OIDC_ISSUER");
    String id = environment.get("ATLAS_OIDC_CLIENT_ID");
    String secret = environment.get("ATLAS_OIDC_CLIENT_SECRET");
    require(issuer != null && id != null && secret != null,
        "Set ATLAS_OIDC_ISSUER, ATLAS_OIDC_CLIENT_ID and ATLAS_OIDC_CLIENT_SECRET");
    URI uri;
    try {
      uri = URI.create(issuer);
    } catch (IllegalArgumentException e) {
      throw new InvalidInputException("ATLAS_OIDC_ISSUER is not a URL");
    }
    String host = uri.getHost();
    boolean here = host != null && (host.equals("localhost") || host.startsWith("127.") || host.equals("[::1]"));
    boolean https = "https".equals(uri.getScheme()) && host != null;
    if (kind.hosted()) {
      require(https && !here,
          "Outside local, ATLAS_OIDC_ISSUER must be an https address of a sign-in service, and not this machine");
      require(!secret.isBlank() && !secret.toLowerCase(Locale.ROOT).startsWith("development"),
          "Outside local, ATLAS_OIDC_CLIENT_SECRET must be the secret that your sign-in service gave you");
    }
    boolean development = here && "http".equals(uri.getScheme());
    require(development || https, "ATLAS_OIDC_ISSUER must use https unless it is on localhost");
    return new SignIn(issuer, id, secret, development);
  }

  /** A container has its own loopback, so there Atlas has to listen on every address. What is published decides. */
  private static String address(String listen) {
    require(listen == null || listen.equals("container"), "ATLAS_LISTEN can only be container");
    return listen == null ? "127.0.0.1" : "0.0.0.0";
  }

  /** Hosting platforms choose the port and say so in PORT. */
  private static int port(Map<String, String> environment) {
    String name = environment.containsKey("ATLAS_PORT") ? "ATLAS_PORT" : "PORT";
    String text = environment.getOrDefault(name, "8080");
    require(text.matches("[0-9]{1,5}") && Integer.parseInt(text) <= 65535, name + " must be a port number");
    return Integer.parseInt(text);
  }
}
