package org.hl7.fhir.jekyll.site;

import java.nio.file.Path;
import org.hl7.fhir.jekyll.io.SiteFiles;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.hl7.fhir.jekyll.Shim;
import org.hl7.fhir.jekyll.ShimException;

/**
 * One `jekyll build`: read, render (parallel), write; Jekyll's console lines go to the log callback.
 * Behind {@link Shim#build} and the CLI ({@link Main}).
 */
public final class Builder {
  private Builder() {}

  // Never return a workspace to the caller while it still has live writers.
  private static InterruptedException joinWorker(Thread worker, AtomicBoolean cancelled) {
    InterruptedException interrupted = null;
    while (worker.isAlive()) {
      try {
        worker.join();
      } catch (InterruptedException e) {
        cancelled.set(true);
        interrupted = e;
        worker.interrupt();
      }
    }
    if (interrupted != null) Thread.currentThread().interrupt();
    return interrupted;
  }

  static void stopWorkers(java.util.concurrent.ExecutorService workers) {
    workers.shutdownNow();
    boolean interrupted = false;
    while (!workers.isTerminated()) {
      try {
        workers.awaitTermination(1, java.util.concurrent.TimeUnit.MINUTES);
      } catch (InterruptedException e) {
        interrupted = true;
      }
    }
    if (interrupted) Thread.currentThread().interrupt();
  }

  /** Runs {@link #buildHere} on a thread with a large stack (deep Liquid/kramdown recursion needs no -Xss). */
  public static Shim.Result build(Path source, Path dest, Shim.Options options) throws ShimException {
    AtomicBoolean cancelled = new AtomicBoolean();
    Object[] out = new Object[1];
    Throwable[] failure = new Throwable[1];
    java.time.ZoneId zone = options.timeZone() == null
        ? org.hl7.fhir.jekyll.liquid.RubyTime.buildZone() : options.timeZone();
    Thread t = new Thread(null, () -> org.hl7.fhir.jekyll.liquid.RubyTime.inZone(zone, () -> {
      try {
        out[0] = buildHere(source, dest, options, cancelled);
      } catch (Throwable e) {
        failure[0] = e;
      }
    }), "jekyll-shim", 512L << 20);
    t.start();
    InterruptedException interruption = joinWorker(t, cancelled);
    // The commit decides the outcome. An interrupt that lands after it leaves a complete
    // destination: return the result, with the caller's interrupt flag still set by joinWorker.
    if (interruption != null && out[0] == null) throw new ShimException("interrupted", interruption, false);
    if (failure[0] instanceof ShimException) {
      throw (ShimException) failure[0];
    }
    if (failure[0] != null) {
      throw new ShimException(String.valueOf(failure[0].getMessage()), failure[0], false);
    }
    return (Shim.Result) out[0];
  }

  /**
   * The build on the calling thread. Logs "Liquid Exception: …" and the --trace hint, then throws a
   * render-failure {@link ShimException}, where Jekyll exits 1; other failures propagate as thrown.
   */
  static Shim.Result buildHere(Path source, Path dest, Shim.Options options, AtomicBoolean cancelled) throws Exception {
    Consumer<String> log = options.log();
    long t0 = System.nanoTime();
    Path cfg = options.configFile();
    java.util.Map<String, Object> config = cfg == null ? null : Site.readConfig(cfg);
    if (options.safe()) {
      if (config == null) config = new java.util.LinkedHashMap<>();
      config.put("safe", true);
    }
    Site site = new Site(source, dest, config, null);
    site.cancelled = cancelled::get;
    Path implicit = site.source.resolve("_config.yml");
    boolean ignoredImplicit = false;
    if (cfg == null && SiteFiles.isRegularFile(implicit)) {
      if (options.safe()) ignoredImplicit = true;
      else cfg = implicit;
    }
    log.accept("Configuration file: " + (cfg == null ? "none" : cfg));
    if (ignoredImplicit) {
      // Unlike Ruby Jekyll's --safe, safe mode here does not trust configuration found in the source.
      log.accept("                    safe mode ignores " + implicit + "; pass it with --config to use it");
    }
    log.accept("            Source: " + site.source);
    log.accept("       Destination: " + site.dest);
    log.accept(" Incremental build: disabled. Enable with --incremental");
    log.accept("      Generating... ");
    JekyllRenderer renderer = new JekyllRenderer();
    renderer.includeProvider = options.includeProvider();
    renderer.markdownSafety = options.markdownSafety();
    boolean timing = System.getenv("SHIM_TIMING") != null;
    long a, b, c, d, e;
    List<String> warnings = new ArrayList<>();
    List<String> securityWarnings = new ArrayList<>();
    List<String> late = List.of();
    boolean committed = false;
    try {
      a = System.nanoTime();
      site.read();
      b = System.nanoTime();
      renderer.prepare(site);
      site.prepareOutput();
      c = System.nanoTime();
      Thread statics = new Thread(() -> {
        try {
          site.writeStatics();
        } catch (java.io.IOException ex) {
          throw new java.io.UncheckedIOException(ex);
        }
      }, "statics");
      java.util.concurrent.atomic.AtomicReference<Throwable> staticsFailure = new java.util.concurrent.atomic.AtomicReference<>();
      statics.setUncaughtExceptionHandler((th, ex) -> staticsFailure.set(ex));
      statics.start(); // static copies overlap with rendering
      try {
        Main.renderAll(site, renderer, options.renderThreads() > 0 ? options.renderThreads() : Main.renderThreads());
      } finally {
        joinWorker(statics, cancelled);
      }
      d = System.nanoTime();
      for (Site.Page p : site.pages) {
        for (String w : p.warnings) {
          warnings.add(w);
          log.accept("    Liquid Warning: " + w);
        }
        for (String sw : p.securityWarnings) {
          securityWarnings.add(sw);
          log.accept("  Kramdown Security Warning: " + sw);
        }
      }
      if (staticsFailure.get() != null) {
        throw new RuntimeException(staticsFailure.get());
      }
      if (options.rescanStaticsAfterRender()) {
        late = site.copyLateStatics();
      }
      // A callback may have consumed the worker interrupt. Cancellation still belongs to the caller.
      if (cancelled.get() || Thread.currentThread().isInterrupted()) throw new InterruptedException("build cancelled");
      site.commitOutput();
      committed = true;
      e = System.nanoTime();
      if (timing) {
        System.err.printf(Locale.ROOT, "SHIM_TIMING config=%.2fs read=%.2fs prepare=%.2fs render=%.2fs write=%.2fs pages=%d static=%d%n",
            (a - t0) / 1e9, (b - a) / 1e9, (c - b) / 1e9, (d - c) / 1e9, (e - d) / 1e9, site.pages.size(), site.staticFiles.size());
      }
      String includeStats = System.getenv("SHIM_INCLUDE_STATS");
      if (includeStats != null) {
        Main.reportIncludeUse(site, renderer, includeStats);
      }
    } catch (PageRenderer.RenderException ex) {
      log.accept("  Liquid Exception: " + ex.getMessage());
      log.accept("             Error: Run jekyll build --trace for more information.");
      throw new ShimException(ex.getMessage(), ex, true);
    } finally {
      if (!committed) {
        site.abortOutput();
      }
    }
    long end = System.nanoTime();
    log.accept(String.format(Locale.ROOT, "                    done in %.3f seconds.", (end - t0) / 1e9));
    log.accept(" Auto-regeneration: disabled. Use --watch to enable.");
    return new Shim.Result(site.pages.size(), site.staticFiles.size(), warnings, securityWarnings,
        renderer.inclusionsByName.size(), renderer.includesFromProvider.get(), late, b - a, c - b, d - c, e - d, end - t0);
  }
}
