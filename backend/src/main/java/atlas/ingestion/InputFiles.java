package atlas.ingestion;

import static atlas.domain.InvalidInputException.require;

import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

/** Where a manifest's files come from: a folder, or bytes already stored. */
public interface InputFiles {
  /** Throws InvalidInputException if there is no such file. */
  SourceFile open(String name);

  /** The manifest is untrusted, so it may not reach outside its folder, directly or through a link. */
  static InputFiles in(Path folder) {
    return name -> {
      require(name.matches("[A-Za-z0-9][A-Za-z0-9._-]*"), "File must be a plain name in the manifest's folder");
      Path path = folder.resolve(name);
      require(Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS), "File is missing or is not a regular file");
      return SourceFile.read(path);
    };
  }

  static InputFiles of(Map<String, SourceFile> files) {
    Map<String, SourceFile> copy = Map.copyOf(files);
    return name -> {
      SourceFile file = copy.get(name);
      require(file != null, "File is missing from the stored inputs");
      return file;
    };
  }

  /** Reads each file once and keeps it in the given map, so what is stored is exactly what was checked. */
  static InputFiles recording(InputFiles source, HashMap<String, SourceFile> seen) {
    return name -> seen.computeIfAbsent(name, source::open);
  }
}
