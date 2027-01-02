package com.docarchitect.core.scanner.impl.go;

import com.docarchitect.core.scanner.ScanContext;
import com.docarchitect.core.scanner.base.AbstractPackageDependencyScanner;

import java.nio.file.Path;
import java.util.regex.Pattern;

/**
 * Tells which Go files aren't part of the program.
 */
final class GoFiles {

    /** Pretend servers and data for tests, which aren't always in files with the name "_test.go". */
    private static final Pattern TEST_DIRECTORY = Pattern.compile("(^|.*/)(fixtures?|testdata|mocks?|testutils?)/.*");
    /** Copies of structs as they were when the migration was written. */
    private static final Pattern MIGRATION_DIRECTORY = Pattern.compile("(^|.*/)migrations?/.*");

    private GoFiles() {
        // Utility class
    }

    static boolean isForTests(ScanContext context, Path file) {
        return isForTests(AbstractPackageDependencyScanner.relativePath(context, file));
    }

    static boolean isForTests(String path) {
        return TEST_DIRECTORY.matcher(path).matches();
    }

    static boolean isMigration(ScanContext context, Path file) {
        return MIGRATION_DIRECTORY.matcher(AbstractPackageDependencyScanner.relativePath(context, file)).matches();
    }
}
