package com.docarchitect.core.util;

import com.docarchitect.core.model.Component;
import com.docarchitect.core.model.Dependency;
import com.docarchitect.core.model.LibraryUse;
import com.docarchitect.core.scanner.ScanContext;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Finds where libraries are declared, and which files import them.
 *
 * <p>The names in imports come from the conventions of each language. A library without files can still be in use, for
 * example as a plugin or through another name, so 0 files means "no import found" and not "unused".</p>
 */
public final class LibraryUses {

    private static final int MAX_EXAMPLES = 8;
    private static final int MAX_FILE_SIZE = 1_000_000;

    /** A language with its own build files and way to import libraries. */
    private enum Language {
        JAVASCRIPT("js,jsx,mjs,cjs,ts,tsx,mts,vue,svelte", "package\\.json",
            "(?:\\bfrom|\\brequire\\(|\\bimport\\(|^\\s*import)\\s*[\"']([^\"'./][^\"']*)[\"']"),
        PYTHON("py", "pyproject\\.toml|[\\w.-]*requirements[\\w.-]*\\.(?:txt|in)|setup\\.(?:py|cfg)|Pipfile",
            "^\\s*(?:from\\s+([a-zA-Z_][\\w.]*)\\s+import|import\\s+([a-zA-Z_][\\w.]*))"),
        JVM("java,kt,kts,groovy,scala", "pom\\.xml|build\\.gradle(?:\\.kts)?|[\\w.-]+\\.versions\\.toml",
            "^\\s*import\\s+(?:static\\s+)?([a-zA-Z_][\\w.]*)"),
        DOTNET("cs,razor,cshtml,fs", ".+\\.(?:cs|fs|vb)proj|packages\\.config|Directory\\.(?:Packages|Build)\\.props",
            "^\\s*(?:global\\s+)?@?using\\s+(?:static\\s+)?(?:\\w+\\s*=\\s*)?([A-Z][\\w.]*)\\s*;?\\s*$"),
        GO("go", "go\\.mod", "^\\s*(?:import\\s+)?(?:[\\w.]+\\s+)?\"([a-z][\\w-]*\\.[^\"\\s]+)\"\\s*$"),
        RUBY("rb,rake,ru", "Gemfile|.+\\.gemspec", "^\\s*require\\s*\\(?[\"']([^\"']+)|(?<![\\w:.'\"])([A-Z]\\w*(?:::[A-Z]\\w*)*)"),
        PHP("php", "composer\\.json", "^\\s*use\\s+(?:function\\s+|const\\s+)?\\\\?([A-Z]\\w*(?:\\\\\\w+)+)"),
        RUST("rs", "Cargo\\.toml", "\\b([a-z][a-z0-9_]*)::"),
        ELIXIR("ex,exs,heex", "mix\\.exs", "(?<![\\w.\"])([A-Z]\\w*)(?=[.,\\s]|$)");

        private final Set<String> extensions;
        private final Pattern buildFile;
        private final Pattern reference;

        Language(String extensions, String buildFile, String reference) {
            this.extensions = Set.of(extensions.split(","));
            this.buildFile = Pattern.compile(buildFile);
            this.reference = Pattern.compile(reference);
        }

        private static Optional<Language> ofFile(String name) {
            String extension = name.substring(name.lastIndexOf('.') + 1);
            return Stream.of(values()).filter(language -> language.extensions.contains(extension)).findFirst();
        }

        private static Language of(Dependency dependency, String technology) {
            return switch (dependency.groupId()) {
                case "npm" -> JAVASCRIPT;
                case "pypi" -> PYTHON;
                case "nuget" -> DOTNET;
                case "rubygems" -> RUBY;
                case "crates.io" -> RUST;
                case "hex.pm" -> ELIXIR;
                default -> dependency.groupId().startsWith("@") ? JAVASCRIPT
                    : "go".equals(technology) ? GO : "composer".equals(technology) ? PHP
                    : "maven".equals(technology) || "gradle".equals(technology) || dependency.groupId().contains(".") ? JVM : PHP;
            };
        }
    }

    /** Modules with another name than their package. */
    private static final Map<String, String> PYTHON_MODULES = Map.ofEntries(
        Map.entry("pyyaml", "yaml"), Map.entry("pillow", "pil"), Map.entry("beautifulsoup4", "bs4"), Map.entry("opencv_python", "cv2"),
        Map.entry("scikit_learn", "sklearn"), Map.entry("pyjwt", "jwt"), Map.entry("python_dotenv", "dotenv"), Map.entry("psycopg2_binary", "psycopg2"),
        Map.entry("python_dateutil", "dateutil"), Map.entry("djangorestframework", "rest_framework"), Map.entry("python_jose", "jose"),
        Map.entry("python_multipart", "multipart"), Map.entry("protobuf", "google.protobuf"), Map.entry("attrs", "attr"), Map.entry("grpcio", "grpc"),
        Map.entry("mysqlclient", "mysqldb"), Map.entry("python_slugify", "slugify"), Map.entry("pymysql", "pymysql"), Map.entry("sentry_sdk", "sentry_sdk"));
    /** Packages of starters, whose names say what they add and not what code imports. */
    private static final Map<String, List<String>> JVM_PACKAGES = Map.ofEntries(
        Map.entry("spring-boot-starter-web", List.of("org.springframework.web", "org.springframework.http")),
        Map.entry("spring-boot-starter-webflux", List.of("org.springframework.web.reactive", "reactor.core")),
        Map.entry("spring-boot-starter-data-jpa", List.of("org.springframework.data.jpa", "jakarta.persistence", "javax.persistence")),
        Map.entry("spring-boot-starter-data-mongodb", List.of("org.springframework.data.mongodb")),
        Map.entry("spring-boot-starter-data-redis", List.of("org.springframework.data.redis")),
        Map.entry("spring-boot-starter-jdbc", List.of("org.springframework.jdbc")),
        Map.entry("spring-boot-starter-amqp", List.of("org.springframework.amqp")),
        Map.entry("spring-boot-starter-mail", List.of("org.springframework.mail")),
        Map.entry("spring-boot-starter-security", List.of("org.springframework.security")),
        Map.entry("spring-boot-starter-validation", List.of("jakarta.validation", "javax.validation")),
        Map.entry("spring-boot-starter-actuator", List.of("org.springframework.boot.actuate")),
        Map.entry("spring-kafka", List.of("org.springframework.kafka")),
        Map.entry("lombok", List.of("lombok")));
    private static final Set<String> GENERAL_WORDS = Set.of("java", "jvm", "core", "api", "sdk", "client", "spring", "boot", "starter", "parent", "bom",
        "dependencies", "common", "cloud", "jdk8", "php", "lib", "the");

    /** A declared library and the files that import it. */
    private static final class Declared {
        private final Dependency dependency;
        private final Language language;
        private final Path directory;
        private final String name;
        private String declaredIn;
        private int line;
        private int files;
        private final List<String> examples = new ArrayList<>();

        private Declared(Dependency dependency, Language language, Path directory) {
            this.dependency = dependency;
            this.language = language;
            this.directory = directory;
            this.name = switch (language) {
                case JAVASCRIPT -> dependency.groupId().startsWith("@") ? dependency.groupId() + "/" + dependency.artifactId() : dependency.artifactId();
                case GO, PHP -> dependency.groupId().isEmpty() || dependency.groupId().equals("go") || dependency.groupId().equals("composer")
                    ? dependency.artifactId() : dependency.groupId() + "/" + dependency.artifactId();
                case JVM -> dependency.groupId() + ":" + dependency.artifactId();
                default -> dependency.artifactId();
            };
        }
    }

    private final Path root;
    private final Map<Path, List<Declared>> byDirectory = new HashMap<>();

    private LibraryUses(Path root) {
        this.root = root;
    }

    /**
     * Finds the uses of all direct dependencies.
     *
     * @param context gives the files of the project
     * @param components components with directories relative to the project
     * @param dependencies external dependencies of the components
     * @return one item for each component and library
     */
    public static List<LibraryUse> find(ScanContext context, List<Component> components, List<Dependency> dependencies) {
        return new LibraryUses(context.rootPath().toAbsolutePath().normalize()).search(context, components, dependencies);
    }

    private List<LibraryUse> search(ScanContext context, List<Component> components, List<Dependency> dependencies) {
        List<Path> files = context.findFiles("**/*").toList();
        Map<String, Component> byId = components.stream().collect(Collectors.toMap(Component::id, c -> c, (first, second) -> first));
        Map<String, Path> packages = packageDirectories(files);
        Map<String, Declared> all = new LinkedHashMap<>();
        for (Dependency dependency : dependencies) {
            Component component = byId.get(dependency.sourceComponentId());
            Path directory = component != null && component.repository() != null
                ? root.resolve(component.repository()).normalize() : packages.get(dependency.sourceComponentId());
            if (dependency.direct() && directory != null) {
                Declared declared = new Declared(dependency,
                    Language.of(dependency, component == null ? null : component.technology()), directory);
                all.putIfAbsent(dependency.sourceComponentId() + " " + declared.name.toLowerCase(Locale.ROOT), declared);
            }
        }
        all.values().forEach(declared -> byDirectory.computeIfAbsent(declared.directory, key -> new ArrayList<>()).add(declared));
        for (Path file : files) {
            String name = file.getFileName().toString();
            for (Language language : Language.values()) {
                if (language.buildFile.matcher(name).matches()) {
                    readBuildFile(file, language);
                }
            }
            Language.ofFile(name).filter(language -> !language.buildFile.matcher(name).matches())
                .ifPresent(language -> readSource(file, language));
        }
        return all.values().stream().map(declared -> new LibraryUse(declared.name, declared.dependency.version(),
            declared.dependency.sourceComponentId(), declared.declaredIn, declared.line, declared.files, declared.examples)).toList();
    }

    /** Some dependencies only have the name of their package, which is in its build file. */
    private static Map<String, Path> packageDirectories(List<Path> files) {
        Pattern packageName = Pattern.compile("(?:^|[{,])\\s*\"name\"\\s*:\\s*\"([^\"]+)\"", Pattern.MULTILINE);
        Map<String, Path> directories = new HashMap<>();
        files.stream().filter(file -> file.endsWith("package.json") || file.endsWith("composer.json")).forEach(file -> {
            Matcher name = packageName.matcher(read(file));
            if (name.find()) {
                directories.putIfAbsent(name.group(1), file.toAbsolutePath().normalize().getParent());
            }
        });
        return directories;
    }

    /** Returns the libraries that a file can use: those of its own directory first, and then those above. */
    private List<List<Declared>> around(Path file, Language language) {
        List<List<Declared>> levels = new ArrayList<>();
        for (Path path = file.toAbsolutePath().normalize().getParent(); path != null && path.startsWith(root); path = path.getParent()) {
            List<Declared> own = byDirectory.getOrDefault(path, List.of()).stream().filter(item -> item.language == language).toList();
            if (!own.isEmpty()) {
                levels.add(own);
            }
        }
        return levels;
    }

    private void readBuildFile(Path file, Language language) {
        List<List<Declared>> levels = around(file, language);
        if (levels.isEmpty()) {
            return;
        }
        List<String> lines = read(file).lines().toList();
        for (Declared declared : levels.getFirst()) {
            if (declared.declaredIn != null) {
                continue;
            }
            String text = language == Language.JVM ? declared.dependency.artifactId() : declared.name;
            Pattern whole = Pattern.compile("(?<![\\w@/.-])" + Pattern.quote(text) + "(?![\\w/-]|\\.\\w)", Pattern.CASE_INSENSITIVE);
            for (int i = 0; i < lines.size(); i++) {
                String line = lines.get(i);
                if (line.contains(text.substring(0, 1)) && whole.matcher(line).find() && !line.strip().startsWith("#") && !line.contains("\"name\"")) {
                    declared.declaredIn = relative(file);
                    declared.line = i + 1;
                    break;
                }
            }
        }
    }

    private void readSource(Path file, Language language) {
        List<List<Declared>> levels = around(file, language);
        if (levels.isEmpty()) {
            return;
        }
        Map<String, Integer> references = new LinkedHashMap<>();
        List<String> lines = read(file).lines().toList();
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.length() > 2_000 || line.stripLeading().startsWith("//") || line.stripLeading().startsWith("# ")) {
                continue;
            }
            Matcher matcher = language.reference.matcher(line);
            while (matcher.find()) {
                String reference = matcher.group(1) != null ? matcher.group(1) : matcher.group(2);
                references.putIfAbsent(reference, i + 1);
            }
        }
        Map<Declared, Integer> used = new LinkedHashMap<>();
        references.forEach((reference, line) -> levels.stream()
            .map(level -> level.stream().filter(item -> score(item, reference) > 0)
                .max(Comparator.comparingInt((Declared item) -> score(item, reference)).thenComparing(item -> -item.name.length())))
            .flatMap(Optional::stream).findFirst().ifPresent(item -> used.merge(item, line, Math::min)));
        used.forEach((item, line) -> {
            item.files++;
            if (item.examples.size() < MAX_EXAMPLES) {
                item.examples.add(relative(file) + ":" + line);
            }
        });
    }

    /** Tells how well a name in code fits a library, or 0 if it is another one. */
    private static int score(Declared item, String reference) {
        String artifact = item.dependency.artifactId();
        return switch (item.language) {
            case JAVASCRIPT, GO -> startsWith(reference, item.name, "/");
            case DOTNET -> startsWith(reference, artifact, ".");
            case RUST -> reference.equals(artifact.replace('-', '_')) ? 1 : 0;
            case PYTHON -> {
                String name = artifact.toLowerCase(Locale.ROOT).replaceAll("\\[.*", "").replace('-', '_').replace('.', '_');
                String module = PYTHON_MODULES.getOrDefault(name, name);
                String code = reference.toLowerCase(Locale.ROOT);
                // "google.cloud.storage" is in "google-cloud-storage"
                yield module.contains(".") ? startsWith(code, module, ".") : startsWith(code.replace('.', '_') + "_", module + "_", "");
            }
            case RUBY -> {
                String name = plain(artifact);
                yield plain(reference).equals(name) || reference.contains("::") && plain(reference.substring(0, reference.indexOf("::"))).equals(name)
                    || artifact.contains("-") && plain(reference).startsWith(name) ? name.length() : 0;
            }
            case ELIXIR -> plain(reference).equals(plain(artifact)) ? 1 : 0;
            case PHP -> php(item, reference);
            case JVM -> jvm(item, reference);
        };
    }

    private static int php(Declared item, String reference) {
        String[] parts = reference.split("\\\\");
        if (item.name.equals("laravel/framework")) {
            return parts[0].equals("Illuminate") ? 1 : 0;
        }
        String vendor = plain(item.dependency.groupId());
        String artifact = plain(item.dependency.artifactId());
        String first = plain(parts[0]);
        String second = plain(parts[1]);
        if (first.equals(vendor)) {
            return artifact.equals(second) ? 100 : artifact.contains(second) || second.contains(artifact) ? 50 : artifact.startsWith(vendor) || vendor.startsWith(artifact) ? 10 : 0;
        }
        return first.equals(artifact) ? 40 : 0;
    }

    private static int jvm(Declared item, String reference) {
        List<String> known = JVM_PACKAGES.get(item.dependency.artifactId());
        if (known != null) {
            return known.stream().mapToInt(name -> startsWith(reference, name, ".")).max().orElse(0);
        }
        int group = startsWith(reference, item.dependency.groupId(), ".");
        if (group == 0) {
            return 0;
        }
        String rest = reference.substring(item.dependency.groupId().length()).toLowerCase(Locale.ROOT);
        String lastOfGroup = item.dependency.groupId().substring(item.dependency.groupId().lastIndexOf('.') + 1);
        List<String> words = Stream.of(item.dependency.artifactId().toLowerCase(Locale.ROOT).split("[-_.]"))
            .filter(word -> !GENERAL_WORDS.contains(word) && !word.equals(lastOfGroup)).toList();
        long matches = words.stream().filter(rest::contains).count();
        // Libraries of the same group can only be told apart by the other words in their names
        return words.isEmpty() ? group : matches == 0 ? 0 : group + (int) matches * 10;
    }

    private static int startsWith(String reference, String name, String separator) {
        return !name.isEmpty() && (reference.equals(name) || reference.startsWith(name + separator)) ? name.length() : 0;
    }

    private static String plain(String name) {
        return name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }

    private String relative(Path file) {
        return root.relativize(file.toAbsolutePath().normalize()).toString().replace('\\', '/');
    }

    private static String read(Path file) {
        try {
            return Files.size(file) > MAX_FILE_SIZE ? "" : Objects.requireNonNullElse(Files.readString(file), "");
        } catch (IOException e) {
            return ""; // Not UTF-8, so it has no imports to read
        }
    }
}
