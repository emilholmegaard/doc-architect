package com.docarchitect.core.model;

import java.util.Objects;

/**
 * Shows where a connection between two containers was found, so a reader can check it.
 *
 * @param sourceId container that uses the other one
 * @param targetId container that is used
 * @param kind what was found
 * @param text the library, address or endpoint
 * @param file path relative to the project, with slashes, or null
 * @param line line in the file, or 0 if it isn't known
 */
public record Trace(String sourceId, String targetId, Kind kind, String text, String file, int line) {

    /** What shows a connection. */
    public enum Kind {
        /** A library that connects to the product. */
        LIBRARY,
        /** An address in a configuration file. */
        SETTING,
        /** An address in code. */
        CODE,
        /** An endpoint that another system calls when something happens. */
        WEBHOOK_IN,
        /** Calls to addresses that others have registered. */
        WEBHOOK_OUT,
        /** An endpoint where another system sends users back to, usually after they signed in. */
        SIGN_IN
    }

    /**
     * Validates the trace.
     */
    public Trace {
        Objects.requireNonNull(sourceId, "sourceId must not be null");
        Objects.requireNonNull(targetId, "targetId must not be null");
        Objects.requireNonNull(kind, "kind must not be null");
        Objects.requireNonNull(text, "text must not be null");
    }
}
