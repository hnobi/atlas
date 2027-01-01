package atlas.ingestion;

import atlas.domain.InvalidInputException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;

/** RFC 4180 records. Lines may end in CRLF or LF. Anything ambiguous is refused, not guessed. */
public final class CsvReader {
  private final String text;
  private final char delimiter;
  private int at;
  private int line = 1;

  private CsvReader(String text, char delimiter) {
    this.text = text;
    this.delimiter = delimiter;
  }

  /** Stops after the given number of records, so a file cannot use more memory than its row count allows. */
  static List<CsvRecord> read(String text, int limit) throws CsvFormatException {
    return read(text, ',', limit);
  }

  /** For a file in another layout. Bytes that the encoding does not have are refused, not replaced. */
  public static List<CsvRecord> read(SourceFile file, Charset encoding, char delimiter, int limit) {
    try {
      String text = encoding.newDecoder().decode(ByteBuffer.wrap(file.content())).toString();
      return read(text.startsWith("\uFEFF") ? text.substring(1) : text, delimiter, limit);
    } catch (CharacterCodingException e) {
      throw new InvalidInputException("File is not valid " + encoding.name());
    } catch (CsvFormatException e) {
      throw new InvalidInputException("Line " + e.line() + ": " + e.getMessage());
    }
  }

  private static List<CsvRecord> read(String text, char delimiter, int limit) throws CsvFormatException {
    CsvReader reader = new CsvReader(text, delimiter);
    List<CsvRecord> records = new ArrayList<>();
    while (reader.at < text.length() && records.size() < limit) {
      records.add(reader.record());
    }
    return records;
  }

  private CsvRecord record() throws CsvFormatException {
    int start = line;
    List<String> fields = new ArrayList<>();
    do {
      fields.add(peek() == '"' ? quoted() : plain());
    } while (skip(delimiter));
    if (at < text.length()) {
      boolean carriageReturn = skip('\r');
      if (!skip('\n')) {
        throw new CsvFormatException(line,
            carriageReturn ? "Carriage return without a line feed" : "Text after a closing quote");
      }
      line++;
    }
    return new CsvRecord(start, fields);
  }

  private String plain() throws CsvFormatException {
    int start = at;
    while (at < text.length() && text.charAt(at) != delimiter && "\r\n".indexOf(text.charAt(at)) < 0) {
      if (text.charAt(at) == '"') {
        throw new CsvFormatException(line, "Quote inside an unquoted field");
      }
      at++;
    }
    return text.substring(start, at);
  }

  private String quoted() throws CsvFormatException {
    int opened = line;
    StringBuilder value = new StringBuilder();
    at++;
    while (at < text.length()) {
      char c = text.charAt(at++);
      if (c == '"' && !skip('"')) {
        return value.toString();
      }
      if (c == '\n') {
        line++;
      }
      value.append(c);
    }
    throw new CsvFormatException(opened, "Quoted field is never closed");
  }

  /** The next character, or a line feed at the end of the text. */
  private char peek() {
    return at < text.length() ? text.charAt(at) : '\n';
  }

  private boolean skip(char expected) {
    if (at < text.length() && text.charAt(at) == expected) {
      at++;
      return true;
    }
    return false;
  }
}
