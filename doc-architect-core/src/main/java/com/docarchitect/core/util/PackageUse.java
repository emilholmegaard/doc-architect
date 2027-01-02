package com.docarchitect.core.util;

import java.util.Collection;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Text that says which files make one package depend on another, such as "5 files: a/B.php, a/C.php, ...".
 *
 * <p>It is the description of the relationship, so that saved models have it too.</p>
 */
public final class PackageUse {

    /** Number of files that a description names. */
    public static final int MAX_EXAMPLES = 3;
    private static final Pattern TEXT = Pattern.compile("(\\d+) files?: (.*)");

    private PackageUse() {
        // Utility class
    }

    /**
     * Describes the files that import another package.
     *
     * @param files paths inside the project, sorted
     * @return number of files and the first ones
     */
    public static String describe(Collection<String> files) {
        return files.size() + (files.size() == 1 ? " file: " : " files: ")
            + files.stream().limit(MAX_EXAMPLES).collect(Collectors.joining(", ")) + (files.size() > MAX_EXAMPLES ? ", ..." : "");
    }

    /**
     * Returns the number of files in a description.
     *
     * @param description text from {@link #describe(Collection)}, or another text from an older version
     * @return number of files, or 0 if the text doesn't have it
     */
    public static int files(String description) {
        Matcher matcher = TEXT.matcher(String.valueOf(description));
        return matcher.matches() ? Integer.parseInt(matcher.group(1)) : 0;
    }

    /**
     * Returns the files in a description.
     *
     * @param description text from {@link #describe(Collection)}, or another text from an older version
     * @return up to three paths
     */
    public static List<String> examples(String description) {
        Matcher matcher = TEXT.matcher(String.valueOf(description));
        return matcher.matches()
            ? Stream.of(matcher.group(2).split(", ")).filter(file -> !file.equals("...")).toList() : List.of();
    }
}
