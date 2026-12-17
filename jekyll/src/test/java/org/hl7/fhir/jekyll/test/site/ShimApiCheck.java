package org.hl7.fhir.jekyll.test.site;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.hl7.fhir.jekyll.IncludeProvider;
import org.hl7.fhir.jekyll.Shim;
import org.hl7.fhir.jekyll.ShimException;

/**
 * Checks of the in-process API (org.hl7.fhir.jekyll.Shim) and the IncludeProvider hook on small
 * generated sites: provider content is used (raw-wrapped or with Liquid), null falls back to disk,
 * each name is asked for once even with parallel pages, a name neither the provider nor the disk has
 * fails with Jekyll's message, include_relative into _includes consults the provider, a provider
 * exception fails the build, and late static files are copied. Exits 1 on the first failure.
 * usage: java -cp classes:test-classes org.hl7.fhir.jekyll.test.site.ShimApiCheck
 */
public final class ShimApiCheck {
  private static int checks;

  public static void main(String[] args) throws Exception {
    Path root = Files.createTempDirectory("shim-api");
    Path src = root.resolve("src");
    write(src.resolve("_config.yml"), "title: T\n");
    write(src.resolve("_includes/disk.html"), "<b>disk {{ include.x }}</b>");
    for (int i = 0; i < 40; i++) {
      write(src.resolve("p" + i + ".html"), "---\n---\n{% include shared.xhtml %}|{% include frag-" + i + ".xhtml %}|{% include disk.html x=\"" + i + "\" %}");
    }
    write(src.resolve("rel.html"), "---\n---\n{% include_relative _includes/relfrag.xhtml %}");
    write(src.resolve("liquid.html"), "---\n---\n{% include liq.xhtml %}");
    write(src.resolve("asset.txt"), "static");

    Map<String, AtomicInteger> asked = new ConcurrentHashMap<>();
    IncludeProvider provider = name -> {
      asked.computeIfAbsent(name, k -> new AtomicInteger()).incrementAndGet();
      if (name.equals("shared.xhtml")) {
        Thread.sleep(20); // widen the race between pages asking at once
        return "{% raw %}<i>shared</i>{% endraw %}";
      }
      if (name.startsWith("frag-")) {
        Files.writeString(src.resolve("tbl_" + name + ".png"), "png"); // generation writes a site file
        return "{% raw %}<p>" + name + "</p>{% endraw %}";
      }
      if (name.equals("relfrag.xhtml")) {
        return "﻿rel-provided";
      }
      if (name.equals("liq.xhtml")) {
        return "{{ site.title }}-{% raw %}{{x}}{% endraw %}";
      }
      return null;
    };
    List<String> log = new ArrayList<>();
    Path dest = root.resolve("out");
    Shim.Result r = Shim.build(src, dest, new Shim.Options().log(log::add).includeProvider(provider).renderThreads(8).rescanStaticsAfterRender(true));
    check(read(dest.resolve("p7.html")).equals("<i>shared</i>|<p>frag-7.xhtml</p>|<b>disk 7</b>"), "provider + disk content: " + read(dest.resolve("p7.html")));
    check(asked.get("shared.xhtml").get() == 1, "shared asked once, was " + asked.get("shared.xhtml"));
    check(asked.values().stream().allMatch(a -> a.get() == 1), "every name asked once: " + asked);
    check(asked.get("disk.html").get() == 1, "disk include offered to the provider first");
    check(read(dest.resolve("rel.html")).equals("rel-provided"), "include_relative into _includes uses the provider, BOM dropped");
    check(read(dest.resolve("liquid.html")).equals("T-{{x}}"), "Liquid in provided content renders");
    check(r.includesFromProvider == 43 && r.includesUsed == 44, "counts: " + r);
    check(r.lateStaticFiles.size() == 40 && Files.isRegularFile(dest.resolve("tbl_frag-3.xhtml.png")), "late statics copied: " + r.lateStaticFiles.size());
    check(Files.isRegularFile(dest.resolve("asset.txt")), "static copied");
    check(log.get(1).equals("            Source: " + src.toAbsolutePath().normalize()) && log.get(log.size() - 2).contains("done in "), "console lines: " + log);

    // missing everywhere: Jekyll's error, as a render failure, after the Liquid Exception line
    write(src.resolve("missing.html"), "---\n---\n{% include nowhere.xhtml %}");
    log.clear();
    try {
      Shim.build(src, root.resolve("out2"), new Shim.Options().log(log::add).includeProvider(provider));
      check(false, "missing include must fail");
    } catch (ShimException e) {
      check(e.isRenderFailure() && e.getMessage().startsWith("Could not locate the included file 'nowhere.xhtml' in any of ["), "missing message: " + e.getMessage());
      check(log.stream().anyMatch(l -> l.startsWith("  Liquid Exception: Could not locate the included file 'nowhere.xhtml'")), "Liquid Exception logged");
    }
    Files.delete(src.resolve("missing.html"));

    // provider failure: a render failure naming the include
    try {
      Shim.build(src, root.resolve("out3"), new Shim.Options().log(l -> { }).includeProvider(n -> {
        throw new IllegalStateException("boom");
      }));
      check(false, "provider exception must fail");
    } catch (ShimException e) {
      check(e.isRenderFailure() && e.getMessage().contains("Include provider failed for '") && e.getMessage().contains("boom"), "provider failure: " + e.getMessage());
    }
    failedBuildLeavesTheDestinationAsItWas(root.resolve("atomic"));
    publisherConfig(root.resolve("publisher config"));
    concurrentZones(root.resolve("zones"));
    interruptedCallerWaitsForWorker(root.resolve("interrupt"));
    implicitConfig(root.resolve("implicit config"));
    cancelledSerialBuildStopsAtTheNextPage(root.resolve("serial cancel"));
    interruptAfterCommitReturnsTheResult(root.resolve("late interrupt"));
    System.out.println("ShimApiCheck: " + checks + " checks passed");
  }

  /**
   * As Jekyll (site.rb#process renders everything before cleaner.rb and the writes): a failed build changes nothing
   * in an existing destination and creates no destination; a successful one cleans and writes as before, and no
   * staging folder is left behind either way.
   */
  private static void failedBuildLeavesTheDestinationAsItWas(Path root) throws Exception {
    Path src = root.resolve("src");
    write(src.resolve("_config.yml"), "keep_files: [keep]\n");
    for (int i = 0; i < 200; i++) { // many pages, rendered in parallel: most are written before the bad one fails
      write(src.resolve("p" + i + ".html"), "---\n---\nnew " + i);
    }
    write(src.resolve("img/a.png"), "png");
    write(src.resolve("zz-bad.html"), "---\n---\n{% include nowhere.xhtml %}");
    Path dest = root.resolve("out");
    write(dest.resolve("p1.html"), "old 1");
    write(dest.resolve("obsolete.html"), "old");
    write(dest.resolve("keep/k.txt"), "kept");
    Map<String, String> before = snapshot(dest);
    try {
      Shim.build(src, dest, new Shim.Options().log(l -> { }).renderThreads(8));
      check(false, "bad include must fail");
    } catch (ShimException e) {
      check(e.isRenderFailure(), "render failure");
    }
    check(snapshot(dest).equals(before), "failed build: destination unchanged: " + snapshot(dest).keySet());
    Path fresh = root.resolve("fresh/deeper/out");
    try {
      Shim.build(src, fresh, new Shim.Options().log(l -> { }));
      check(false, "bad include must fail");
    } catch (ShimException e) {
      check(!Files.exists(root.resolve("fresh")), "failed build: no destination (or parent) created");
    }
    Files.delete(src.resolve("zz-bad.html"));
    Shim.build(src, dest, new Shim.Options().log(l -> { }).renderThreads(8));
    Map<String, String> after = snapshot(dest);
    check(after.get("p1.html").equals("new 1") && after.get("p199.html").equals("new 199") && after.get("img/a.png").equals("png"), "success: written");
    check(!after.containsKey("obsolete.html") && after.get("keep/k.txt").equals("kept"), "success: cleaned, keep_files kept");
    check(after.size() == 204, "success: nothing else (no staging folder): " + after.size());
    try (var s = Files.list(dest)) {
      check(s.noneMatch(p -> p.getFileName().toString().startsWith(".jekyll-shim-staging")), "no staging folder left");
    }
  }

  private static void publisherConfig(Path root) throws Exception {
    Path src = root.resolve("pages");
    Path cfg = root.resolve("publisher.yml");
    Path dest = root.resolve("site");
    write(src.resolve("index.md"), "---\n---\n\"Hello\" and 'word' <<test>>\n\n"
        + "* TOC\n{:toc}\n\n## Included\n\n#### Too deep\n");
    write(src.resolve("filter.html"), "---\n---\n{{ site.safe }}|{{ site.title }}|{{ '<<test>>' | markdownify }}");
    write(cfg, "kramdown:\n  toc_levels: 1..3\n  smart_quotes: ['apos', 'apos', 'quot', 'quot']\n"
        + "  typographic_symbols:\n    laquo: '<<'\n    raquo: '>>'\n");
    org.hl7.fhir.jekyll.site.Main.main(new String[] {"build", "--safe", "--source", src.toString(),
        "--config", cfg.toString(), "--destination", dest.toString()});
    String html = read(dest.resolve("index.html"));
    check(html.contains("\"Hello\" and 'word' &lt;&lt;test&gt;&gt;"), html);
    check(html.contains("href=\"#included\"") && !html.contains("href=\"#too-deep\""), html);
    check(read(dest.resolve("filter.html")).contains("true||<p>&lt;&lt;test&gt;&gt;</p>"), "markdownify");
    write(src.resolve("_config.yml"), "title: local\n");
    write(cfg, "");
    Shim.Options options = new Shim.Options().safe(true).configFile(cfg).log(line -> {});
    Shim.build(src, dest, options);
    check(read(dest.resolve("filter.html")).startsWith("true||"), "empty explicit config overrides local");
    Files.delete(cfg);
    try {
      Shim.build(src, dest, options);
      check(false, "missing explicit config");
    } catch (ShimException expected) {
      check(!expected.isRenderFailure(), "config failure before rendering");
    }
  }

  private static void concurrentZones(Path root) throws Exception {
    Path src = root.resolve("pages");
    String page = "---\n---\n{{ 0 | date: '%Y-%m-%d %H:%M' }}|"
        + "{{ '2026-03-08T08:00:00Z' | date_to_xmlschema }}";
    write(src.resolve("a.html"), page);
    write(src.resolve("b.html"), page);
    var original = java.time.ZoneId.systemDefault();
    var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
    try {
      var results = new java.util.ArrayList<java.util.concurrent.Future<String>>();
      for (String zone : java.util.List.of("UTC", "America/Chicago")) {
        results.add(pool.submit(() -> {
          Path dest = root.resolve(zone);
          Shim.build(src, dest, new Shim.Options().timeZone(java.time.ZoneId.of(zone)).renderThreads(2).log(l -> {}));
          return read(dest.resolve("a.html"));
        }));
      }
      String utc = results.get(0).get();
      String chicago = results.get(1).get();
      check(utc.startsWith("1970-01-01 00:00|2026-03-08T08:00:00+00:00"), utc);
      check(chicago.startsWith("1969-12-31 18:00|2026-03-08T03:00:00-05:00"), chicago);
      check(original.equals(java.time.ZoneId.systemDefault()), "unchanged JVM time zone");
    } finally {
      pool.shutdownNow();
    }
  }

  private static void interruptedCallerWaitsForWorker(Path root) throws Exception {
    Path src = root.resolve("src");
    Path dest = root.resolve("out");
    write(src.resolve("page.html"), "---\n---\nok");
    var ready = new java.util.concurrent.CountDownLatch(1);
    var cancelled = new java.util.concurrent.CountDownLatch(1);
    var release = new java.util.concurrent.CountDownLatch(1);
    var observed = new java.util.concurrent.atomic.AtomicBoolean();
    Thread caller = new Thread(() -> {
      try {
        Shim.build(src, dest, new Shim.Options().log(line -> {
          if (ready.getCount() == 0) return;
          ready.countDown();
          try {
            release.await();
          } catch (InterruptedException expected) {
            cancelled.countDown();
            try {
              release.await();
            } catch (InterruptedException again) {
              throw new AssertionError(again);
            }
            // Deliberately consume the interrupt. The build must remember the cancellation.
          }
        }));
      } catch (ShimException expected) {
        observed.set(Thread.currentThread().isInterrupted());
      }
    });
    caller.start();
    try {
      check(ready.await(10, java.util.concurrent.TimeUnit.SECONDS), "worker started");
      caller.interrupt();
      check(cancelled.await(10, java.util.concurrent.TimeUnit.SECONDS), "worker interrupted");
      caller.join(100);
      check(caller.isAlive(), "interrupted caller must wait for worker");
    } finally {
      release.countDown();
    }
    caller.join(10000);
    check(!caller.isAlive() && observed.get() && !Files.exists(dest), "cancelled without committing");
  }

  /** An ordinary build finds _config.yml in the source. A safe build skips it and says so. */
  private static void implicitConfig(Path root) throws Exception {
    Path src = root.resolve("src");
    Path dest = root.resolve("out");
    write(src.resolve("_config.yml"), "title: found\n");
    write(src.resolve("t.html"), "---\n---\n[{{ site.title }}|{{ site.safe }}]");
    List<String> log = new ArrayList<>();
    Shim.build(src, dest, new Shim.Options().log(log::add));
    check(read(dest.resolve("t.html")).equals("[found|]") || read(dest.resolve("t.html")).equals("[found|false]"),
        "implicit _config.yml is read: " + read(dest.resolve("t.html")));
    check(log.stream().anyMatch(l -> l.startsWith("Configuration file: ") && l.endsWith("_config.yml")), "implicit config logged: " + log);
    check(log.stream().noneMatch(l -> l.contains("safe mode ignores")), "no safe-mode note in an ordinary build");
    log.clear();
    Shim.build(src, dest, new Shim.Options().safe(true).log(log::add));
    check(read(dest.resolve("t.html")).equals("[|true]"), "safe build skips implicit _config.yml: " + read(dest.resolve("t.html")));
    check(log.contains("Configuration file: none"), "safe build logs no config: " + log);
    check(log.stream().anyMatch(l -> l.contains("safe mode ignores") && l.contains("_config.yml")), "safe build names the skipped file: " + log);
    log.clear();
    Shim.build(src, dest, new Shim.Options().safe(true).configFile(src.resolve("_config.yml")).log(log::add));
    check(read(dest.resolve("t.html")).equals("[found|true]"), "explicit config in a safe build");
    check(log.stream().noneMatch(l -> l.contains("safe mode ignores")), "no note when the file is passed explicitly");
  }

  /**
   * One render thread, and a callback that swallows the worker interrupt: the build still stops before the next
   * page, and nothing is committed.
   */
  private static void cancelledSerialBuildStopsAtTheNextPage(Path root) throws Exception {
    Path src = root.resolve("src");
    Path dest = root.resolve("out");
    for (int i = 0; i < 50; i++) {
      write(src.resolve("p" + i + ".html"), "---\n---\n{% include f" + i + ".xhtml %}");
      write(src.resolve("s" + i + ".txt"), "static");
    }
    AtomicInteger asked = new AtomicInteger();
    Thread caller = Thread.currentThread();
    try {
      Shim.build(src, dest, new Shim.Options().renderThreads(1).log(l -> { }).includeProvider(name -> {
        if (asked.incrementAndGet() == 1) {
          caller.interrupt();
          try {
            Thread.sleep(10000); // ends when the caller passes the interrupt on
            throw new AssertionError("worker was not interrupted");
          } catch (InterruptedException consumed) {
            // Deliberately consumed. Only the cancelled flag is left to stop the build.
          }
        }
        return "x";
      }));
      check(false, "cancelled build must fail");
    } catch (ShimException expected) {
      check(Thread.interrupted(), "caller still interrupted"); // also clears the flag for the checks that follow
      check(!expected.isRenderFailure(), "cancellation is not a render failure");
    }
    check(asked.get() == 1, "no page rendered after cancellation: " + asked.get());
    check(!Files.exists(dest), "cancelled serial build commits nothing");
  }

  /** An interrupt that arrives after the commit does not turn a complete build into a failure. */
  private static void interruptAfterCommitReturnsTheResult(Path root) throws Exception {
    Path src = root.resolve("src");
    Path dest = root.resolve("out");
    write(src.resolve("page.html"), "---\n---\nok");
    Thread caller = Thread.currentThread();
    Shim.Result r;
    try {
      r = Shim.build(src, dest, new Shim.Options().log(line -> {
        if (!line.contains("done in")) return; // logged after the commit
        caller.interrupt();
        try {
          Thread.sleep(10000);
        } catch (InterruptedException consumed) {
          // the caller has seen its interrupt and passed it on
        }
      }));
    } catch (ShimException e) {
      Thread.interrupted();
      check(false, "committed build reported as interrupted");
      return;
    }
    check(Thread.interrupted(), "interrupt flag kept for the caller");
    check(r != null && read(dest.resolve("page.html")).equals("ok"), "committed build returns its result");
  }

  private static Map<String, String> snapshot(Path dir) throws Exception {
    Map<String, String> m = new java.util.TreeMap<>();
    if (!Files.isDirectory(dir)) {
      return m;
    }
    try (var w = Files.walk(dir)) {
      for (Path p : w.toList()) {
        String rel = dir.relativize(p).toString().replace('\\', '/');
        m.put(rel + (Files.isDirectory(p) ? "/" : ""), Files.isDirectory(p) ? "" : read(p));
      }
    }
    m.remove("/");
    return m;
  }

  private static void check(boolean ok, String what) {
    checks++;
    if (!ok) {
      System.out.println("FAIL: " + what);
      System.exit(1);
    }
  }

  private static void write(Path p, String s) throws Exception {
    Files.createDirectories(p.getParent());
    Files.writeString(p, s, StandardCharsets.UTF_8);
  }

  private static String read(Path p) throws Exception {
    return Files.readString(p, StandardCharsets.UTF_8);
  }
}
