/*
 * Copyright (c) 2026, WSO2 LLC. (http://www.wso2.com) All Rights Reserved.
 *
 * WSO2 LLC. licenses this file to you under the Apache License,
 * Version 2.0 (the "License"); you may not use this file except
 * in compliance with the License.
 * You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */

package io.ballerina.stdlib.http.api.logging.accesslog;

import io.ballerina.stdlib.http.api.logging.util.RotationPolicy;
import org.testng.SkipException;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

import java.io.IOException;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.logging.Formatter;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.stream.Stream;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertThrows;
import static org.testng.Assert.assertTrue;

/**
 * Unit tests for {@link HttpRollingFileHandler} when used with {@link RotationPolicy#NONE}, which is how access and
 * trace log files are opened when no {@code rotation} is configured: parent directories are created, the file is
 * locked with a {@code .lck} file, the path is used literally and the file is never rotated.
 */
public class HttpNoRotationFileHandlerTest {

    private Path tempDir;

    private static final class PlainFormatter extends Formatter {
        @Override
        public String format(LogRecord record) {
            return record.getMessage() + System.lineSeparator();
        }
    }

    @BeforeMethod
    public void setup() throws IOException {
        tempDir = Files.createTempDirectory("http-log-no-rotation-test");
    }

    @AfterMethod
    public void cleanUp() throws IOException {
        if (tempDir == null || !Files.exists(tempDir)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(tempDir)) {
            paths.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // Best effort - a leftover temp file must not fail the test.
                }
            });
        }
    }

    private HttpRollingFileHandler open(Path path) throws IOException {
        HttpRollingFileHandler handler =
                new HttpRollingFileHandler(path.toString(), RotationPolicy.NONE, 0, 0, 0, true, "UTF-8");
        handler.setFormatter(new PlainFormatter());
        return handler;
    }

    private static void publish(HttpRollingFileHandler handler, String message) {
        handler.publish(new LogRecord(Level.INFO, message));
    }

    @Test(description = "Missing parent directories of the log file are created")
    public void testMissingParentDirectoriesAreCreated() throws IOException {
        Path logFile = tempDir.resolve("missing").resolve("sub").resolve("access.log");
        assertFalse(Files.exists(logFile.getParent()));

        HttpRollingFileHandler handler = open(logFile);
        try {
            publish(handler, "entry");
        } finally {
            handler.close();
        }

        assertTrue(Files.isDirectory(logFile.getParent()), "Parent directories were not created");
        assertEquals(Files.readString(logFile, StandardCharsets.UTF_8), "entry" + System.lineSeparator());
    }

    @Test(description = "A % in the path is used literally and not treated as a pattern code")
    public void testPercentInPathIsLiteral() throws IOException {
        Path dir = tempDir.resolve("a%hb%gc%u%%d");
        Path logFile = dir.resolve("log%t%h.log");

        HttpRollingFileHandler handler = open(logFile);
        try {
            publish(handler, "entry");
        } finally {
            handler.close();
        }

        assertTrue(Files.isRegularFile(logFile), "Log file was not created at the literal path");
        assertEquals(Files.readString(logFile, StandardCharsets.UTF_8), "entry" + System.lineSeparator());
        try (Stream<Path> files = Files.list(dir)) {
            List<String> names = files.map(p -> p.getFileName().toString()).toList();
            assertEquals(names, List.of("log%t%h.log"), "Unexpected files next to the log file");
        }
    }

    @Test(description = "While the handler is open the file is locked with <path>.lck and a second handler fails")
    public void testSecondHandlerOnLockedFileFails() throws IOException {
        Path logFile = tempDir.resolve("locked").resolve("access.log");

        HttpRollingFileHandler first = open(logFile);
        try {
            assertTrue(Files.exists(Path.of(logFile + ".lck")), "Lock file was not created");
            // Within one JVM, FileChannel.tryLock() reports a lock held by the same JVM as this unchecked
            // exception. A lock held by another process surfaces as an IOException instead.
            assertThrows(OverlappingFileLockException.class, () -> open(logFile));
            assertFalse(Files.exists(tempDir.resolve("locked").resolve("access.log.1")),
                        "A second file must not be created next to the locked one");
        } finally {
            first.close();
        }

        assertFalse(Files.exists(Path.of(logFile + ".lck")), "Lock file was not removed on close");
        // The lock is released on close, so the file can be opened again.
        HttpRollingFileHandler second = open(logFile);
        second.close();
    }

    @Test(description = "Two spellings of the same lock file are the same file, so the second handler fails")
    public void testSecondHandlerOnSameFileWithDifferentSpellingFails() throws IOException {
        Path logFile = tempDir.resolve("spelling").resolve("access.log");
        Files.createDirectories(tempDir.resolve("spelling").resolve("sub"));

        HttpRollingFileHandler first = open(logFile);
        try {
            Path sameFile = tempDir.resolve("spelling").resolve("sub").resolve("..").resolve("access.log");
            assertThrows(OverlappingFileLockException.class, () -> open(sameFile));
        } finally {
            first.close();
        }
    }

    @Test(description = "Names that differ only in case are one file on a case-insensitive file system, so the "
            + "second handler fails before it opens a channel on the lock file")
    public void testSecondHandlerOnFileNameWithOtherCaseFails() throws IOException {
        Path dir = tempDir.resolve("case");
        Files.createDirectories(dir);
        Path logFile = dir.resolve("access.log");
        HttpRollingFileHandler first = open(logFile);
        try {
            if (!Files.exists(dir.resolve("ACCESS.LOG.LCK"))) {
                throw new SkipException("The file system is case-sensitive");
            }
            assertThrows(OverlappingFileLockException.class, () -> open(dir.resolve("ACCESS.LOG")));
        } finally {
            first.close();
        }
    }

    @Test(description = "A hard link to the lock file is the same file, so the second handler fails")
    public void testSecondHandlerOnHardLinkedFileFails() throws IOException {
        Path dir = tempDir.resolve("hard");
        Files.createDirectories(dir);
        Path logFile = dir.resolve("access.log");
        Path linkedLog = dir.resolve("linked.log");
        HttpRollingFileHandler first = open(logFile);
        try {
            try {
                Files.createLink(Path.of(linkedLog + ".lck"), Path.of(logFile + ".lck"));
            } catch (UnsupportedOperationException | IOException e) {
                throw new SkipException("Hard links are not supported here: " + e);
            }
            assertThrows(OverlappingFileLockException.class, () -> open(linkedLog));
        } finally {
            first.close();
        }
    }

    @Test(description = "Different files behind a symbolic link and a '..' segment do not share a lock key")
    public void testDifferentFilesBehindSymbolicLinkAreNotRejected() throws IOException {
        // Windows resolves a '..' segment before it follows a link, so "link/../access.log" is "access.log" there.
        if (System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows")) {
            throw new SkipException("A '..' segment after a symbolic link is resolved lexically on Windows");
        }
        Path root = tempDir.resolve("linked");
        Path other = root.resolve("other").resolve("sub");
        Files.createDirectories(other);
        Path link = root.resolve("link");
        try {
            Files.createSymbolicLink(link, other);
        } catch (UnsupportedOperationException | IOException e) {
            throw new SkipException("Symbolic links cannot be created here: " + e.getMessage());
        }

        // root/link/../access.log is root/other/access.log, a different file from root/access.log.
        HttpRollingFileHandler first = open(root.resolve("access.log"));
        try {
            HttpRollingFileHandler second = open(link.resolve("..").resolve("access.log"));
            second.close();
        } finally {
            first.close();
        }
    }

    @Test(description = "A file without rotation is never rotated, however much is written")
    public void testFileIsNeverRotated() throws IOException {
        Path logFile = tempDir.resolve("access.log");
        HttpRollingFileHandler handler = open(logFile);
        StringBuilder expected = new StringBuilder();
        try {
            for (int i = 0; i < 500; i++) {
                String message = "entry-" + i + "-" + "x".repeat(100);
                publish(handler, message);
                expected.append(message).append(System.lineSeparator());
            }
        } finally {
            handler.close();
        }

        try (Stream<Path> files = Files.list(tempDir)) {
            assertEquals(files.map(p -> p.getFileName().toString()).toList(), List.of("access.log"));
        }
        assertEquals(Files.readString(logFile, StandardCharsets.UTF_8), expected.toString());
    }

    @Test(description = "Existing content is kept: the handler appends to the file")
    public void testExistingContentIsAppendedTo() throws IOException {
        Path logFile = tempDir.resolve("access.log");
        Files.writeString(logFile, "old" + System.lineSeparator());

        HttpRollingFileHandler handler = open(logFile);
        try {
            publish(handler, "new");
        } finally {
            handler.close();
        }

        assertEquals(Files.readString(logFile, StandardCharsets.UTF_8),
                     "old" + System.lineSeparator() + "new" + System.lineSeparator());
    }
}
