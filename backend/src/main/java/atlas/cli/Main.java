package atlas.cli;

import atlas.domain.Close;
import atlas.domain.CloseResult;
import atlas.domain.DataStatus;
import atlas.domain.InvalidInputException;
import atlas.ingestion.CloseInput;
import atlas.ingestion.JsonBookReader;
import java.io.FileOutputStream;
import java.io.FileDescriptor;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Properties;

/** Reads one book file, prints its report to stdout and the input digest to stderr. */
public final class Main {
  static final int READY = 0;
  static final int BLOCKED = 1;
  static final int INVALID = 2;
  /** Our fault, not the input's. The JVM would exit 1 by default, which would read as BLOCKED. */
  static final int INTERNAL_ERROR = 3;

  /** Far above any expected book, and small enough to parse in a default heap. */
  static final int MAX_INPUT_BYTES = 16 * 1024 * 1024;

  private Main() {}

  public static void main(String[] args) {
    PrintStream out = new PrintStream(new FileOutputStream(FileDescriptor.out), false, StandardCharsets.UTF_8);
    PrintStream err = new PrintStream(new FileOutputStream(FileDescriptor.err), true, StandardCharsets.UTF_8);
    int exit = INTERNAL_ERROR;
    try {
      exit = run(args, out, err);
    } finally {
      System.exit(exit); // Even if reporting the failure fails, for example when memory is exhausted.
    }
  }

  static int run(String[] args, PrintStream out, PrintStream err) {
    int exit;
    try {
      exit = close(args, out, err);
    } catch (InvalidInputException e) {
      out.print(ReportWriter.invalid(e.getMessage()));
      exit = INVALID;
    } catch (RuntimeException | Error e) {
      e.printStackTrace(err);
      return INTERNAL_ERROR;
    }
    // PrintStream hides write failures, and a lost report must not look like a success.
    if (out.checkError()) {
      err.println("Could not write the report");
      return INTERNAL_ERROR;
    }
    return exit;
  }

  private static int close(String[] args, PrintStream out, PrintStream err) {
    InvalidInputException.require(args.length == 1, "Usage: atlas <book.json>");
    // Read once, so the digest always describes exactly the bytes that were calculated.
    byte[] content = readFile(args[0]);
    String digest = sha256(content);
    err.println("input sha256=" + digest); // Before parsing, so a rejected file can be identified too.
    CloseInput input = JsonBookReader.read(content);
    CloseResult result = Close.run(input.book(), input.control(), input.policy());
    out.print(ReportWriter.report(result, digest, buildVersion()));
    return result.dataStatus() == DataStatus.BLOCKED ? BLOCKED : READY;
  }

  private static byte[] readFile(String name) {
    try (InputStream in = Files.newInputStream(Path.of(name))) {
      // Limit the read itself: a size checked beforehand can change, and a pipe has none.
      byte[] content = in.readNBytes(MAX_INPUT_BYTES + 1);
      InvalidInputException.require(content.length <= MAX_INPUT_BYTES,
          "Input file is larger than " + MAX_INPUT_BYTES + " bytes");
      return content;
    } catch (IOException | InvalidPathException e) {
      throw new InvalidInputException("Cannot read input file: " + name);
    }
  }

  /** The Maven project version, written into this file by the build. */
  private static String buildVersion() {
    try (InputStream in = Main.class.getResourceAsStream("/atlas/build.properties")) {
      Properties build = new Properties();
      build.load(in);
      return build.getProperty("version");
    } catch (IOException e) {
      throw new IllegalStateException("Could not read the build version", e);
    }
  }

  private static String sha256(byte[] content) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("Every Java platform must provide SHA-256", e);
    }
  }
}
