package atlas.cli;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import javax.net.ssl.SSLContext;

/** Stands between two programs: a network that can fail, or a proxy that ends HTTPS as a hosting platform does. */
final class Relay implements AutoCloseable {
  enum Network { UP, REFUSING, SILENT }

  private final ServerSocket listener;
  private final int target;
  private final boolean https;
  private final Set<Socket> open = ConcurrentHashMap.newKeySet();
  private volatile Network network = Network.UP;

  private Relay(ServerSocket listener, int target, boolean https) {
    this.listener = listener;
    this.target = target;
    this.https = https;
    Thread.ofVirtual().start(this::accept);
  }

  static Relay to(int target) throws IOException {
    return new Relay(new ServerSocket(0, 50, InetAddress.getLoopbackAddress()), target, false);
  }

  /** Takes one request per connection and says that it came over HTTPS. Whatever else a visitor claims is passed on. */
  static Relay https(SSLContext tls, int target) throws IOException {
    return new Relay(tls.getServerSocketFactory().createServerSocket(0, 50, InetAddress.getLoopbackAddress()),
        target, true);
  }

  int port() {
    return listener.getLocalPort();
  }

  /** SILENT keeps connections open and carries nothing, like a network that loses packets. */
  void become(Network next) {
    network = next;
    if (next == Network.REFUSING) {
      open.forEach(Relay::shut);
    }
  }

  private void accept() {
    while (!listener.isClosed()) {
      try {
        Socket visitor = listener.accept();
        open.add(visitor);
        Thread.ofVirtual().start(() -> serve(visitor));
      } catch (IOException e) {
        // Closed, or one bad handshake.
      }
    }
  }

  private void serve(Socket visitor) {
    if (network == Network.REFUSING) {
      shut(visitor);
      return;
    }
    try (Socket server = new Socket(InetAddress.getLoopbackAddress(), target)) {
      open.add(server);
      if (https) {
        server.getOutputStream().write(forwarded(head(visitor.getInputStream())));
      }
      Thread answers = Thread.ofVirtual().start(() -> copy(server, visitor));
      copy(visitor, server);
      answers.join();
    } catch (IOException | InterruptedException e) {
      // One side went away.
    } finally {
      shut(visitor);
    }
  }

  private static byte[] head(InputStream in) throws IOException {
    ByteArrayOutputStream head = new ByteArrayOutputStream();
    while (!head.toString(StandardCharsets.ISO_8859_1).endsWith("\r\n\r\n")) {
      int next = in.read();
      if (next < 0) {
        throw new IOException("No request");
      }
      head.write(next);
    }
    return head.toByteArray();
  }

  private static byte[] forwarded(byte[] head) {
    StringBuilder out = new StringBuilder();
    for (String line : new String(head, StandardCharsets.ISO_8859_1).strip().split("\r\n")) {
      String name = line.toLowerCase(Locale.ROOT);
      if (!name.startsWith("x-forwarded-proto:") && !name.startsWith("connection:")) {
        out.append(line).append("\r\n");
      }
    }
    return out.append("X-Forwarded-Proto: https\r\nX-Forwarded-For: 203.0.113.7\r\nConnection: close\r\n\r\n")
        .toString().getBytes(StandardCharsets.ISO_8859_1);
  }

  private void copy(Socket from, Socket to) {
    byte[] buffer = new byte[8192];
    try {
      InputStream in = from.getInputStream();
      OutputStream out = to.getOutputStream();
      for (int n = in.read(buffer); n >= 0; n = in.read(buffer)) {
        while (network == Network.SILENT) {
          Thread.sleep(20);
        }
        out.write(buffer, 0, n);
        out.flush();
      }
      to.shutdownOutput();
    } catch (IOException | InterruptedException e) {
      shut(from);
      shut(to);
    }
  }

  private static void shut(Socket socket) {
    try {
      socket.close();
    } catch (IOException e) {
      // It is gone either way.
    }
  }

  @Override
  public void close() throws IOException {
    listener.close();
    open.forEach(Relay::shut);
  }
}
