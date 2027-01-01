package atlas.adapters.sources;

import java.io.IOException;
import java.time.LocalDate;
import java.util.List;

/** Downloads exchange rates as they are published. */
public interface RateSource {
  /** What was asked, and the answer to the byte. */
  record Answer(String address, byte[] content) {}

  /** Both days are included. An exception means that there is no answer, and asking again may help. */
  Answer fetch(List<String> currencies, LocalDate from, LocalDate to) throws IOException, InterruptedException;
}
