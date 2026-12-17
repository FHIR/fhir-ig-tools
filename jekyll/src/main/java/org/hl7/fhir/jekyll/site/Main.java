package org.hl7.fhir.jekyll.site;

import java.nio.file.Path;
import org.hl7.fhir.jekyll.io.SiteFiles;
import org.hl7.fhir.jekyll.liquid.RubyTime;
import java.util.Locale;
import org.hl7.fhir.jekyll.kramdown.MarkdownSafety;

/**
 * Drop-in for `jekyll build --destination X`, as the IG Publisher invokes it (`-jekyll <cmd>`, run
 * with the working directory set to temp/pages). Prints Jekyll's console lines; the publisher
 * keys on "Source:", "Liquid Exception:" and "done in" (PublisherGenerator#passJekyllFilter).
 *
 * usage: build [options]; see {@link #USAGE} (-s/--source, -d/--destination, --config, --safe,
 * --timezone, --markdown-safety, --markdown-allow-elements, --markdown-block-elements, -h/--help)
 */
public final class Main {
  private Main() {}

  static int renderThreads() {
    return threadsFromEnv("SHIM_RENDER_THREADS", Math.max(1, Math.min(8, Runtime.getRuntime().availableProcessors())));
  }

  /** A thread count from the environment. A value that is not a positive integer warns and gives the default. */
  static int threadsFromEnv(String name, int fallback) {
    return parseThreads(name, System.getenv(name), fallback);
  }

  static int parseThreads(String name, String value, int fallback) {
    if (value == null || value.isBlank()) return fallback;
    try {
      int n = Integer.parseInt(value.trim());
      if (n > 0) return n;
    } catch (NumberFormatException e) {
      // warned below
    }
    System.err.println("warning: ignoring " + name + "=" + value + " (not a positive integer); using " + fallback);
    return fallback;
  }

  static final String USAGE = String.join(System.lineSeparator(),
      "usage: build [options]",
      "  -s, --source DIR         site source (default: current directory)",
      "  -d, --destination DIR    output directory (default: SOURCE/_site)",
      "      --config FILE        site configuration file (default: SOURCE/_config.yml)",
      "      --safe               mark the build safe. Unlike Ruby Jekyll, this also ignores",
      "                           SOURCE/_config.yml unless it is passed with --config.",
      "      --timezone ZONE      time zone for dates, e.g. UTC or America/Chicago",
      "      --markdown-safety MODE, --markdown-allow-elements LIST, --markdown-block-elements LIST",
      "                           active-content policy for Markdown output",
      "  -h, --help               show this text",
      "environment: SHIM_RENDER_THREADS, SHIM_IO_THREADS (positive integers)");

  /** Renders pages in parallel (each thread has its own include-template cache); errors surface in page order. */
  static void renderAll(Site site, PageRenderer renderer) throws Exception {
    renderAll(site, renderer, renderThreads());
  }

  static void renderAll(Site site, PageRenderer renderer, int threads) throws Exception {
    if (threads <= 1 || !(renderer instanceof JekyllRenderer)) {
      for (Site.Page p : site.pages) {
        site.checkCancelled();
        renderOne(site, renderer, p);
      }
      return;
    }
    java.time.ZoneId zone = RubyTime.buildZone();
    java.util.concurrent.ExecutorService ex = java.util.concurrent.Executors.newFixedThreadPool(threads, r -> {
      Thread t = new Thread(null, () -> RubyTime.inZone(zone, r), "render", 64L << 20); // deep Liquid/kramdown recursion headroom
      t.setDaemon(true);
      return t;
    });
    try {
      java.util.List<java.util.concurrent.Future<?>> fs = new java.util.ArrayList<>();
      for (Site.Page p : site.pages) {
        fs.add(ex.submit(() -> {
          site.checkCancelled();
          renderOne(site, renderer, p);
          return null;
        }));
      }
      for (java.util.concurrent.Future<?> f : fs) {
        try {
          f.get();
        } catch (java.util.concurrent.ExecutionException e) {
          if (e.getCause() instanceof PageRenderer.RenderException) {
            throw (PageRenderer.RenderException) e.getCause();
          }
          throw e;
        }
      }
    } finally {
      Builder.stopWorkers(ex);
    }
  }

  private static void renderOne(Site site, PageRenderer renderer, Site.Page p) {
    java.util.List<String> w = new java.util.ArrayList<>();
    java.util.List<String> sw = new java.util.ArrayList<>();
    JekyllRenderer.CURRENT_PAGE_WARNINGS.set(w);
    JekyllRenderer.CURRENT_PAGE_SECURITY_WARNINGS.set(sw);
    JekyllRenderer.CURRENT_PAGE_PATH.set(p.relativePath);
    try {
      p.output = renderer.render(site, p);
      site.writePage(p); // stream: write now, release the output string
    } catch (java.io.IOException e) {
      throw new java.io.UncheckedIOException(e);
    } finally {
      JekyllRenderer.CURRENT_PAGE_WARNINGS.remove();
      JekyllRenderer.CURRENT_PAGE_SECURITY_WARNINGS.remove();
      JekyllRenderer.CURRENT_PAGE_PATH.remove();
      p.warnings = w;
      p.securityWarnings = sw;
    }
  }

  /**
   * Resolves the effective {@link MarkdownSafety} from CLI flags (taking precedence) and
   * {@code SHIM_MARKDOWN_SAFETY} / {@code SHIM_MARKDOWN_ALLOW_ELEMENTS} /
   * {@code SHIM_MARKDOWN_BLOCK_ELEMENTS} env vars (default: {@link MarkdownSafety#STRIP_WARN}).
   */
  public static MarkdownSafety resolveMarkdownSafety(String modeArg, String allowElementsArg, String blockElementsArg) {
    String modeStr = modeArg != null ? modeArg : System.getenv("SHIM_MARKDOWN_SAFETY");
    MarkdownSafety.Mode mode = (modeStr == null || modeStr.isBlank())
        ? MarkdownSafety.Mode.STRIP_WARN
        : MarkdownSafety.Mode.parse(modeStr);
    String allowStr = allowElementsArg != null ? allowElementsArg : System.getenv("SHIM_MARKDOWN_ALLOW_ELEMENTS");
    String blockStr = blockElementsArg != null ? blockElementsArg : System.getenv("SHIM_MARKDOWN_BLOCK_ELEMENTS");
    if ((allowStr == null || allowStr.isBlank()) && (blockStr == null || blockStr.isBlank())) {
      return MarkdownSafety.of(mode);
    }
    MarkdownSafety.Builder b = MarkdownSafety.builder(mode);
    if (allowStr != null && !allowStr.isBlank()) {
      for (String el : allowStr.split(",")) {
        b.allowElements(el);
      }
    }
    if (blockStr != null && !blockStr.isBlank()) {
      for (String el : blockStr.split(",")) {
        b.blockElements(el);
      }
    }
    return b.build();
  }

  /**
   * The CLI over {@link Builder} (the in-process API, {@link org.hl7.fhir.jekyll.Shim}): console lines
   * to stdout; exit status 1 after a Liquid Exception, as Jekyll's.
   */
  public static void main(String[] args) throws Exception {
    Path source = Path.of(".");
    Path dest = null;
    org.hl7.fhir.jekyll.Shim.Options options = new org.hl7.fhir.jekyll.Shim.Options();
    String safetyMode = null;
    String allowElements = null;
    String blockElements = null;
    int i = 0;
    if (args.length > 0 && args[0].equals("build")) {
      i = 1;
    }
    for (; i < args.length; i++) {
      String a = args[i];
      if (a.startsWith("--markdown-safety=")) {
        safetyMode = a.substring("--markdown-safety=".length());
        continue;
      }
      if (a.startsWith("--markdown-allow-elements=")) {
        allowElements = a.substring("--markdown-allow-elements=".length());
        continue;
      }
      if (a.startsWith("--markdown-block-elements=")) {
        blockElements = a.substring("--markdown-block-elements=".length());
        continue;
      }
      switch (a) {
        case "--safe": options.safe(true); break;
        case "--config":
        case "--timezone":
          if (++i >= args.length) {
            System.err.println("missing value for " + a);
            System.exit(2);
            return;
          }
          if (a.equals("--config")) options.configFile(Path.of(args[i]));
          else {
            try {
              options.timeZone(java.time.ZoneId.of(args[i]));
            } catch (java.time.DateTimeException e) {
              System.err.println("invalid value for --timezone: " + args[i] + " (expected a zone such as UTC or America/Chicago)");
              System.err.println(USAGE);
              System.exit(2);
              return;
            }
          }
          break;
        case "--help": case "-h":
          System.out.println(USAGE);
          return;
        case "--destination": case "-d": dest = Path.of(args[++i]); break;
        case "--source": case "-s": source = Path.of(args[++i]); break;
        case "--markdown-safety": safetyMode = args[++i]; break;
        case "--markdown-allow-elements": allowElements = args[++i]; break;
        case "--markdown-block-elements": blockElements = args[++i]; break;
        case "--renderer": // only the Jekyll renderer exists
          if (!args[++i].equals(JekyllRenderer.class.getName())) {
            System.err.println("unsupported renderer: " + args[i]);
            System.exit(2);
          }
          break;
        case "--quiet": case "-q": case "--trace": case "-t": break;
        default:
          System.err.println("unknown argument: " + a);
          System.exit(2);
      }
    }
    if (dest == null) {
      dest = source.resolve("_site");
    }
    MarkdownSafety safety;
    try {
      safety = resolveMarkdownSafety(safetyMode, allowElements, blockElements);
    } catch (IllegalArgumentException e) {
      System.err.println(e.getMessage());
      System.exit(2);
      return;
    }
    try {
      Builder.build(source, dest, options
          .log(System.out::println)
          .markdownSafety(safety));
    } catch (org.hl7.fhir.jekyll.ShimException e) {
      if (e.isRenderFailure()) {
        System.exit(1); // Builder printed Jekyll's error lines
      }
      Throwable c = e.getCause();
      if (c instanceof Exception) {
        throw (Exception) c; // as before: uncaught, stack trace, exit 1
      }
      throw e;
    }
  }

  /**
   * SHIM_INCLUDE_STATS=&lt;file&gt;: how many _includes files were actually included (by `include`; not
   * include_relative), with the unused names written to the file. Measures what generating fragments
   * on demand would save.
   */
  static void reportIncludeUse(Site site, JekyllRenderer r, String outFile) throws java.io.IOException {
    java.nio.file.Path dir = site.source.resolve("_includes");
    if (!SiteFiles.isDirectory(dir)) {
      return;
    }
    java.util.Set<String> used = r.inclusionsByName.keySet();
    long[] n = new long[4]; // files, bytes, used files, used bytes
    java.util.List<String> unused = new java.util.ArrayList<>();
    try (java.util.stream.Stream<java.nio.file.Path> s = SiteFiles.walk(dir)) {
      for (java.nio.file.Path p : (Iterable<java.nio.file.Path>) s.filter(SiteFiles::isRegularFile).sorted()::iterator) {
        String rel = dir.relativize(p).toString().replace('\\', '/');
        long size = SiteFiles.size(p);
        n[0]++;
        n[1] += size;
        if (used.contains(rel)) {
          n[2]++;
          n[3] += size;
        } else {
          unused.add(rel);
        }
      }
    }
    SiteFiles.write(java.nio.file.Path.of(outFile), unused);
    System.err.printf(Locale.ROOT, "SHIM_INCLUDES files=%d bytes=%d used_files=%d used_bytes=%d unused_files=%d unused_bytes=%d%n",
        n[0], n[1], n[2], n[3], n[0] - n[2], n[1] - n[3]);
  }
}
