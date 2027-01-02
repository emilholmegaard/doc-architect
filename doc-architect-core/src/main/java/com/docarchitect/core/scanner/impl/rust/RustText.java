package com.docarchitect.core.scanner.impl.rust;

import com.docarchitect.core.scanner.base.SourceText;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Prepares Rust code for {@link SourceText}, which would read a lifetime such as {@code 'static} as the start of a string. */
final class RustText {

    private static final Pattern CHARACTER = Pattern.compile("b?'(?:\\\\[^']+|[^'\\\\\\n])'");

    private RustText() {
        // Utility class
    }

    /**
     * Removes comments, characters and lifetimes.
     *
     * @param content Rust code
     * @return code of the same length
     */
    static String clean(String content) {
        String text = CHARACTER.matcher(content)
            .replaceAll(match -> Matcher.quoteReplacement("0".repeat(match.group().length())));
        return SourceText.withoutComments(text.replace('\'', ' '));
    }
}
