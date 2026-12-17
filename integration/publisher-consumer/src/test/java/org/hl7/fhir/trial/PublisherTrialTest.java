package org.hl7.fhir.trial;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeoutException;
import org.hl7.fhir.sushi.fhirdefs.FhirXml;
import org.hl7.fhir.sushi.utils.Processing;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PublisherTrialTest {
  private static final Duration LIMIT = Duration.ofSeconds(45);
  @TempDir Path root;

  @Test void resolvedMetadataAndCoreParsers() throws Exception {
    assertEquals(System.getProperty("expected.release"), Processing.getPortRelease());
    for (String version : List.of("4.0.1", "4.3.0", "5.0.0")) {
      Object resource = FhirXml.xmlToObj("<Patient xmlns=\"http://hl7.org/fhir\"><id value=\"one\"/></Patient>",
          version, message -> fail(message));
      assertEquals("one", ((Map<?, ?>) resource).get("id"));
    }
  }

  @Test void publisherModesAndPins() throws Exception {
    Path ig = Files.createDirectory(root.resolve("project with spaces"));
    Files.createDirectories(ig.resolve("input/fsh"));
    Path previous = Files.createDirectories(ig.resolve("fsh-generated")).resolve("keep.txt");
    Files.writeString(previous, "old");
    for (PublisherTrial.Mode mode : PublisherTrial.Mode.values()) {
      IOException error = assertThrows(IOException.class, () ->
          PublisherTrial.sushi(root, ig, mode, "1.2.3", LIMIT));
      assertTrue(error.getMessage().contains("exited 1"), error.getMessage());
    }
    Path result = PublisherTrial.sushi(root, ig, PublisherTrial.Mode.LOCAL, Processing.SUSHI_VERSION, LIMIT);
    assertTrue(Files.isDirectory(result));
    Files.writeString(ig.resolve("input/fsh/bad.fsh"), "Profile: NeedsConfiguration\n");
    assertThrows(IOException.class, () -> PublisherTrial.sushi(root, ig, PublisherTrial.Mode.LOCAL, null, LIMIT));
    assertEquals("old", Files.readString(previous));
    assertTrue(Files.isDirectory(result));
  }

  @Test void renderFailurePromotionFailureAndRetry() throws Exception {
    Path pages = Files.createDirectory(root.resolve("pages"));
    Path cfg = Files.writeString(root.resolve("publisher.yml"), "title: Publisher\n");
    Path page = Files.writeString(pages.resolve("index.html"), "---\n---\n{{ site.title }}");
    ZoneId zone = ZoneId.of("UTC");
    Path first = PublisherTrial.jekyll(root, pages, cfg, zone, LIMIT);
    assertEquals("Publisher", Files.readString(first.resolve("index.html")).trim());
    Files.writeString(page, "---\n---\n{% include missing.html %}");
    assertThrows(IOException.class, () -> PublisherTrial.jekyll(root, pages, cfg, zone, LIMIT));
    Path pending = Files.createDirectory(root.resolve("staged"));
    assertThrows(IOException.class, () -> PublisherTrial.promote(pending, first));
    assertEquals("Publisher", Files.readString(first.resolve("index.html")).trim());
    Files.writeString(page, "---\n---\nnew");
    Path second = PublisherTrial.jekyll(root, pages, cfg, zone, LIMIT);
    assertEquals("new", Files.readString(second.resolve("index.html")).trim());
    assertNotEquals(first, second);
  }

  public static class SlowStage {
    public static void main(String[] args) throws Exception {
      // Blocks until the parent kills this process or goes away (stdin is its pipe). No timer to outlive.
      while (System.in.read() >= 0) { }
    }
  }

  @Test void timeoutNeverPromotes() throws Exception {
    assertThrows(TimeoutException.class, () ->
        PublisherTrial.execute(root, SlowStage.class, List.of(), Duration.ofMillis(300)));
    try (var files = Files.walk(root)) {
      assertFalse(files.anyMatch(p -> p.endsWith("complete")));
    }
  }
}
