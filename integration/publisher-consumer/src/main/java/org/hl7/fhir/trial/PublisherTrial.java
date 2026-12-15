package org.hl7.fhir.trial;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.hl7.fhir.jekyll.site.Main;
import org.hl7.fhir.sushi.App;
import org.hl7.fhir.utilities.filesystem.ManagedFileAccess;

/**
 * Reference consumer for comparison builds. Each invocation owns a new directory under the
 * caller's scratch root. Only the returned directory is complete. Never overwrite a prior run.
 * The caller owns retention of the trials and their diagnostic logs.
 */
public final class PublisherTrial {
  public enum Mode { LOCAL, AUTOBUILD, PUBLICATION }

  private PublisherTrial() {}

  public static Path sushi(Path root, Path project, Mode mode, String pin, Duration timeout)
      throws IOException, InterruptedException, TimeoutException {
    List<String> args = new ArrayList<>(List.of("build", project.toAbsolutePath().toString()));
    if (pin != null) args.add("--sushi-version=" + pin);
    if (java.util.Objects.requireNonNull(mode) != Mode.LOCAL) args.add("--require-latest");
    args.add("-o");
    return execute(root, App.class, args, timeout);
  }

  public static Path jekyll(Path root, Path pages, Path config, ZoneId zone, Duration timeout)
      throws IOException, InterruptedException, TimeoutException {
    return execute(root, Main.class, List.of("build", "--safe", "--source", pages.toAbsolutePath().toString(),
        "--config", config.toAbsolutePath().toString(), "--timezone", zone.getId(), "--destination"), timeout);
  }

  private static Path managed(Path path) throws IOException {
    return ManagedFileAccess.file(path.toAbsolutePath().toString()).toPath();
  }

  static Path execute(Path root, Class<?> entry, List<String> arguments, Duration timeout)
      throws IOException, InterruptedException, TimeoutException {
    long budget = timeout.toNanos();
    if (budget <= 0) throw new IllegalArgumentException("A positive deadline is required");
    long start = System.nanoTime();
    Path trial = Files.createTempDirectory(managed(root), "trial-");
    Path output = managed(trial.resolve("pending"));
    Path log = managed(trial.resolve("build.log"));
    List<String> command = new ArrayList<>(List.of(ProcessHandle.current().info().command().orElseThrow(),
        "-cp", System.getProperty("java.class.path"), entry.getName()));
    command.addAll(arguments);
    command.add(output.toString());
    Process child = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start();
    try {
      if (!child.waitFor(budget - (System.nanoTime() - start), TimeUnit.NANOSECONDS)) {
        throw new TimeoutException("Stage timed out. See " + log);
      }
      if (child.exitValue() != 0) {
        throw new IOException("Stage exited " + child.exitValue() + ". See " + log);
      }
      return promote(output, managed(trial.resolve("complete")));
    } finally {
      if (child.isAlive()) {
        child.destroyForcibly();
        child.onExit().join();
      }
    }
  }

  static Path promote(Path pending, Path complete) throws IOException {
    // Both names belong to this fresh trial on the same file system. Never reuse a destination.
    return Files.move(pending, complete);
  }
}
