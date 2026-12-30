package com.docarchitect.core.scanner;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ScanContextTest extends ScannerTestBase {

    @Test
    void findFiles_withDoubleStarPattern_findsFilesInRootAndSubdirectories() throws IOException {
        Path root = createFile("pom.xml", "");
        Path nested = createFile("service/pom.xml", "");

        assertThat(context.findFiles("**/pom.xml")).containsExactlyInAnyOrder(root, nested);
    }

    @Test
    void findFiles_byDefault_skipsTestCodeAndDependencies() throws IOException {
        Path source = createFile("src/main/java/Order.java", "");
        createFile("src/test/java/OrderFixture.java", "");
        createFile("src/main/java/OrderTest.java", "");
        createFile("node_modules/lib/Lib.java", "");

        assertThat(context.findFiles("**/*.java")).containsExactly(source);
        assertThat(createContextWithTestCode().findFiles("**/*.java")).hasSize(3);
    }

    @Test
    void findFiles_whenProjectIsBelowTestDirectory_stillFindsSources() throws IOException {
        Path source = createFile("test/project/app.py", "");

        assertThat(createContext(List.of(tempDir.resolve("test/project"))).findFiles("**/*.py")).containsExactly(source);
    }

    @Test
    void findFiles_withCustomTestCodePatterns_replacesDefaults() throws IOException {
        createFile("spike/Main.java", "");
        Path test = createFile("src/test/java/Fixture.java", "");
        ScanContext custom = createContext(Map.of(ScanContext.CONFIG_TEST_CODE_PATTERNS, List.of("spike/**")));

        assertThat(custom.findFiles("**/*.java")).containsExactly(test);
    }

    @Test
    void findFiles_withOverlappingSourcePaths_returnsEachFileOnce() throws IOException {
        Path file = createFile("a/b.sql", "");

        assertThat(createContext(List.of(tempDir, tempDir.resolve("a"))).findFiles("**/*.sql")).containsExactly(file);
    }
}
