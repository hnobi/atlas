package atlas.adapters.sources;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodySubscriber;
import java.net.http.HttpResponse.BodySubscribers;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow.Subscription;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * The euro reference rates of the European Central Bank. No key, and nothing about the user is sent. The address cannot
 * be configured and no redirect is followed, so nobody can turn this into a request to another system.
 */
public final class EcbSource implements RateSource {
  private static final URI HOST = URI.create("https://data-api.ecb.europa.eu");
  private static final Duration TIMEOUT = Duration.ofSeconds(30);
  /** All days since 2002 for two currencies are about 3 MB. */
  private static final int MOST_BYTES = 8 * 1024 * 1024;

  private final URI host;
  private final Duration timeout;
  private final int mostBytes;
  private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
      .followRedirects(HttpClient.Redirect.NEVER).build();

  public EcbSource() {
    this(HOST, TIMEOUT, MOST_BYTES);
  }

  /** For tests, which run their own server. */
  EcbSource(URI host, Duration timeout, int mostBytes) {
    this.host = host;
    this.timeout = timeout;
    this.mostBytes = mostBytes;
  }

  @Override
  public Answer fetch(List<String> currencies, LocalDate from, LocalDate to) throws IOException, InterruptedException {
    URI address = host.resolve("/service/data/EXR/D." + String.join("+", currencies) + ".EUR.SP00.A?startPeriod=" + from
        + "&endPeriod=" + to + "&format=csvdata");
    CompletableFuture<HttpResponse<byte[]>> sent = http.sendAsync(HttpRequest.newBuilder(address).build(),
        head -> new Limited(BodySubscribers.ofByteArray(), mostBytes));
    HttpResponse<byte[]> answer;
    try {
      answer = sent.get(timeout.toMillis(), TimeUnit.MILLISECONDS); // The body included, unlike a request's own timeout.
    } catch (TimeoutException e) {
      throw new IOException("No complete answer within " + timeout.toSeconds() + " seconds", e);
    } catch (ExecutionException e) {
      throw new IOException(e.getCause() instanceof TooLarge ? e.getCause().getMessage() : "No connection", e);
    } finally {
      sent.cancel(true);
    }
    if (answer.statusCode() != 200) {
      throw new IOException("Answered with status " + answer.statusCode());
    }
    if (!answer.headers().firstValue("Content-Type").orElse("").startsWith("text/csv")) {
      throw new IOException("Answered with something other than CSV"); // A page about maintenance, for example.
    }
    return new Answer(address.toString(), answer.body());
  }

  private static final class TooLarge extends IOException {
    private static final long serialVersionUID = 1L;

    TooLarge(int most) {
      super("The answer is larger than " + most + " bytes");
    }
  }

  /** Stops reading once there is too much. */
  private static final class Limited implements BodySubscriber<byte[]> {
    private final BodySubscriber<byte[]> all;
    private final int most;
    private long received;
    private Subscription subscription;

    Limited(BodySubscriber<byte[]> all, int most) {
      this.all = all;
      this.most = most;
    }

    @Override
    public CompletionStage<byte[]> getBody() {
      return all.getBody();
    }

    @Override
    public void onSubscribe(Subscription s) {
      subscription = s;
      all.onSubscribe(s);
    }

    @Override
    public void onNext(List<ByteBuffer> part) {
      received += part.stream().mapToLong(ByteBuffer::remaining).sum();
      if (received > most) {
        subscription.cancel();
        all.onError(new TooLarge(most));
      } else {
        all.onNext(part);
      }
    }

    @Override
    public void onError(Throwable e) {
      all.onError(e);
    }

    @Override
    public void onComplete() {
      all.onComplete();
    }
  }
}
