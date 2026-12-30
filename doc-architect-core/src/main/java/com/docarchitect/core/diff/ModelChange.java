package com.docarchitect.core.diff;

import java.util.Objects;

/**
 * One difference between two architecture models.
 *
 * @param kind what happened
 * @param category what kind of element changed, for example "API endpoint"
 * @param subject the element that changed
 * @param detail description of the change; empty for added and removed elements
 * @param breaking whether consumers of the element may stop working
 */
public record ModelChange(Kind kind, String category, String subject, String detail, boolean breaking) {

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
        if (detail == null) {
            detail = "";
        }
    }
}
