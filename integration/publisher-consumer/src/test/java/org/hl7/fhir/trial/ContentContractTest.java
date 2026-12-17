package org.hl7.fhir.trial;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.FileVisitResult;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import javax.xml.parsers.DocumentBuilderFactory;
import org.hl7.fhir.common.js.Json;
import org.hl7.fhir.jekyll.Shim;
import org.hl7.fhir.jekyll.ShimException;
import org.hl7.fhir.jekyll.io.SiteFiles;
import org.hl7.fhir.jekyll.kramdown.MarkdownSafety;
import org.hl7.fhir.sushi.utils.Fs;
import org.hl7.fhir.utilities.filesystem.ManagedFileAccess;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.xml.sax.InputSource;

class ContentContractTest {
  @TempDir Path root;
  private List<String> savedPaths;
  private ManagedFileAccess.FileAccessPolicy savedPolicy;

  /** The policy is JVM-wide. Put it back even when a test fails part-way. */
  @BeforeEach void savePolicy() {
    savedPaths = ManagedFileAccess.getAllowedPaths();
    savedPolicy = ManagedFileAccess.getAccessPolicy();
  }

  @AfterEach void restorePolicy() {
    ManagedFileAccess.setAccessPolicy(savedPolicy);
    ManagedFileAccess.setAllowedPaths(savedPaths);
  }

  private static Shim.Options options() {
    return new Shim.Options().safe(true).markdownSafety(MarkdownSafety.OFF).log(line -> {});
  }

  @Test void coreControlsBothStagesAndStaticCopies() throws Exception {
    Path src = Files.createDirectory(root.resolve("pages"));
    Path out = Files.createDirectory(root.resolve("site"));
    Path input = Files.writeString(src.resolve("asset.txt"), "one");
    Path denied = Files.createDirectory(root.resolve("other"));
    Path other = Files.writeString(denied.resolve("asset.txt"), "unchanged");
    {
      ManagedFileAccess.setAllowedPaths(List.of(src.toString(), out.toString()));
      assertEquals("one", Fs.readUtf8(input.toString()));
      Shim.build(src, out, options());
      assertEquals("one", Files.readString(out.resolve("asset.txt")));
      assertThrows(IOException.class, () -> Fs.readUtf8(other.toString()));
      assertThrows(IOException.class, () -> Fs.write(other.toString(), new byte[0]));
      Path config = Files.writeString(src.resolve("_config.yml"), "title: Trial");
      assertThrows(IOException.class, () -> PublisherTrial.jekyll(out, denied, config,
          java.time.ZoneId.of("UTC"), java.time.Duration.ofSeconds(30)));
      assertThrows(ShimException.class, () -> Shim.build(denied, out, options()));
      assertThrows(ShimException.class, () -> Shim.build(src, denied, options()));
      assertThrows(ShimException.class, () -> Shim.build(src, out, options().configFile(other)));
      assertEquals("unchanged", Files.readString(other));
      ManagedFileAccess.setAccessPolicy(ManagedFileAccess.FileAccessPolicy.PROHIBITED);
      assertThrows(ShimException.class, () -> Shim.build(src, out, options()));
      assertThrows(IOException.class, () -> Fs.readUtf8(input.toString()));
    }
  }

  /** A refused path looks absent to a probe, as an unreadable one does to java.nio.file.Files. */
  @Test void probesOfRefusedPathsAnswerFalse() throws Exception {
    Path allowed = Files.createDirectory(root.resolve("allowed"));
    Path refused = Files.createDirectory(root.resolve("refused"));
    Path inside = Files.writeString(allowed.resolve("a.txt"), "a");
    Path outside = Files.writeString(refused.resolve("b.txt"), "b");
    ManagedFileAccess.setAllowedPaths(List.of(allowed.toString()));
    assertTrue(SiteFiles.exists(inside) && SiteFiles.isRegularFile(inside) && SiteFiles.isDirectory(allowed));
    assertFalse(SiteFiles.exists(outside));
    assertFalse(SiteFiles.isRegularFile(outside));
    assertFalse(SiteFiles.isDirectory(refused));
    assertFalse(SiteFiles.exists(allowed.resolve("../refused/b.txt")));
    assertThrows(IOException.class, () -> SiteFiles.readAllBytes(outside)); // reads still fail loudly
  }

  private static List<String> visit(Path start, java.util.function.Function<String, FileVisitResult> answers)
      throws IOException {
    List<String> seen = new ArrayList<>();
    SiteFiles.walkFileTree(start, new SimpleFileVisitor<Path>() {
      private FileVisitResult note(String kind, Path p) {
        String name = kind + ":" + (p.equals(start) ? "." : start.relativize(p).toString().replace('\\', '/'));
        seen.add(name);
        FileVisitResult r = answers.apply(name);
        return r == null ? FileVisitResult.CONTINUE : r;
      }
      @Override public FileVisitResult preVisitDirectory(Path d, BasicFileAttributes a) { return note("pre", d); }
      @Override public FileVisitResult visitFile(Path f, BasicFileAttributes a) { return note("file", f); }
      @Override public FileVisitResult visitFileFailed(Path f, IOException e) { return note("failed", f); }
      @Override public FileVisitResult postVisitDirectory(Path d, IOException e) { return note("post", d); }
    });
    java.util.Collections.sort(seen); // listing order is the file system's
    return seen;
  }

  /** SiteFiles.walkFileTree honours every FileVisitResult, as Files.walkFileTree does. */
  @Test void walkFileTreeHonoursTheVisitorContract() throws Exception {
    Path tree = Files.createDirectory(root.resolve("tree"));
    Files.createDirectories(tree.resolve("a/deep"));
    Files.writeString(tree.resolve("a/deep/x.txt"), "x");
    Files.writeString(tree.resolve("a/y.txt"), "y");
    Files.createDirectory(tree.resolve("b"));
    Files.writeString(tree.resolve("b/z.txt"), "z");

    assertEquals(List.of("file:a/deep/x.txt", "file:a/y.txt", "file:b/z.txt", "post:.", "post:a", "post:a/deep",
        "post:b", "pre:.", "pre:a", "pre:a/deep", "pre:b"), visit(tree, n -> null));

    List<String> skipped = visit(tree, n -> n.equals("pre:a") ? FileVisitResult.SKIP_SUBTREE : null);
    assertEquals(List.of("file:b/z.txt", "post:.", "post:b", "pre:.", "pre:a", "pre:b"), skipped);

    // TERMINATE stops everything: no later entry, no postVisitDirectory on the way out.
    List<String> stopped = visit(tree, n -> n.startsWith("file:") ? FileVisitResult.TERMINATE : null);
    assertEquals(1, stopped.stream().filter(n -> n.startsWith("file:")).count(), stopped.toString());
    assertTrue(stopped.stream().noneMatch(n -> n.startsWith("post:")), stopped.toString());

    // SKIP_SIBLINGS from a file ends its directory's listing, and the directory still completes.
    Path flat = Files.createDirectory(root.resolve("flat"));
    for (String n : List.of("1", "2", "3")) Files.writeString(flat.resolve(n), n);
    List<String> siblings = visit(flat, n -> n.startsWith("file:") ? FileVisitResult.SKIP_SIBLINGS : null);
    assertEquals(1, siblings.stream().filter(n -> n.startsWith("file:")).count(), siblings.toString());
    assertTrue(siblings.contains("post:."), siblings.toString());

    // A start that cannot be read goes to visitFileFailed. So does one the policy refuses.
    assertEquals(List.of("failed:."), visit(root.resolve("missing"), n -> null));
    ManagedFileAccess.setAllowedPaths(List.of(flat.toString()));
    assertEquals(List.of("failed:."), visit(tree, n -> null));
  }

  @Test void javascriptIsDataInStaticFilesLiquidAndMarkdown() throws Exception {
    Path src = Files.createDirectory(root.resolve("src"));
    Path out = root.resolve("site");
    String script = "const label = 'Café & tea';\r\n// {{ site.title }}\r\n";
    Files.writeString(src.resolve("static.js"), script);
    Files.writeString(src.resolve("page.js"), "---\n---\nconst label = {{ site.title | jsonify }};\n");
    Files.writeString(src.resolve("page.md"), "---\n---\n<script>const value = 17;</script>\n");
    Path config = Files.writeString(root.resolve("publisher.yml"), "title: 'A \"quoted\" name'\n");
    Shim.build(src, out, options().configFile(config));
    assertArrayEquals(Files.readAllBytes(src.resolve("static.js")), Files.readAllBytes(out.resolve("static.js")));
    assertEquals("const label = \"A \\\"quoted\\\" name\";", Files.readString(out.resolve("page.js")).trim());
    assertTrue(Files.readString(out.resolve("page.html")).contains("<script>const value = 17;</script>"));
  }

  @Test void fhirDataRoundTripsThroughJsonLiquidAndHtml() throws Exception {
    Path src = Files.createDirectory(root.resolve("pages"));
    Path data = Files.createDirectory(src.resolve("_data"));
    String text = "Café & tea\n\"Guide\" <edition> &amp;";
    String serialized = Json.stringify(java.util.Map.of("resourceType", "ValueSet", "description", text));
    Files.writeString(data.resolve("example.json"), serialized);
    Files.writeString(src.resolve("page.html"), "---\n---\n<p>{{ site.data.example.description | escape }}</p>");
    Files.writeString(src.resolve("link.md"), "---\n---\n[Tea & coffee][Example]\n\n"
        + "[Example]: ValueSet-example.html\n");
    Path out = root.resolve("out");
    Shim.build(src, out, options());
    var parser = DocumentBuilderFactory.newInstance().newDocumentBuilder();
    var page = parser.parse(new InputSource(new StringReader(Files.readString(out.resolve("page.html")))));
    assertEquals(text, page.getDocumentElement().getTextContent());
    var links = parser.parse(new InputSource(new StringReader(Files.readString(out.resolve("link.html")))));
    var anchor = (org.w3c.dom.Element) links.getElementsByTagName("a").item(0);
    assertEquals("Tea & coffee", anchor.getTextContent());
    assertEquals("ValueSet-example.html", anchor.getAttribute("href"));
  }

  @Test void escapingRoundTripsAtTheSelectedDestination() throws Exception {
    Path src = Files.createDirectory(root.resolve("src"));
    Path out = root.resolve("site");
    Path config = Files.writeString(root.resolve("publisher.yml"), "title: 'Café & \"tea\" <hot>'\n");
    Files.writeString(src.resolve("index.html"), "---\n---\n<p title=\"{{ site.title | escape }}\">"
        + "{{ site.title | xml_escape }}</p>");
    Files.writeString(src.resolve("data.json"), "---\n---\n{{ site.title | jsonify }}");
    Files.writeString(src.resolve("url.txt"), "---\n---\n{{ 'a b+c' | url_encode }}");
    Files.writeString(src.resolve("entity.txt"), "---\n---\n{{ 'a &amp; b & c' | escape_once }}");
    Shim.build(src, out, options().configFile(config));
    String expected = "Café & \"tea\" <hot>";
    var parser = DocumentBuilderFactory.newInstance().newDocumentBuilder();
    var element = parser.parse(new InputSource(new StringReader(Files.readString(out.resolve("index.html")))))
        .getDocumentElement();
    assertEquals(expected, element.getAttribute("title"));
    assertEquals(expected, element.getTextContent());
    assertEquals(expected, Json.parse(Files.readString(out.resolve("data.json"))));
    assertEquals("a+b%2Bc", Files.readString(out.resolve("url.txt")).trim());
    assertEquals("a &amp; b &amp; c", Files.readString(out.resolve("entity.txt")).trim());
  }
}
