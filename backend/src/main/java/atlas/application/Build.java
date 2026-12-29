package atlas.application;

import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;

public final class Build {
  private Build() {}

  /** The Maven project version, written into this file by the build. */
  public static String version() {
    try (InputStream in = Build.class.getResourceAsStream("/atlas/build.properties")) {
      Properties build = new Properties();
      build.load(in);
      return build.getProperty("version");
    } catch (IOException e) {
      throw new IllegalStateException("Could not read the build version", e);
    }
  }
}
