package com.docarchitect.core.util;

import java.util.regex.Pattern;

/**
 * Recognizes code that doesn't run with the system, such as tests, examples and scripts.
 */
public final class SupportFiles {

    private static final Pattern PATHS = Pattern.compile("(?:^|/)(?:\\.[^/]+|specs?|tests?|__tests__|e2e|fixtures?|factories|stories|story|storybook|mocks?|__mocks__|examples?"
        + "|example-apps|samples?|scripts?|migrat(?:e|ions?)|node_modules|vendor|lib_npm|openapi|docs?)/|[._-](?:spec|test|stories|fixture|e2e|e2e-spec)\\.\\w+$|[._-]e2e\\.\\w+$|(?:^|/)docs\\.go$");

    private SupportFiles() {
        // Utility class
    }

    /**
     * Tells whether a file only supports the development of the system.
     *
     * @param path path relative to the project
     * @return true for tests, examples, migrations, scripts and the code of libraries
     */
    public static boolean matches(String path) {
        return PATHS.matcher(path.replace('\\', '/')).find();
    }
}
