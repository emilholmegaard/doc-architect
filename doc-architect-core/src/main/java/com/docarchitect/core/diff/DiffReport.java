package com.docarchitect.core.diff;

import com.docarchitect.core.diff.ModelChange.Severity;

import java.util.List;
import java.util.Locale;

/**
 * Formats architecture changes as Markdown.
 */
public final class DiffReport {

    private DiffReport() {
        // Utility class
    }

    /**
     * Creates a Markdown report with the most severe changes first.
     *
     * @param changes changes from {@link ModelDiff}
     * @return Markdown document
     */
    public static String toMarkdown(List<ModelChange> changes) {
        StringBuilder sb = new StringBuilder("# Architecture Changes\n\n");
        if (changes.isEmpty()) {
            return sb.append("No changes compared with the baseline.\n").toString();
        }
        List<ModelChange> breaking = withSeverity(changes, Severity.BREAKING);
        List<ModelChange> significant = withSeverity(changes, Severity.SIGNIFICANT);
        sb.append(changes.size()).append(changes.size() == 1 ? " change: " : " changes: ")
            .append(breaking.size()).append(" breaking, ")
            .append(significant.size()).append(" significant.\n");
        appendTable(sb, "Breaking Changes", breaking);
        appendTable(sb, "Significant Changes", significant);
        appendTable(sb, "Other Changes", withSeverity(changes, Severity.MINOR));
        return sb.toString();
    }

    private static List<ModelChange> withSeverity(List<ModelChange> changes, Severity severity) {
        return changes.stream().filter(change -> change.severity() == severity).toList();
    }

    private static void appendTable(StringBuilder sb, String title, List<ModelChange> changes) {
        if (changes.isEmpty()) {
            return;
        }
        sb.append("\n## ").append(title).append("\n\n| Change | Type | Element | Details |\n|---|---|---|---|\n");
        for (ModelChange change : changes) {
            sb.append("| ").append(change.kind().name().toLowerCase(Locale.ROOT))
                .append(" | ").append(change.category())
                .append(" | ").append(escape(change.subject()))
                .append(" | ").append(escape(change.detail())).append(" |\n");
        }
    }

    private static String escape(String text) {
        return text.replace("|", "\\|").replace("<", "&lt;").replace("\n", " ");
    }
}
