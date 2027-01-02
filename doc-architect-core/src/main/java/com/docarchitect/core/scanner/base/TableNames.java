package com.docarchitect.core.scanner.base;

import java.util.Locale;

/**
 * Names that frameworks give to tables when the code doesn't.
 */
public final class TableNames {

    private TableNames() {
        // Utility class
    }

    /**
     * Returns a name with underscores.
     *
     * @param name for example {@code OrderLine}
     * @return for example {@code order_line}
     */
    public static String snake(String name) {
        return name.replaceAll("([a-z0-9])([A-Z])", "$1_$2").replaceAll("([A-Z]+)([A-Z][a-z])", "$1_$2").toLowerCase(Locale.ROOT);
    }

    /**
     * Returns the plural of a word, or of the last word of a name.
     *
     * @param word for example {@code category}
     * @return for example {@code categories}
     */
    public static String plural(String word) {
        if (word.matches("(?i).*[^aeiou]y")) {
            return word.substring(0, word.length() - 1) + "ies";
        }
        if (word.matches("(?i).*(s|x|z|ch|sh)")) {
            return word.matches("(?i).*[^s]s") && !word.matches("(?i).*(us|is|as)") ? word : word + "es";
        }
        return word.matches("(?i).*person") ? word.substring(0, word.length() - 4) + "ople" : word + "s";
    }
}
