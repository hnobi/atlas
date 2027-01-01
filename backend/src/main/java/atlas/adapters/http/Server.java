package atlas.adapters.http;

import static atlas.domain.InvalidInputException.require;

import atlas.adapters.BookStore;
import atlas.adapters.Database;
import atlas.adapters.Rights;
import atlas.application.InstrumentService;
import atlas.application.MappingService;
import atlas.application.BookService;
import atlas.adapters.Alerts;
import atlas.adapters.sources.EcbSource;
import atlas.adapters.sources.RateSource;
import atlas.application.RateService;
import atlas.application.ReviewService;
import atlas.application.RunService;
import atlas.application.ScheduleService;
import atlas.application.WorkspaceService;
import com.zaxxer.hikari.HikariDataSource;
import java.time.Clock;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.Banner;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ApplicationListener;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.event.ContextClosedEvent;

/** The HTTP server, with one calculation worker, the schedule and the download of rates beside it. Listens on this machine only, unless it is told to be in a container. */
public final class Server implements AutoCloseable {
  private static final Logger LOG = LoggerFactory.getLogger(Server.class);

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
    return start(environment, new EcbSource());
  }

  /** With another source of rates, which is for tests. No setting leads here. */
  public static Server start(Map<String, String> environment, RateSource source) {
    ServerSettings server = ServerSettings.from(environment);
    boolean hosted = server.environment().hosted();
    Database database = Database.from(environment);
    checkAccount(database, hosted);
    if (server.environment() == ServerSettings.Environment.OPERATIONAL) {
      require(!database.inTransaction(BookStore::holdsSample),
          "This database holds the sample organisation, so it cannot be operational");
    }
    Alerts alerts = Alerts.from(environment);
    Map<String, Object> settings = new HashMap<>();
    settings.put("server.address", server.address());
    settings.put("server.port", server.port());
    settings.put("server.servlet.session.timeout", "30m");
    settings.put("server.servlet.session.cookie.http-only", true);
    settings.put("server.servlet.session.cookie.same-site", "lax");
    settings.put("server.servlet.session.cookie.secure", hosted || !server.signIn().development());
    settings.put("spring.servlet.multipart.max-file-size", "16MB");
    settings.put("spring.servlet.multipart.max-request-size", hosted ? "30MB" : "64MB"); // Platforms accept 32.
    // Said either way, because Spring would otherwise decide by the platform it believes it is on.
    settings.put("server.request.header.forwarded.strategy", hosted ? "web_server" : "none");
    if (hosted) {
      // The proxy vouches for the scheme only. A visitor could write the others and move the sign-in redirect.
      settings.put("server.tomcat.remoteip.host-header", "");
      settings.put("server.tomcat.remoteip.port-header", "");
      settings.put("server.tomcat.max-swallow-size", "40MB"); // Reads the rest, so that the refusal arrives.
    }
    settings.put("spring.lifecycle.timeout-per-shutdown-phase", StopLimit.REQUEST_SECONDS + "s");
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
          c.getBeanFactory().registerSingleton("serverSettings", server);
          c.getBeanFactory().registerSingleton("alerts", alerts);
          c.getBeanFactory().registerSingleton("databaseSettings", new DatabaseSettings(database));
          c.getBeanFactory().registerSingleton("rateSource", source);
        })
        .run());
  }

  private static void checkAccount(Database database, boolean hosted) {
    Rights rights = database.inTransaction(Rights::of);
    require(rights != Rights.NO_TABLES, "This database has no tables yet. Run atlas migrate as its owner");
    require(rights != Rights.TOO_FEW, "This database account may not use every table. Run atlas migrate as the owner of "
        + "the database, and make the account a member of atlas_app");
    if (rights == Rights.TOO_MANY) {
      String reason = "This database account could change stored results. Outside local, the server needs one that is "
          + "only a member of atlas_app";
      require(!hosted, reason);
      LOG.warn(reason);
    }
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
  @Import({SecurityConfiguration.class, ApiController.class, ReviewController.class, WorkspaceController.class, MappingController.class,
      InstrumentController.class, RateController.class, ApiErrors.class, TraceFilter.class,
      Health.class, WebApp.class, OpenApi.class})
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
    MappingService mappingService(Database database) {
      return new MappingService(database);
    }

    @Bean
    InstrumentService instrumentService(Database database) {
      return new InstrumentService(database);
    }

    @Bean
    RateService rateService(Database database, RateSource source) {
      return new RateService(database, source, Clock.systemUTC());
    }

    @Bean(initMethod = "start", destroyMethod = "stop")
    RateLoop rateLoop(RateService rates, StopLimit limit) {
      return new RateLoop(rates, limit);
    }

    @Bean
    WorkspaceService workspaceService(Database database, BookService books) {
      return new WorkspaceService(database, books);
    }

    @Bean
    ReviewService reviewService(Database database) {
      return new ReviewService(database);
    }

    @Bean
    StopLimit stopLimit() {
      return new StopLimit();
    }

    /** Comes before anything is closed, so the worker and the schedule finish while the last requests do. */
    @Bean
    ApplicationListener<ContextClosedEvent> stopping(StopLimit limit, Worker worker, ScheduleLoop schedule,
        RateLoop rates) {
      return event -> {
        limit.begin();
        worker.finish();
        schedule.finish();
        rates.finish();
      };
    }

    @Bean(initMethod = "start", destroyMethod = "stop")
    Worker worker(Database database, StopLimit limit) {
      return new Worker(new RunService(database), limit);
    }

    @Bean(initMethod = "start", destroyMethod = "stop")
    ScheduleLoop schedule(Database database, Alerts alerts, StopLimit limit) {
      return new ScheduleLoop(new ScheduleService(database, Clock.systemUTC()), alerts, limit);
    }
  }
}
