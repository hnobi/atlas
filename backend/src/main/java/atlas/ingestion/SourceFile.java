package atlas.ingestion;

import static atlas.domain.InvalidInputException.require;

import atlas.domain.InvalidInputException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** A file read exactly once, so its digest always describes the bytes that were used. */
public record SourceFile(byte[] content, String sha256) {
  /** Far above any expected file, and small enough to parse in a default heap. */
  public static final int MAX_BYTES = 16 * 1024 * 1024;

  public static SourceFile of(byte[] content) {
    return new SourceFile(content, digest(content));
  }

  public static SourceFile read(Path path) {
    try (InputStream in = Files.newInputStream(path)) {
      // Limit the read itself: a size checked beforehand can change, and a pipe has none.
      byte[] content = in.readNBytes(MAX_BYTES + 1);
      require(content.length <= MAX_BYTES, "Input file is larger than " + MAX_BYTES + " bytes");
      return of(content);
    } catch (IOException e) {
      throw new InvalidInputException("Cannot read input file: " + path);
    }
  }

  /** Decodes strictly. Malformed bytes are an error, not replacement characters. */
  static String utf8(byte[] content) {
    try {
      return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(content)).toString();
    } catch (CharacterCodingException e) {
      throw new InvalidInputException("File is not valid UTF-8");
    }
  }

  private static String digest(byte[] content) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("Every Java platform must provide SHA-256", e);
    }
  }
}
