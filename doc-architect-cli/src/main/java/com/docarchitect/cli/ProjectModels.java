package com.docarchitect.cli;

import com.docarchitect.core.config.ProjectConfig;
import com.docarchitect.core.model.ArchitectureModel;
import com.docarchitect.core.util.FileUtils;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Models of one project for a long-running process. Scans again only when files have changed.
 */
final class ProjectModels {

    /**
     * Result of a scan.
     *
     * @param model the architecture model
     * @param failures scanners that failed, with their error messages
     */
    record Scan(ArchitectureModel model, List<String> failures) {
    }

    private final Path projectPath;
    private final PrintStream progress;
    private Scan current;
    private long currentFingerprint;
    private GitBase base;
    private ArchitectureModel baseModel;

    ProjectModels(Path projectPath, PrintStream progress) {
        this.projectPath = projectPath;
        this.progress = progress;
    }

    /**
     * Returns the model of the project as it is now.
     */
    synchronized Scan current() throws IOException {
        ProjectScanner scanner = new ProjectScanner(projectPath, progress);
        ProjectConfig config = scanner.loadConfig(null);
        long fingerprint = fingerprint(scanner.sourcePaths(config));
        if (current == null || fingerprint != currentFingerprint) {
            ArchitectureModel model = scanner.scan(config);
            current = new Scan(model, scanner.failures());
            currentFingerprint = fingerprint;
        }
        return current;
    }

    /**
     * Returns the model of a commit.
     */
    synchronized ArchitectureModel of(GitBase commit) throws IOException {
        if (base == null || !base.commit().equals(commit.commit())) {
            baseModel = commit.scan(progress);
            base = commit;
        }
        return baseModel;
    }

    private long fingerprint(List<Path> sourcePaths) throws IOException {
        Set<Path> roots = new LinkedHashSet<>(sourcePaths);
        roots.add(projectPath);
        long hash = 1;
        for (Path root : roots) {
            for (Path file : FileUtils.listSourceFiles(root)) {
                try {
                    BasicFileAttributes attributes = Files.readAttributes(file, BasicFileAttributes.class);
                    hash = 31 * hash + Objects.hash(file, attributes.size(), attributes.lastModifiedTime());
                } catch (NoSuchFileException e) {
                    hash = 31 * hash; // Deleted while listing
                }
            }
        }
        return hash;
    }
}
