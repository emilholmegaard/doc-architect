package com.docarchitect.cli;

import com.docarchitect.core.model.ArchitectureModel;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.FileMode;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.revwalk.filter.RevFilter;
import org.eclipse.jgit.storage.file.FileRepositoryBuilder;
import org.eclipse.jgit.treewalk.TreeWalk;
import org.eclipse.jgit.treewalk.filter.PathFilter;

import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * The commit where the current branch left another branch, as a baseline for comparisons.
 *
 * <p>Only reads the repository, so it can be mounted read-only. The files of the commit are written
 * to a temporary directory for the scan.
 *
 * @param project project directory, which can be a subdirectory of the repository
 * @param commit full hash of the commit
 * @param description the commit and the branch, for messages
 */
record GitBase(Path project, String commit, String description) {

    /** Compares with the main branch. */
    static final String AUTO = "auto";

    private static final List<String> MAIN_BRANCHES = List.of(
        "origin/HEAD", "origin/main", "origin/master", "main", "master");
    private static final int SHORT_HASH = 8;

    /**
     * Finds the commit to compare with.
     *
     * @param projectPath project directory
     * @param ref branch, tag or commit; {@value #AUTO} or null means the main branch
     * @return the commit
     * @throws IOException if the project isn't in a Git repository or the ref doesn't exist
     */
    static GitBase find(Path projectPath, String ref) throws IOException {
        Path project = projectPath.toRealPath();
        try (Repository repository = open(project); RevWalk walk = new RevWalk(repository)) {
            ObjectId head = repository.resolve(Constants.HEAD);
            if (head == null) {
                throw new IOException("The Git repository has no commits");
            }
            String name = ref;
            if (ref == null || ref.isBlank() || AUTO.equals(ref)) {
                name = Constants.HEAD;
                for (String branch : MAIN_BRANCHES) {
                    if (repository.resolve(branch) != null) {
                        name = branch;
                        break;
                    }
                }
            }
            ObjectId target = resolve(repository, name);
            RevCommit start = walk.parseCommit(target);
            walk.setRevFilter(RevFilter.MERGE_BASE);
            walk.markStart(start);
            walk.markStart(walk.parseCommit(head));
            RevCommit mergeBase = walk.next();
            String commit = (mergeBase != null ? mergeBase : start).getName();
            return new GitBase(project, commit, "commit " + commit.substring(0, SHORT_HASH) + " of " + name);
        }
    }

    private static ObjectId resolve(Repository repository, String name) throws IOException {
        try {
            ObjectId id = repository.resolve(name + "^{commit}");
            if (id != null) {
                return id;
            }
        } catch (IllegalArgumentException e) {
            throw new IOException("Not a valid Git ref: " + name, e);
        }
        throw new IOException("Git ref not found: " + name);
    }

    private static Repository open(Path project) throws IOException {
        FileRepositoryBuilder builder = new FileRepositoryBuilder().findGitDir(project.toFile());
        if (builder.getGitDir() == null) {
            throw new IOException("Not in a Git repository: " + project);
        }
        if (!builder.getGitDir().isDirectory()) {
            throw new IOException("The Git directory isn't available: " + builder.getGitDir()
                + ". In a Git worktree, mount the main repository at the same path too.");
        }
        return builder.build();
    }

    /**
     * Scans the project as it was in the commit, with the configuration it had then.
     *
     * @param progress stream for progress messages
     * @return the complete architecture model
     * @throws IOException if the files can't be read or written
     */
    ArchitectureModel scan(PrintStream progress) throws IOException {
        Path temporary = Files.createTempDirectory("doc-architect");
        try {
            // Same directory name, because it is the project name if none is configured
            Path name = project.getFileName();
            Path target = Files.createDirectory(temporary.resolve(name != null ? name.toString() : "project"));
            export(target);
            ProjectScanner scanner = new ProjectScanner(target, progress);
            return scanner.scanCompletely(scanner.loadConfig(null));
        } finally {
            delete(temporary);
        }
    }

    private void export(Path target) throws IOException {
        try (Repository repository = open(project); RevWalk walk = new RevWalk(repository);
             TreeWalk files = new TreeWalk(repository)) {
            String prefix = repository.getWorkTree().toPath().toRealPath().relativize(project)
                .toString().replace('\\', '/');
            files.addTree(walk.parseCommit(ObjectId.fromString(commit)).getTree());
            files.setRecursive(true);
            if (!prefix.isEmpty()) {
                files.setFilter(PathFilter.create(prefix));
            }
            while (files.next()) {
                // Leaves out symbolic links and submodules, which could point outside the project
                if (!FileMode.REGULAR_FILE.equals(files.getRawMode(0))
                    && !FileMode.EXECUTABLE_FILE.equals(files.getRawMode(0))) {
                    continue;
                }
                String path = files.getPathString();
                Path file = target.resolve(prefix.isEmpty() ? path : path.substring(prefix.length() + 1)).normalize();
                if (!file.startsWith(target)) {
                    throw new IOException("Invalid path in the commit: " + path);
                }
                Files.createDirectories(file.getParent());
                try (OutputStream out = Files.newOutputStream(file)) {
                    repository.open(files.getObjectId(0)).copyTo(out);
                }
            }
        }
    }

    private static void delete(Path directory) throws IOException {
        try (Stream<Path> paths = Files.walk(directory)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.delete(path);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
        }
    }
}
