package org.hl7.fhir.sushi;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.hl7.fhir.sushi.utils.FshLogger;
import org.hl7.fhir.sushi.utils.Processing;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code sushi build --require-latest-port}: the port checks the latest
 * fhir-ig-tools release, not npm's fsh-sushi (docs/core-divergences.md T3). The release fetch is stubbed.
 */
class AppRequireLatestTest {
  private PrintStream savedOut;
  private Processing.ReleaseSource savedSource;
  private final ByteArrayOutputStream buf = new ByteArrayOutputStream();
  @TempDir Path dir;

  @BeforeEach void before() {
    savedOut = App.out;
    savedSource = Processing.releaseSource;
    App.out = new PrintStream(buf, true, StandardCharsets.UTF_8);
  }

  @AfterEach void after() {
    App.out = savedOut;
    Processing.releaseSource = savedSource;
    FshLogger.logger.resetForTest();
  }

  private String output() {
    return buf.toString(StandardCharsets.UTF_8);
  }

  @SuppressWarnings("unchecked")
  @Test void publisherPinsAndFreshnessUseUpstreamBeforeWriting() throws Exception {
    Path previous = Files.createDirectories(dir.resolve("fsh-generated")).resolve("previous.json");
    Files.writeString(previous, "previous");
    Files.createDirectories(dir.resolve("input/fsh"));
    Processing.VersionSources saved = Processing.versionSources;
    try {
      Processing.releaseSource = url -> { throw new AssertionError("Unexpected tools release check"); };
      // {latest upstream version, days since it was released (null: the registry is unreachable), extra flags, exit}
      Object[][] cases = {
          {Processing.SUSHI_VERSION, null, List.of(), 0},
          {null, null, List.of(), 0}, // undetermined: warn and go on
          {"99.0.0", 5, List.of(), 0}, // inside the default 30-day window
          {"99.0.0", 45, List.of(), 1}, // past it
          {"99.0.0", null, List.of(), 1}, // newer, release date unknown
          {"99.0.0", 45, List.of("--require-latest-grace", "60"), 0},
          {"99.0.0", 5, List.of("--require-latest-grace=0"), 1}, // 0 = strict, as upstream SUSHI
      };
      for (Object[] c : cases) {
        String latest = (String) c[0];
        Integer age = (Integer) c[1];
        Processing.versionSources = new Processing.VersionSources() {
          public String npmView() {
            if (latest == null) throw new IllegalStateException("offline");
            return latest;
          }
          public Object registryGet(String url) throws Exception {
            if (age == null) throw new java.io.IOException("offline");
            return org.hl7.fhir.common.js.Json.parse("{\"dist-tags\":{\"latest\":\"" + latest + "\"},\"time\":{\""
                + latest + "\":\"" + java.time.Instant.now().minus(java.time.Duration.ofDays(age)) + "\"}}");
          }
        };
        buf.reset();
        Files.writeString(previous, "previous");
        List<String> args = new ArrayList<>(List.of("build", dir.toString(), "-o", dir.toString(),
            "--sushi-version", Processing.SUSHI_VERSION, "--require-latest"));
        args.addAll((List<String>) c[2]);
        int result = App.runInProcess(args.toArray(new String[0]), App.out);
        String what = java.util.Arrays.toString(c) + "\n" + output();
        assertEquals(c[3], result, what);
        if (latest == null) {
          assertTrue(output().contains("could not be determined, so --require-latest was not enforced"), what);
        } else if (!latest.equals(Processing.SUSHI_VERSION)) {
          assertTrue(output().contains("is not the latest version (99.0.0)"), what);
          assertEquals(result == 0, output().contains("grace window)."), what);
        }
        if (result == 1) assertEquals("previous", Files.readString(previous), what);
      }
      buf.reset();
      assertEquals(1, App.runInProcess(new String[] {"build", dir.toString(), "--require-latest-grace", "soon"}, App.out));
      assertEquals("previous", Files.readString(previous));
      Files.writeString(previous, "previous");
      buf.reset();
      assertEquals(1, App.runInProcess(new String[] {"build", dir.toString(), "--sushi-version=1.2.3"}, App.out));
      assertTrue(output().contains("Unsupported SUSHI version 1.2.3"), output());
      assertEquals("previous", Files.readString(previous));
    } finally {
      Processing.versionSources = saved;
    }
  }

  @Test void failsWhenANewerReleaseHasSushi() {
    Processing.releaseSource = url -> org.hl7.fhir.common.js.Json.parse(
        "{\"tag_name\":\"v99.0.0\",\"assets\":[{\"name\":\"sushi.jar\"}]}");
    int code = App.run(new String[] {"build", dir.toString(), "--require-latest-port"});
    assertEquals(1, code);
    assertTrue(output().contains("is not the latest version"), output());
    assertTrue(output().contains("the latest fhir-ig-tools release is 99.0.0."), output());
    assertFalse(output().contains("npm"), output());
  }

  @Test void failsWhenTheLatestReleaseIsUndetermined() {
    Processing.releaseSource = url -> {
      throw new java.io.IOException("Request failed with status code 503");
    };
    int code = App.run(new String[] {"build", dir.toString(), "--require-latest-port"});
    assertEquals(1, code);
    assertTrue(output().contains("could not be checked: the latest fhir-ig-tools release is undetermined"), output());
  }

  @Test void goesOnWhenTheLatestReleaseHasNoSushi() throws Exception {
    // the only release today, v0.1.0, has no sushi.jar: the check passes and the build goes on (here: to the
    // project-structure error for an empty folder, exit 1, after the check)
    Processing.releaseSource = url -> org.hl7.fhir.common.js.Json.parse(
        "{\"tag_name\":\"v0.1.0\",\"assets\":[{\"name\":\"jekyll.jar\"}]}");
    Files.createDirectories(dir.resolve("input/fsh"));
    App.run(new String[] {"build", dir.toString(), "--require-latest-port"});
    assertFalse(output().contains("is not the latest version"), output());
    assertFalse(output().contains("could not be checked"), output());
    assertTrue(output().contains("--require-latest-port"), output());
  }
}
