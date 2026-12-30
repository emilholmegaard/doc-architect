package com.docarchitect.core.diff;

import java.util.Objects;

/**
 * One difference between two architecture models.
 *
 * @param kind what happened
 * @param category what kind of element changed, for example "API endpoint"
 * @param subject the element that changed
 * @param detail description of the change; empty for added and removed elements
 * @param severity how much attention the change needs
 */
public record ModelChange(Kind kind, String category, String subject, String detail, Severity severity) {

    /** How much attention a change needs, from least to most. */
    public enum Severity {
        /** Part of normal development. */
        MINOR,
        /** Changes the structure of the system, so somebody should look at it. */
        SIGNIFICANT,
        /** Consumers of the element may stop working. */
        BREAKING
    }

    /** Kind of change. */
    public enum Kind {
        /** The element is new. */
        ADDED,
        /** The element no longer exists. */
        REMOVED,
        /** The element exists in both models with different properties. */
        CHANGED
    }

    /**
     * Compact constructor with validation.
     */
    public ModelChange {
        Objects.requireNonNull(kind, "kind must not be null");
        Objects.requireNonNull(category, "category must not be null");
        Objects.requireNonNull(subject, "subject must not be null");
        Objects.requireNonNull(severity, "severity must not be null");
        if (detail == null) {
            detail = "";
        }
    }
}
