package atlas.cli;

import atlas.domain.Close;
import atlas.domain.CloseResult;
import atlas.domain.DataStatus;
import atlas.domain.InvalidInputException;
import atlas.ingestion.BatchValidator;
import atlas.ingestion.CloseAssembler;
import atlas.ingestion.CloseInput;
import atlas.ingestion.JsonBookReader;
import atlas.ingestion.SourceFile;
import atlas.ingestion.ValidationResult;
import java.io.FileOutputStream;
import java.io.FileDescriptor;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Properties;

/** Calculates a book file or validates a batch set. Reports go to stdout, the input digest to stderr. */
public final class Main {
  private static final String USAGE = "Usage: atlas <book.json>, atlas validate [--preview] <manifest.json>"
      + " or atlas close <manifest.json>";

  static final int READY = 0;
  static final int BLOCKED = 1;
  static final int INVALID = 2;
  /** Our fault, not the input's. The JVM would exit 1 by default, which would read as BLOCKED. */
  static final int INTERNAL_ERROR = 3;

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
      exit = dispatch(args, out, err);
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

  private static int dispatch(String[] args, PrintStream out, PrintStream err) {
    if (args.length > 0 && args[0].equals("validate")) {
      return validate(args, out, err);
    }
    if (args.length > 0 && args[0].equals("close")) {
      return closeBatches(args, out, err);
    }
    InvalidInputException.require(args.length == 1, USAGE);
    return close(args[0], out, err);
  }

  private static int close(String name, PrintStream out, PrintStream err) {
    SourceFile file = open(name, err);
    CloseInput input = JsonBookReader.read(file.content());
    CloseResult result = calculate(input);
    out.print(ReportWriter.report(result, file.sha256(), buildVersion()));
    return exitCode(result);
  }

  private static CloseResult calculate(CloseInput input) {
    return Close.run(input.book(), input.control(), input.policy(), input.external());
  }

  private static int exitCode(CloseResult result) {
    return result.dataStatus() == DataStatus.BLOCKED ? BLOCKED : READY;
  }

  /** Calculates only an accepted set. Otherwise the output is the validation report, with no figures. */
  private static int closeBatches(String[] args, PrintStream out, PrintStream err) {
    InvalidInputException.require(args.length == 2, USAGE);
    SourceFile manifest = open(args[1], err);
    ValidationResult set = BatchValidator.validate(manifest, folderOf(args[1]));
    if (!set.accepted()) {
      out.print(ValidationWriter.report(set, manifest.sha256(), buildVersion(), false));
      return INVALID;
    }
    CloseResult result = calculate(CloseAssembler.assemble(set));
    out.print(ReportWriter.report(result, manifest.sha256(), buildVersion(), set));
    return exitCode(result);
  }

  private static Path folderOf(String file) {
    return Path.of(file).toAbsolutePath().getParent();
  }

  private static int validate(String[] args, PrintStream out, PrintStream err) {
    boolean preview = args.length == 3 && args[1].equals("--preview");
    InvalidInputException.require(args.length == 2 || preview, USAGE);
    String name = args[args.length - 1];
    SourceFile manifest = open(name, err);
    ValidationResult result = BatchValidator.validate(manifest, folderOf(name));
    out.print(ValidationWriter.report(result, manifest.sha256(), buildVersion(), preview));
    return result.accepted() ? READY : INVALID;
  }

  private static SourceFile open(String name, PrintStream err) {
    try {
      SourceFile file = SourceFile.read(Path.of(name));
      err.println("input sha256=" + file.sha256()); // Before parsing, so a rejected file can be identified too.
      return file;
    } catch (InvalidPathException e) {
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
}
