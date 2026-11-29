package qupath.ext.cianalysis;

import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.time.Instant;

final class RunFiles implements AutoCloseable {
    private static final org.slf4j.Logger LOGGER = LoggerFactory.getLogger(RunFiles.class);
    private static final String LOCK_NAME = ".active";
    private final Path path;
    private final FileChannel channel;
    private final FileLock lock;

    private RunFiles(Path path, FileChannel channel, FileLock lock) {
        this.path = path;
        this.channel = channel;
        this.lock = lock;
    }

    static RunFiles create() throws IOException {
        var parent = Files.createDirectories(base());
        var path = Files.createTempDirectory(parent, "run-");
        try {
            var channel = FileChannel.open(path.resolve(LOCK_NAME), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            try {
                return new RunFiles(path, channel, channel.lock());
            } catch (IOException | RuntimeException error) {
                channel.close();
                throw error;
            }
        } catch (IOException | RuntimeException error) {
            remove(path);
            throw error;
        }
    }

    static void cleanStale() {
        var cutoff = Instant.now().minus(Duration.ofDays(2));
        if (!Files.isDirectory(base(), LinkOption.NOFOLLOW_LINKS))
            return;
        try (var paths = Files.newDirectoryStream(base(), "run-*")) {
            for (var path : paths) {
                if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)
                        || Files.getLastModifiedTime(path, LinkOption.NOFOLLOW_LINKS).toInstant().isAfter(cutoff))
                    continue;
                var lockPath = path.resolve(LOCK_NAME);
                if (!Files.isRegularFile(lockPath, LinkOption.NOFOLLOW_LINKS))
                    continue;
                boolean stale;
                try (var channel = FileChannel.open(lockPath, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
                     var lock = channel.tryLock()) {
                    stale = lock != null;
                } catch (OverlappingFileLockException | IOException error) {
                    continue;
                }
                // A released run directory is never reused by another process.
                if (stale)
                    remove(path);
            }
        } catch (IOException error) {
            LOGGER.debug("Could not check temporary CI Analysis runs", error);
        }
    }

    private static Path base() {
        return Path.of(System.getProperty("java.io.tmpdir"), "qupath-ci-analysis");
    }

    Path path() {
        return path;
    }

    @Override
    public synchronized void close() {
        if (!channel.isOpen())
            return;
        try (channel; lock) {
            // The lock stays held for as long as the output is open in QuPath.
        } catch (IOException error) {
            LOGGER.debug("Could not release CI Analysis run lock", error);
        }
        remove(path);
    }

    private static void remove(Path folder) {
        try {
            var anchor = folder.getParent().toRealPath().resolve(folder.getFileName());
            if (!folder.toRealPath().equals(anchor)) {
                Files.deleteIfExists(folder);
                return;
            }
            Files.walkFileTree(folder, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attributes) throws IOException {
                    // Windows junctions can be reported as directories even without FOLLOW_LINKS.
                    if (!directory.toRealPath().equals(anchor.resolve(folder.relativize(directory)))) {
                        Files.deleteIfExists(directory);
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                    Files.deleteIfExists(file);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(Path directory, IOException error) throws IOException {
                    if (error != null)
                        throw error;
                    Files.deleteIfExists(directory);
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException error) {
            LOGGER.debug("Could not remove CI Analysis run {}", folder, error);
        }
    }
}
