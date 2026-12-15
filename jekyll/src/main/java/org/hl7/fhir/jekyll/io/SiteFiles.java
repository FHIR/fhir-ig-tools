package org.hl7.fhir.jekyll.io;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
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
import java.util.UUID;
import java.util.stream.Stream;
import org.hl7.fhir.utilities.filesystem.ManagedFileAccess;

/** The only filesystem adapter for Jekyll. Check both endpoints and each directory entry
 * against the current Core policy. Never cache a previous build's authorization. */
public final class SiteFiles {
  private SiteFiles() {}

  private static Path checked(Path path) throws IOException {
    return ManagedFileAccess.file(path.toAbsolutePath().toString()).toPath();
  }

  private static Path metadata(Path path) {
    try {
      return checked(path);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  public static boolean exists(Path p) { return Files.exists(metadata(p)); }
  public static boolean isDirectory(Path p) { return Files.isDirectory(metadata(p)); }
  public static boolean isRegularFile(Path p) { return Files.isRegularFile(metadata(p)); }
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

  /** The cleaner can skip the staging directory. Directory links are leaves during tree walks. */
  public static void walkFileTree(Path root, FileVisitor<Path> visitor) throws IOException {
    BasicFileAttributes attributes = Files.readAttributes(checked(root), BasicFileAttributes.class,
        LinkOption.NOFOLLOW_LINKS);
    if (!attributes.isDirectory()) {
      visitor.visitFile(root, attributes);
    } else if (visitor.preVisitDirectory(root, attributes) == FileVisitResult.CONTINUE) {
      for (Path child : list(root).toList()) walkFileTree(child, visitor);
      visitor.postVisitDirectory(root, null);
    }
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
