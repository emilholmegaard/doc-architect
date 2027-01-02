package com.docarchitect.core.scanner.impl.php;

import java.util.Locale;

/**
 * Names that Laravel works out from other names.
 */
final class PhpNames {

    private PhpNames() {
        // Utility class
    }

    /**
     * Converts the name of a class to the name of a column or variable.
     *
     * @param className for example {@code UserProfile}
     * @return for example {@code user_profile}
     */
    static String snake(String className) {
        return className.replaceAll("(?<=[a-z0-9])(?=[A-Z])", "_").toLowerCase(Locale.ROOT);
    }

    /**
     * Returns the table of a model that doesn't name one.
     *
     * @param className for example {@code UserProfile}
     * @return for example {@code user_profiles}
     */
    static String tableOf(String className) {
        return plural(snake(className));
    }

    /**
     * Returns the plural of a name.
     *
     * @param word for example {@code category}
     * @return for example {@code categories}
     */
    static String plural(String word) {
        if (word.matches(".*[^aeiou]y")) {
            return word.substring(0, word.length() - 1) + "ies";
        }
        if (word.matches(".*(?:^|_)(?:person|child)")) {
            return word.endsWith("child") ? word + "ren" : word.substring(0, word.length() - 6) + "people";
        }
        if (word.matches(".*(?:^|_)(?:information|equipment|news|series|feedback|metadata|media)")) {
            return word;
        }
        return word.matches(".*(?:s|x|z|ch|sh)") ? word + "es" : word + "s";
    }
}
