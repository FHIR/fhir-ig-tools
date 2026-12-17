package org.hl7.fhir.jekyll.test.site;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.hl7.fhir.jekyll.Shim;
import org.hl7.fhir.jekyll.ShimException;
import org.hl7.fhir.jekyll.io.SiteFiles;
import org.hl7.fhir.utilities.filesystem.ManagedFileAccess;

/**
 * Runs jekyll.jar's own copy of FHIR Core's ManagedFileAccess with nothing else on the class path.
 * The build excludes every transitive dependency of org.hl7.fhir.utilities, on the understanding
 * that ManagedFileAccess needs only the JDK. This check loads it, sets each policy and builds a
 * small site, so a Core release that adds a dependency there fails here (NoClassDefFoundError)
 * and not in a user's build. Exits 1 on the first failure.
 * usage: java -cp jekyll.jar:test-classes org.hl7.fhir.jekyll.test.site.ManagedPolicyCheck
 */
public final class ManagedPolicyCheck {
  private static int checks;

  public static void main(String[] args) throws Exception {
    Path root = Files.createTempDirectory("shim-policy").toRealPath();
    Path src = root.resolve("site/src");
    Path dest = root.resolve("site/out");
    Path outside = root.resolve("outside");
    Files.createDirectories(src.resolve("_includes"));
    Files.createDirectories(outside);
    Files.writeString(src.resolve("_config.yml"), "title: T\n");
    Files.writeString(src.resolve("_includes/part.html"), "<b>{{ include.x }}</b>");
    Files.writeString(src.resolve("index.md"), "---\n---\n# {{ site.title }}\n\n{% include part.html x=\"1\" %}\n");
    Files.writeString(src.resolve("asset.txt"), "static");
    Files.writeString(outside.resolve("secret.txt"), "secret");
    Shim.Options options = new Shim.Options().log(line -> { });

    List<String> savedPaths = ManagedFileAccess.getAllowedPaths();
    ManagedFileAccess.FileAccessPolicy savedPolicy = ManagedFileAccess.getAccessPolicy();
    try {
      // Only the site is allowed: the build works, and nothing outside it can be seen.
      ManagedFileAccess.setAllowedPaths(List.of(root.resolve("site").toString()));
      Shim.build(src, dest, options);
      String html = Files.readString(dest.resolve("index.html"));
      check(html.contains("<h1 id=\"t\">T</h1>") && html.contains("<b>1</b>"), "page rendered under the policy: " + html);
      check(Files.readString(dest.resolve("asset.txt")).equals("static"), "static file copied under the policy");
      check(!SiteFiles.exists(outside.resolve("secret.txt")), "a path outside the allowed roots does not exist to the site");
      try {
        SiteFiles.readAllBytes(outside.resolve("secret.txt"));
        check(false, "reading outside the allowed roots must fail");
      } catch (java.io.IOException expected) {
        check(true, "read refused");
      }
      try {
        Shim.build(src, outside.resolve("out"), options);
        check(false, "a destination outside the allowed roots must fail");
      } catch (ShimException expected) {
        check(!Files.exists(outside.resolve("out")), "nothing written outside the allowed roots");
      }

      // No file access at all: the build fails cleanly.
      ManagedFileAccess.setAccessPolicy(ManagedFileAccess.FileAccessPolicy.PROHIBITED);
      try {
        Shim.build(src, root.resolve("site/out2"), options);
        check(false, "a build with file access prohibited must fail");
      } catch (ShimException expected) {
        check(!Files.exists(root.resolve("site/out2")), "nothing written with file access prohibited");
      }
    } finally {
      ManagedFileAccess.setAccessPolicy(savedPolicy);
      ManagedFileAccess.setAllowedPaths(savedPaths);
    }
    System.out.println("ManagedPolicyCheck: " + checks + " checks passed");
  }

  private static void check(boolean ok, String what) {
    checks++;
    if (!ok) {
      System.out.println("FAIL: " + what);
      System.exit(1);
    }
  }
}
