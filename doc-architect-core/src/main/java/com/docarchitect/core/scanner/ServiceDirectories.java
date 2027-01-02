package com.docarchitect.core.scanner;

import com.docarchitect.core.model.Component;
import com.docarchitect.core.model.MessageFlow;
import com.docarchitect.core.model.MessageFlow.Origin;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;

/**
 * Finds the service that a source file belongs to.
 *
 * <p>A service is the closest directory above the file with a build file, or else the scanned repository. It is named
 * after its component, so that events use the same names as the rest of the documentation.</p>
 */
public final class ServiceDirectories {

    private static final Set<String> BUILD_FILES = Set.of("pom.xml", "build.gradle", "build.gradle.kts", "package.json",
        "pyproject.toml", "setup.py", "requirements.txt", "Pipfile", "go.mod", "Gemfile", "composer.json", "Cargo.toml", "mix.exs",
        "Dockerfile", ".git");
    private static final Set<String> PROJECT_FILES = Set.of(".csproj", ".fsproj", ".vbproj");

    private final Path projectPath;
    private final Map<Path, String> repositories;
    private final Map<Path, List<Component>> components = new HashMap<>();
    private final Map<Path, Path> directories = new HashMap<>();

    /**
     * Creates a lookup for a scanned project.
     *
     * @param projectPath project directory
     * @param repositories scanned directories with their names
     * @param components all components in the project
     */
    public ServiceDirectories(Path projectPath, Map<Path, String> repositories, List<Component> components) {
        this.projectPath = projectPath.toAbsolutePath().normalize();
        this.repositories = Map.copyOf(repositories);
        for (Component component : components) {
            // A component that stands for a single class has the directory of its file
            if (component.repository() != null && !component.metadata().containsKey("fullyQualifiedName")) {
                this.components.computeIfAbsent(this.projectPath.resolve(component.repository()).normalize(),
                    key -> new java.util.ArrayList<>()).add(component);
            }
        }
    }

    /**
     * Adds the services to the origins of message flows.
     *
     * @param flows flows with the files they were found in
     * @return the same flows with services
     */
    public List<MessageFlow> addServices(List<MessageFlow> flows) {
        Map<String, Set<Path>> directoriesByName = new TreeMap<>();
        flows.stream().flatMap(flow -> Stream.of(flow.publishedIn(), flow.subscribedIn()).filter(origin -> origin != null))
            .map(origin -> directory(origin.file())).distinct()
            .forEach(directory -> directoriesByName.computeIfAbsent(name(directory), key -> new TreeSet<>()).add(directory));
        return flows.stream()
            .map(flow -> flow.withOrigins(locate(flow.publishedIn(), directoriesByName), locate(flow.subscribedIn(), directoriesByName)))
            .toList();
    }

    /**
     * Returns the directory of the service that a file belongs to.
     *
     * @param file source file, absolute or relative to the project
     * @return absolute directory
     */
    public Path directoryOf(Path file) {
        return directory(file.toString());
    }

    /**
     * Returns the name of the service in a directory.
     *
     * @param directory a directory from {@link #directoryOf(Path)}
     * @return name of its component, or else of the directory
     */
    public String nameOf(Path directory) {
        return name(directory);
    }

    /**
     * Returns the repository that a path is in, if the project has several.
     *
     * @param path file or directory, absolute or relative to the project
     * @return name of the repository; empty for a project with one repository, and for files outside of them
     */
    public Optional<String> repositoryOf(Path path) {
        Path absolute = projectPath.resolve(path).normalize();
        return repositories.size() < 2 ? Optional.empty() : repositories.keySet().stream()
            .filter(repository -> !repository.equals(projectPath) && absolute.startsWith(repository))
            .max(Comparator.comparingInt(Path::getNameCount)).map(repositories::get);
    }

    private Origin locate(Origin origin, Map<String, Set<Path>> directoriesByName) {
        if (origin == null) {
            return null;
        }
        Path directory = directory(origin.file());
        String name = name(directory);
        boolean isUnique = directoriesByName.get(name).size() == 1;
        return new Origin(isUnique ? name
            : name + " (" + projectPath.relativize(directory).toString().replace('\\', '/') + ")", origin.file());
    }

    private Path directory(String file) {
        Path parent = projectPath.resolve(file).normalize().getParent();
        return directories.computeIfAbsent(parent, this::findDirectory);
    }

    private Path findDirectory(Path start) {
        for (Path directory = start; directory != null; directory = directory.getParent()) {
            if (repositories.containsKey(directory) || hasBuildFile(directory)) {
                return directory;
            }
        }
        return projectPath;
    }

    private static boolean hasBuildFile(Path directory) {
        try (Stream<Path> files = Files.list(directory)) {
            return files.map(file -> file.getFileName().toString())
                .anyMatch(name -> BUILD_FILES.contains(name) || PROJECT_FILES.stream().anyMatch(name::endsWith));
        } catch (IOException e) {
            return false;
        }
    }

    private String name(Path directory) {
        String directoryName = directory.getFileName() == null ? "project" : directory.getFileName().toString();
        String fallback = repositories.getOrDefault(directory, directoryName);
        return components.getOrDefault(directory, List.of()).stream().map(Component::name)
            .min(Comparator.comparing((String name) -> !name.equalsIgnoreCase(directoryName))
                .thenComparing(name -> !name.equals(fallback)).thenComparing(Comparator.naturalOrder()))
            .orElse(fallback);
    }
}
