package com.docarchitect.core.scanner.deployment;

import com.docarchitect.core.scanner.DeploymentFacts.Evidence;
import com.docarchitect.core.scanner.DeploymentFacts.Kind;
import com.docarchitect.core.scanner.ServiceDirectories;

import java.nio.file.Path;
import java.util.Collection;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * A directory with a build file, and what the scanners of all technologies found out about the code in it.
 */
final class RunnableCode {

    final Path directory;
    final String name;
    private final Set<Kind> kinds = EnumSet.noneOf(Kind.class);
    private final Map<Kind, Set<String>> technologies = new EnumMap<>(Kind.class);

    private RunnableCode(Path directory, String name) {
        this.directory = directory;
        this.name = name;
    }

    /**
     * Groups the evidence by service.
     *
     * @param evidence what the files of the project show
     * @param directories tells which files belong together
     * @return one entry for each directory with evidence, also if it is only a library
     */
    static Collection<RunnableCode> group(List<Evidence> evidence, ServiceDirectories directories) {
        Map<Path, RunnableCode> code = new TreeMap<>();
        evidence.forEach(item -> {
            RunnableCode unit = code.computeIfAbsent(directories.directoryOf(Path.of(item.file())),
                directory -> new RunnableCode(directory, directories.nameOf(directory)));
            unit.kinds.add(item.kind());
            if (item.technology() != null) {
                unit.technologies.computeIfAbsent(item.kind(), key -> new TreeSet<>()).add(item.technology());
            }
        });
        return code.values();
    }

    /** Whether this is a service or an app. */
    boolean isService() {
        return !kinds.contains(Kind.ORCHESTRATOR) && (kinds.contains(Kind.SERVICE)
            || kinds.contains(Kind.PROGRAM) && (kinds.contains(Kind.SERVER) || kinds.contains(Kind.DOCKERFILE)));
    }

    /** Whether the code can be started, but may only be a tool. */
    boolean canRun() {
        return !kinds.contains(Kind.ORCHESTRATOR) && (kinds.contains(Kind.SERVICE) || kinds.contains(Kind.PROGRAM));
    }

    boolean hasUserInterface() {
        return kinds.contains(Kind.USER_INTERFACE);
    }

    /** Returns the framework, or else the language. Task queues often come with a web framework, which says more. */
    String technology() {
        Set<String> names = technologies.getOrDefault(Kind.SERVICE, technologies.getOrDefault(Kind.PROGRAM, Set.of()));
        return names.stream().filter(name -> !name.equals("Celery")).findFirst().orElse(names.isEmpty() ? null : "Celery");
    }
}
