package org.hl7.fhir.jekyll.io;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.file.CopyOption;
import java.nio.file.FileVisitResult;
import java.nio.file.FileVisitor;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Stream;
import org.hl7.fhir.utilities.filesystem.ManagedFileAccess;

/** The only filesystem adapter for Jekyll. Check both endpoints and each directory entry
 * against the current Core policy. Never cache a previous build's authorization. */
public final class SiteFiles {
  private static final System.Logger LOG = System.getLogger(SiteFiles.class.getName());

  private SiteFiles() {}

  private static Path checked(Path path) throws IOException {
    return ManagedFileAccess.file(path.toAbsolutePath().toString()).toPath();
  }

  /** Policy-checked path for a yes/no probe, or null when the policy refuses it. A refused path
   * answers false, like a missing one: probing above an allowed root (the destination's parents)
   * is normal. The refusal is logged at DEBUG so a wrong allow-list can still be diagnosed. */
  private static Path probe(Path path) {
    try {
      return checked(path);
    } catch (IOException e) {
      LOG.log(System.Logger.Level.DEBUG, "file access refused for {0}: {1}", path, e.getMessage());
      return null;
    }
  }

  public static boolean exists(Path p) { Path c = probe(p); return c != null && Files.exists(c); }
  public static boolean isDirectory(Path p) { Path c = probe(p); return c != null && Files.isDirectory(c); }
  public static boolean isRegularFile(Path p) { Path c = probe(p); return c != null && Files.isRegularFile(c); }
  public static long size(Path p) throws IOException { return Files.size(checked(p)); }
  public static FileTime getLastModifiedTime(Path p) throws IOException {
    return Files.getLastModifiedTime(checked(p));
  }

  public static InputStream newInputStream(Path p) throws IOException {
    return ManagedFileAccess.inStream(p.toAbsolutePath().toString());
  }

  public static byte[] readAllBytes(Path p) throws IOException {
    try (InputStream in = newInputStream(p)) {
      return in.readAllBytes();
    }
  }

  public static String readString(Path p, Charset charset) throws IOException {
    return Files.readString(checked(p), charset);
  }

  public static void writeString(Path p, String text, Charset charset) throws IOException {
    Files.writeString(checked(p), text, charset);
  }

  public static void write(Path p, List<String> lines) throws IOException {
    Files.write(checked(p), lines);
  }

  public static void copy(Path from, Path to, CopyOption... options) throws IOException {
    Files.copy(checked(from), checked(to), options);
  }

  public static void move(Path from, Path to, CopyOption... options) throws IOException {
    Files.move(checked(from), checked(to), options);
  }

  public static void createDirectories(Path p) throws IOException {
    Files.createDirectories(checked(p));
  }

  /** Staging directories sit under the destination and become public output, so they take the
   * default permissions; this is not {@code Files.createTempDirectory}'s owner-only directory. */
  public static Path createTempDirectory(Path parent, String prefix) throws IOException {
    return Files.createDirectory(checked(parent.resolve(prefix + UUID.randomUUID())));
  }

  public static void deleteIfExists(Path p) throws IOException {
    Files.deleteIfExists(checked(p));
  }

  public static Stream<Path> list(Path directory) throws IOException {
    File[] children = ManagedFileAccess.listFiles(checked(directory).toFile());
    if (children == null) throw new IOException("Cannot list " + directory);
    List<Path> paths = new ArrayList<>(children.length);
    for (File child : children) {
      Path entry = directory.resolve(child.getName());
      checked(entry);
      paths.add(entry);
    }
    return paths.stream();
  }

  /** {@link Files#walkFileTree(Path, FileVisitor)} without following links: a directory link is
   * a leaf, passed to {@code visitFile}. Every entry is checked against the policy; a refused or
   * unreadable entry goes to {@code visitFileFailed}. */
  public static void walkFileTree(Path root, FileVisitor<Path> visitor) throws IOException {
    visit(root, visitor);
  }

  private static FileVisitResult visit(Path path, FileVisitor<Path> visitor) throws IOException {
    BasicFileAttributes attributes;
    File[] children = null;
    try {
      Path real = checked(path);
      attributes = Files.readAttributes(real, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
      if (attributes.isDirectory()) {
        children = ManagedFileAccess.listFiles(real.toFile());
        if (children == null) throw new IOException("Cannot list " + path);
      }
    } catch (IOException e) {
      return Objects.requireNonNull(visitor.visitFileFailed(path, e));
    }
    if (children == null) return Objects.requireNonNull(visitor.visitFile(path, attributes));
    FileVisitResult entered = Objects.requireNonNull(visitor.preVisitDirectory(path, attributes));
    if (entered != FileVisitResult.CONTINUE) return entered;
    for (File child : children) {
      FileVisitResult result = visit(path.resolve(child.getName()), visitor);
      if (result == FileVisitResult.TERMINATE) return result;
      if (result == FileVisitResult.SKIP_SIBLINGS) break;
    }
    return Objects.requireNonNull(visitor.postVisitDirectory(path, null));
  }

  public static Stream<Path> walk(Path root) throws IOException {
    Stream.Builder<Path> paths = Stream.builder();
    walkFileTree(root, new java.nio.file.SimpleFileVisitor<>() {
      @Override public FileVisitResult preVisitDirectory(Path path, BasicFileAttributes attrs) {
        paths.add(path);
        return FileVisitResult.CONTINUE;
      }

      @Override public FileVisitResult visitFile(Path path, BasicFileAttributes attrs) {
        paths.add(path);
        return FileVisitResult.CONTINUE;
      }
    });
    return paths.build();
  }
}
