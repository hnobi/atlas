package atlas.adapters.http;

import org.apache.catalina.Context;
import org.apache.catalina.Session;
import org.springframework.boot.tomcat.TomcatWebServer;
import org.springframework.boot.web.server.context.WebServerApplicationContext;

public final class Sessions {
  private Sessions() {}

  /** Ends every session as the idle timeout would. */
  public static void expireAll(Server server) {
    TomcatWebServer tomcat =
        (TomcatWebServer) ((WebServerApplicationContext) server.context()).getWebServer();
    Context context = (Context) tomcat.getTomcat().getHost().findChildren()[0];
    for (Session session : context.getManager().findSessions()) {
      session.expire();
    }
  }
}
