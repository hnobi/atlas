package atlas.adapters.http;

import static atlas.domain.InvalidInputException.require;

import atlas.adapters.Database;
import atlas.application.BookService;
import atlas.adapters.Alerts;
import atlas.application.ReviewService;
import atlas.application.RunService;
import atlas.application.ScheduleService;
import atlas.domain.InvalidInputException;
import com.zaxxer.hikari.HikariDataSource;
import java.net.URI;
import java.time.Clock;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import org.springframework.boot.Banner;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.event.ContextClosedEvent;

/** The HTTP server, with one calculation worker and the schedule beside it. Listens on this machine only, unless it is told to be in a container. */
public final class Server implements AutoCloseable {
  /** Settings of the identity provider. */
  record SignIn(String issuer, String clientId, String clientSecret, boolean local) {}

  private static final Set<String> LOCAL_HOSTS = Set.of("localhost", "127.0.0.1");

  private final ConfigurableApplicationContext context;
  private final CountDownLatch closed = new CountDownLatch(1);

  private Server(ConfigurableApplicationContext context) {
    this.context = context;
    context.addApplicationListener(event -> {
      if (event instanceof ContextClosedEvent) {
        closed.countDown();
      }
    });
  }

  public static Server start(Map<String, String> environment) {
    SignIn signIn = signIn(environment);
    Database database = Database.from(environment);
    Alerts alerts = Alerts.from(environment);
    Map<String, Object> settings = new HashMap<>();
    settings.put("server.address", address(environment.get("ATLAS_LISTEN")));
    settings.put("server.port", port(environment.getOrDefault("ATLAS_PORT", "8080")));
    settings.put("server.servlet.session.timeout", "30m");
    settings.put("server.servlet.session.cookie.http-only", true);
    settings.put("server.servlet.session.cookie.same-site", "lax");
    settings.put("server.servlet.session.cookie.secure", !signIn.local());
    settings.put("spring.servlet.multipart.max-file-size", "16MB");
    settings.put("spring.servlet.multipart.max-request-size", "64MB");
    settings.put("spring.jackson.deserialization.fail-on-unknown-properties", true);
    settings.put("spring.jackson.default-property-inclusion", "non_null");
    settings.put("spring.main.register-shutdown-hook", true);
    settings.put("spring.web.resources.static-locations", "classpath:/atlas/web/");
    settings.put("springdoc.default-produces-media-type", "application/json");
    settings.put("springdoc.writer-with-order-by-keys", true);
    return new Server(new SpringApplicationBuilder(Application.class)
        .bannerMode(Banner.Mode.OFF)
        .properties(settings)
        .initializers(c -> {
          c.getBeanFactory().registerSingleton("signIn", signIn);
          c.getBeanFactory().registerSingleton("alerts", alerts);
          c.getBeanFactory().registerSingleton("databaseSettings", new DatabaseSettings(database));
        })
        .run());
  }

  /** Development sign-in is allowed only from this machine. Anything else must use HTTPS. */
  private static SignIn signIn(Map<String, String> environment) {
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
    boolean local = "http".equals(uri.getScheme()) && uri.getHost() != null && LOCAL_HOSTS.contains(uri.getHost());
    require(local || "https".equals(uri.getScheme()), "ATLAS_OIDC_ISSUER must use https unless it is on localhost");
    return new SignIn(issuer, id, secret, local);
  }

  /** A container has its own loopback, so there Atlas has to listen on every address. What is published decides. */
  private static String address(String listen) {
    require(listen == null || listen.equals("container"), "ATLAS_LISTEN can only be container");
    return listen == null ? "127.0.0.1" : "0.0.0.0";
  }

  private static int port(String text) {
    require(text.matches("[0-9]{1,5}") && Integer.parseInt(text) <= 65535, "ATLAS_PORT must be a port number");
    return Integer.parseInt(text);
  }

  public int port() {
    return Integer.parseInt(context.getEnvironment().getRequiredProperty("local.server.port"));
  }

  ConfigurableApplicationContext context() {
    return context;
  }

  public void awaitClose() {
    try {
      closed.await();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  @Override
  public void close() {
    context.close();
  }

  record DatabaseSettings(Database database) {}

  @Configuration(proxyBeanMethods = false)
  @EnableAutoConfiguration
  @Import({SecurityConfiguration.class, ApiController.class, ReviewController.class, ApiErrors.class, TraceFilter.class,
      WebApp.class, OpenApi.class})
  static class Application {
    @Bean
    HikariDataSource pool(DatabaseSettings settings) {
      return settings.database().newPool();
    }

    @Bean
    Database database(HikariDataSource pool) {
      return Database.pooled(pool);
    }

    @Bean
    BookService bookService(Database database) {
      return new BookService(database);
    }

    @Bean
    ReviewService reviewService(Database database) {
      return new ReviewService(database);
    }

    @Bean(initMethod = "start", destroyMethod = "stop")
    Worker worker(Database database) {
      return new Worker(new RunService(database));
    }

    @Bean(initMethod = "start", destroyMethod = "stop")
    ScheduleLoop schedule(Database database, Alerts alerts) {
      return new ScheduleLoop(new ScheduleService(database, Clock.systemUTC()), alerts);
    }
  }
}
