package com.docarchitect.core.util;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests for {@link PackageUse}.
 */
class PackageUseTest {

    @Test
    void describe_withManyFiles_keepsCountAndFirstFiles() {
        String text = PackageUse.describe(List.of("a", "b", "c", "d"));

        assertThat(text).isEqualTo("4 files: a, b, c, ...");
        assertThat(PackageUse.files(text)).isEqualTo(4);
        assertThat(PackageUse.examples(text)).containsExactly("a", "b", "c");
        assertThat(PackageUse.describe(List.of("a"))).isEqualTo("1 file: a");
    }

    @Test
    void files_withTextFromOlderVersion_isUnknown() {
        assertThat(PackageUse.files("Package dependency")).isZero();
        assertThat(PackageUse.files(null)).isZero();
        assertThat(PackageUse.examples("Package dependency")).isEmpty();
    }
}
