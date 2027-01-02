package com.docarchitect.cli;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Answers questions about the findings of other tools, such as security scanners.
 *
 * <p>The findings are JSON files in the format of
 * <a href="https://github.com/zeljkoobrenovic/sokrates-skills">sokrates-skills</a>, with one file for each tool. They are
 * read for every question, so a new analysis is used at once.
 */
final class FindingAnswers {

    static final List<String> SEVERITIES = List.of("critical", "high", "medium", "low", "info");

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int MAX_EVIDENCE = 3;

    /** The findings of one tool. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    record Report(String scanner, String analyzed_at, String summary, List<Finding> findings) {}

    /** One finding, with the places in the code that show it. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    record Finding(
        String id, String group, String title, String description, String severity, String confidence,
        String recommendation, List<Evidence> evidence
    ) {}

    /** A place in the code. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    record Evidence(String file, int start_line) {}

    private final Path directory;

    /**
     * Creates the answers.
     *
     * @param directory directory with one JSON file for each tool
     */
    FindingAnswers(Path directory) {
        this.directory = directory;
    }

    /** Returns what each tool looked at and how many findings it has. */
    String overview() throws IOException {
        StringBuilder sb = new StringBuilder("# Findings of all tools\n");
        for (Report report : reports()) {
            sb.append("\n## ").append(report.scanner()).append("\n\n").append(report.summary())
                .append(" Analysed ").append(report.analyzed_at()).append(".\n");
            Map<String, Map<String, Long>> groups = report.findings().stream().collect(Collectors.groupingBy(
                finding -> String.valueOf(finding.group()), TreeMap::new,
                Collectors.groupingBy(FindingAnswers::severity, Collectors.counting())));
            groups.forEach((group, counts) -> sb.append("- ").append(group).append(": ").append(SEVERITIES.stream()
                .filter(counts::containsKey).map(severity -> counts.get(severity) + " " + severity)
                .collect(Collectors.joining(", "))).append('\n'));
        }
        return sb.toString();
    }

    /**
     * Lists findings, the most severe first.
     *
     * @param filter text that the finding must contain, or null
     * @param tool name of a tool, or null for all
     * @param leastSevere least severe level to show, or null for all
     * @param limit most findings to show
     * @return Markdown list
     */
    String search(String filter, String tool, String leastSevere, int limit) throws IOException {
        int lowest = leastSevere == null ? SEVERITIES.size() : SEVERITIES.indexOf(leastSevere.toLowerCase(Locale.ROOT));
        if (lowest < 0) {
            throw new IllegalArgumentException("Unknown severity: " + leastSevere + ". Use one of " + SEVERITIES);
        }
        String text = filter == null ? "" : filter.toLowerCase(Locale.ROOT);
        List<Finding> matches = reports().stream()
            .filter(report -> tool == null || tool.equalsIgnoreCase(report.scanner()))
            .flatMap(report -> report.findings().stream())
            .filter(finding -> SEVERITIES.indexOf(severity(finding)) <= lowest)
            .filter(finding -> describe(finding).toLowerCase(Locale.ROOT).contains(text))
            .sorted(Comparator.comparingInt(finding -> SEVERITIES.indexOf(severity(finding)))).toList();
        if (matches.isEmpty()) {
            return "No findings match. Use findings_overview to see which tools and groups there are.\n";
        }
        return "# Findings\n\nShowing " + Math.min(limit, matches.size()) + " of " + matches.size() + ".\n\n"
            + matches.stream().limit(limit).map(FindingAnswers::describe).collect(Collectors.joining());
    }

    private static String describe(Finding finding) {
        StringBuilder sb = new StringBuilder("- **").append(finding.title()).append("** (").append(severity(finding));
        if (!"certain".equals(finding.confidence())) {
            sb.append(", ").append(finding.confidence());
        }
        sb.append(") `").append(finding.id()).append("`: ").append(finding.description());
        if (finding.recommendation() != null) {
            sb.append(" Suggestion: ").append(finding.recommendation());
        }
        if (finding.evidence() != null && !finding.evidence().isEmpty()) {
            sb.append(" See ").append(finding.evidence().stream().limit(MAX_EVIDENCE)
                .map(place -> "`" + place.file() + ":" + place.start_line() + "`").collect(Collectors.joining(", "))).append('.');
        }
        return sb.append('\n').toString();
    }

    private static String severity(Finding finding) {
        return SEVERITIES.contains(finding.severity()) ? finding.severity() : "info";
    }

    private List<Report> reports() throws IOException {
        if (!Files.isDirectory(directory)) {
            throw new IOException("There are no findings in " + directory + " yet. Run the analysis first.");
        }
        List<Path> files;
        try (Stream<Path> entries = Files.list(directory)) {
            files = entries.filter(file -> file.toString().endsWith(".json")).sorted().toList();
        }
        List<Report> reports = new ArrayList<>();
        for (Path file : files) {
            Report report = JSON.readValue(file.toFile(), Report.class);
            if (report.scanner() != null && report.findings() != null) {
                reports.add(report);
            }
        }
        return reports;
    }
}
