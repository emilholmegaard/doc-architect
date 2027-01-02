package com.docarchitect.core.scanner.impl.php;

import com.docarchitect.core.model.ComponentType;
import com.docarchitect.core.scanner.DeploymentFacts;
import com.docarchitect.core.scanner.DeploymentFacts.Process;
import com.docarchitect.core.scanner.DeploymentFacts.Resource;
import com.docarchitect.core.scanner.ScanContext;
import com.docarchitect.core.scanner.ScanResult;
import com.docarchitect.core.scanner.base.AbstractPackageDependencyScanner;
import com.docarchitect.core.scanner.base.AbstractRegexScanner;
import com.docarchitect.core.util.ExternalSystems;
import com.docarchitect.core.util.Technologies;
import com.docarchitect.core.util.Technology;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Reads what Laravel applications connect to, and which processes they run next to the web application.
 *
 * <p>Laravel has its connections in {@code config/*.php}. Values that come from the environment are taken from the
 * default in the code or from an example such as {@code .env.example}. The file {@code .env} itself isn't read, because
 * it has secrets and differs between computers.</p>
 */
public class LaravelDeploymentScanner extends AbstractRegexScanner {

    private static final Pattern IGNORED =
        Pattern.compile("(^|.*/)(vendor|node_modules|tests?|stubs|storage|database|docs)/.*");
    private static final Pattern VARIABLE = Pattern.compile("^([A-Z]\\w*)[ \\t]*=[ \\t]*[\"']?([^\"'\\r\\n#]*)", Pattern.MULTILINE);
    private static final Pattern EXAMPLE = Pattern.compile("\\.env[._-](example|dist|sample|template)");

    /** Connections in Laravel's own configuration, which are there even if nobody uses them. */
    private static final Set<String> STOCK_CONNECTIONS = Set.of("sqlite", "mysql", "mariadb", "pgsql", "sqlsrv");
    private static final Pattern USED_NAME =
        Pattern.compile("(?:connection|disk)\\(\\s*['\"]([\\w-]+)['\"]|\\$connection\\s*=\\s*['\"]([\\w-]+)['\"]");
    private static final Pattern TEST_NAME = Pattern.compile("(^|[_-])test(ing|s)?($|[_-])");

    private static final Pattern HTTP_CLIENT =
        Pattern.compile("\\bHttp::|Guzzle|\\bnew \\\\?Client\\(|\\bcurl_|SoapClient|WsdlClass|HttpClient|PendingRequest|Saloon");
    /** Addresses that code can call, and not links or pictures on a page. */
    private static final Pattern URL_TEXT = Pattern.compile(
        "(?<!(?:href|src)=\\\\?)['\"](?:https?|wss?)://([\\w.-]+)(?![^'\"\\s]*\\.(?:png|jpe?g|gif|svg|css|js|ico)\\b)");
    private static final Pattern URL = Pattern.compile("^(?:\\w+://)?([\\w-]+(?:\\.[\\w-]+)+)(?=[:/?]|$).*");
    private static final Pattern ADDRESS_KEY = Pattern.compile("(^|.*_)(url|uri|endpoint|wsdl|host|base)(_\\d+)?");
    /** Addresses of the application itself, which others call. */
    private static final Pattern OWN_ADDRESS = Pattern.compile("redirect|callback|notification|return|success|cancel");
    /**
     * Pages that other systems send users back to, as an argument or array entry such as {@code failUrl: "https://..."}. They
     * belong to the application.
     */
    private static final Pattern RETURN_PAGE = Pattern.compile(
        "\\b\\w*(?:success|fail|failure|error|cancel|return|callback|redirect)_?ur[li]['\"]?\\s*(?:=>|:(?!:))\\s*['\"]https?://([\\w.-]+)",
        Pattern.CASE_INSENSITIVE);
    /** Files for Laravel's own parts and for packages without external systems. */
    private static final Set<String> FRAMEWORK_FILES = Set.of("app", "auth", "broadcasting", "cache", "cors", "database",
        "filesystems", "horizon", "logging", "mail", "octane", "passport", "pulse", "queue", "reverb", "sanctum", "sentry",
        "session", "telescope", "trustedproxy", "view", "websockets");
    private static final Pattern SCHEDULE = Pattern.compile("\\bSchedule::\\w+\\(|\\$schedule\\s*->");

    /** A Laravel application with the files that are read. */
    private static final class Application {
        private final String directory;
        private final Map<String, PhpArray> configuration = new TreeMap<>();
        private final Map<String, String> example = new HashMap<>();
        private final Set<String> usedNames = new HashSet<>();
        private final Set<String> hosts = new LinkedHashSet<>();
        /** Hosts of the application itself. */
        private final Set<String> ownHosts = new LinkedHashSet<>();
        private boolean hasJobs;
        private boolean hasSchedule;

        private Application(String directory) {
            this.directory = directory;
        }

        /** Returns the value from the example, or else the default in the configuration. */
        private String setting(String variable, PhpArray file, String key) {
            String value = example.getOrDefault(variable, "");
            return value.isBlank() ? PhpArray.value(file.expression(key)).orElse("") : value;
        }

        private PhpArray file(String name) {
            return configuration.getOrDefault(name, PhpArray.parse(""));
        }

        private Resource resource(String name, Technology technology) {
            return new Resource(directory, name, technology.type(), technology.name());
        }
    }

    @Override
    public String getId() {
        return "laravel-deployment";
    }

    @Override
    public String getDisplayName() {
        return "Laravel Deployment Scanner";
    }

    @Override
    public Set<String> getSupportedLanguages() {
        return Set.of(Technologies.PHP);
    }

    @Override
    public Set<String> getSupportedFilePatterns() {
        return Set.of("**/artisan");
    }

    @Override
    public int getPriority() {
        return 92;
    }

    @Override
    public boolean appliesTo(ScanContext context) {
        return hasAnyFiles(context, "**/artisan");
    }

    @Override
    public ScanResult scan(ScanContext context) {
        List<Resource> resources = new ArrayList<>();
        List<Process> processes = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        List<Path> roots = context.findFiles("**/artisan").map(Path::getParent)
            .filter(root -> !isIgnored(context, root.resolve("artisan"))).sorted().toList();
        for (Path root : roots) {
            Application application = read(context, root, roots, warnings);
            resources.addAll(databases(application));
            resources.addAll(drivers(application));
            resources.addAll(disks(application));
            resources.addAll(externalSystems(application));
            processes.addAll(processes(application));
        }
        return ScanResult.of(getId(), new DeploymentFacts(null, null, null, resources.stream().distinct().toList(), processes), warnings);
    }

    private static boolean isIgnored(ScanContext context, Path file) {
        return IGNORED.matcher(AbstractPackageDependencyScanner.relativePath(context, file)).matches();
    }

    private Application read(ScanContext context, Path root, List<Path> roots, List<String> warnings) {
        String artisan = AbstractPackageDependencyScanner.relativePath(context, root.resolve("artisan"));
        Application application = new Application(artisan.contains("/") ? artisan.substring(0, artisan.lastIndexOf('/')) : ".");
        try (Stream<Path> files = Files.list(root)) {
            files.filter(file -> EXAMPLE.matcher(file.getFileName().toString()).matches()).sorted().forEach(file ->
                VARIABLE.matcher(text(file, warnings)).results()
                    .forEach(variable -> application.example.putIfAbsent(variable.group(1), variable.group(2).strip())));
        } catch (IOException e) {
            warnings.add("The environment of " + artisan + " can't be read");
        }
        context.findFiles("**/*.php").filter(file -> file.startsWith(root) && !isIgnored(context, file))
            .filter(file -> roots.stream().noneMatch(other -> !other.equals(root) && other.startsWith(root) && file.startsWith(other)))
            .sorted().forEach(file -> readCode(application, root.relativize(file).toString().replace('\\', '/'), text(file, warnings)));
        return application;
    }

    private String text(Path file, List<String> warnings) {
        try {
            return readFileContent(file);
        } catch (IOException e) {
            warnings.add(file.getFileName() + " can't be read");
            return "";
        }
    }

    private static void readCode(Application application, String path, String content) {
        if (RETURN_PAGE.matcher(content).find()) {
            RETURN_PAGE.matcher(PhpArray.withoutComments(content)).results().forEach(url -> application.ownHosts.add(url.group(1)));
        }
        if (path.matches("config/[^/]+\\.php")) {
            application.configuration.put(path.substring("config/".length(), path.length() - ".php".length()), PhpArray.parse(content));
            return;
        }
        boolean isSchedule = Set.of("routes/console.php", "app/Console/Kernel.php", "bootstrap/app.php").contains(path);
        boolean usesHttp = HTTP_CLIENT.matcher(content).find();
        if (isSchedule || usesHttp || USED_NAME.matcher(content).find()) {
            String code = PhpArray.withoutComments(content);
            USED_NAME.matcher(code).results()
                .forEach(name -> application.usedNames.add(name.group(1) != null ? name.group(1) : name.group(2)));
            application.hasSchedule |= isSchedule && SCHEDULE.matcher(code).find();
            if (usesHttp) {
                URL_TEXT.matcher(code).results().forEach(url -> application.hosts.add(url.group(1)));
            }
        }
        application.hasJobs |= content.contains("implements ShouldQueue");
    }

    // ==================== Databases and other servers ====================

    private static List<Resource> databases(Application application) {
        PhpArray connections = application.file("database").array("connections");
        String defaultName = application.setting("DB_CONNECTION", application.file("database"), "default");
        Map<String, Resource> servers = new LinkedHashMap<>();
        if (!defaultName.isEmpty()) {
            String driver = PhpArray.value(connections.array(defaultName).expression("driver")).orElse(defaultName);
            database(driver).ifPresent(technology ->
                servers.put(server(driver, connections.array(defaultName)), application.resource(null, technology)));
        }
        for (String name : connections.keys()) {
            boolean isUsed = !STOCK_CONNECTIONS.contains(name) || application.usedNames.contains(name);
            String driver = PhpArray.value(connections.array(name).expression("driver")).orElse("");
            if (isUsed && !TEST_NAME.matcher(name).find()) {
                // Several connections can be for the same server
                database(driver).ifPresent(technology -> servers.putIfAbsent(server(driver, connections.array(name)),
                    application.resource(name, technology)));
            }
        }
        return List.copyOf(servers.values());
    }

    private static String server(String driver, PhpArray connection) {
        return driver + " " + Stream.of("host", "dsn", "url").map(connection::expression).filter(text -> !text.isEmpty())
            .findFirst().orElse("");
    }

    private static Optional<Technology> database(String driver) {
        return switch (driver) {
            case "pgsql" -> Technology.ofImage("postgres");
            case "sqlsrv" -> Technology.ofImage("mssql");
            case "sqlite" -> Optional.of(new Technology("SQLite", ComponentType.DATABASE));
            default -> Technology.ofImage(driver).filter(technology -> technology.type() == ComponentType.DATABASE);
        };
    }

    /** Finds the servers for the cache, sessions, queues and broadcasts. */
    private static List<Resource> drivers(Application application) {
        Set<String> drivers = new LinkedHashSet<>(List.of(
            application.setting("CACHE_STORE", application.file("cache"), "default"),
            application.setting("CACHE_DRIVER", application.file("cache"), "default"),
            application.setting("SESSION_DRIVER", application.file("session"), "driver"),
            queue(application),
            application.setting("BROADCAST_CONNECTION", application.file("broadcasting"), "default"),
            application.setting("BROADCAST_DRIVER", application.file("broadcasting"), "default"),
            application.setting("MAIL_MAILER", application.file("mail"), "default")));
        if (application.configuration.containsKey("horizon")) {
            drivers.add("redis");
        }
        List<Resource> resources = new ArrayList<>();
        drivers.stream().map(LaravelDeploymentScanner::driver).flatMap(Optional::stream)
            .forEach(technology -> resources.add(technology.type() == ComponentType.EXTERNAL
                ? new Resource(application.directory, technology.name(), technology.type(), null) : application.resource(null, technology)));
        return resources;
    }

    private static String queue(Application application) {
        return application.setting("QUEUE_CONNECTION", application.file("queue"), "default");
    }

    private static Optional<Technology> driver(String name) {
        return switch (name) {
            case "redis", "memcached", "dynamodb", "rabbitmq", "kafka" -> Technology.ofImage(name);
            case "sqs" -> Optional.of(new Technology("Amazon SQS", ComponentType.MESSAGE_BROKER));
            case "beanstalkd" -> Optional.of(new Technology("Beanstalkd", ComponentType.MESSAGE_BROKER));
            case "pusher" -> Optional.of(new Technology("Pusher", ComponentType.EXTERNAL));
            case "ably" -> Optional.of(new Technology("Ably", ComponentType.EXTERNAL));
            case "ses" -> Optional.of(new Technology("Amazon SES", ComponentType.EXTERNAL));
            case "mailgun" -> Optional.of(new Technology("Mailgun", ComponentType.EXTERNAL));
            case "postmark" -> Optional.of(new Technology("Postmark", ComponentType.EXTERNAL));
            case "resend" -> Optional.of(new Technology("Resend", ComponentType.EXTERNAL));
            default -> Optional.empty();
        };
    }

    private static List<Resource> disks(Application application) {
        PhpArray disks = application.file("filesystems").array("disks");
        String defaultName = application.setting("FILESYSTEM_DISK", application.file("filesystems"), "default");
        Map<String, Resource> servers = new LinkedHashMap<>();
        for (String name : disks.keys()) {
            PhpArray disk = disks.array(name);
            String driver = PhpArray.value(disk.expression("driver")).orElse("");
            if (driver.equals("s3") && (!name.equals("s3") || name.equals(defaultName) || application.usedNames.contains(name))) {
                servers.putIfAbsent("s3", new Resource(application.directory, "Amazon S3", ComponentType.EXTERNAL, null));
            } else if (Set.of("sftp", "ftp").contains(driver)) {
                servers.putIfAbsent(server(driver, disk), new Resource(application.directory, name, ComponentType.EXTERNAL,
                    driver.toUpperCase(Locale.ROOT)));
            }
        }
        return List.copyOf(servers.values());
    }

    // ==================== External systems ====================

    private static List<Resource> externalSystems(Application application) {
        Map<String, String> names = new TreeMap<>();
        Set<String> withoutAddress = new LinkedHashSet<>();
        application.configuration.forEach((file, entries) -> {
            if (FRAMEWORK_FILES.contains(file)) {
                return;
            }
            if (!file.equals("services")) {
                addAddresses(entries, file, names, withoutAddress);
                return;
            }
            // This file has an entry for each system
            for (String name : entries.keys()) {
                if (entries.isArray(name)) {
                    addAddresses(entries.array(name), name, names, withoutAddress);
                }
            }
        });
        application.hosts.forEach(host -> addHost(host, names));
        ownDomains(application).forEach(domain -> names.values().removeIf(domain::equals));
        withoutAddress.forEach(name -> names.putIfAbsent(key(name), name));
        return names.values().stream().distinct()
            .map(name -> new Resource(application.directory, name, ComponentType.EXTERNAL, null)).toList();
    }

    /** Returns the domains of the application: its address, the address it sends mail from, and pages for returning users. */
    private static List<String> ownDomains(Application application) {
        String url = application.setting("APP_URL", application.file("app"), "url");
        String sender = application.setting("MAIL_FROM_ADDRESS", application.file("mail").array("from"), "address");
        return Stream.concat(application.ownHosts.stream(), Stream.of(url, sender.substring(sender.indexOf('@') + 1)))
            .map(LaravelDeploymentScanner::host).flatMap(Optional::stream).map(ExternalSystems::domain).toList();
    }

    /** Collects the addresses in a part of the configuration, or its name if the environment has the address. */
    private static void addAddresses(PhpArray entries, String name, Map<String, String> names, Set<String> withoutAddress) {
        List<Boolean> found = new ArrayList<>();
        List<Boolean> missing = new ArrayList<>();
        entries.forEachExpression((key, expression) -> {
            String entry = key.toLowerCase(Locale.ROOT).replace('-', '_');
            if (!ADDRESS_KEY.matcher(entry).matches() || OWN_ADDRESS.matcher(entry).find()) {
                return;
            }
            Optional<String> value = PhpArray.value(expression);
            if (value.flatMap(LaravelDeploymentScanner::host).filter(host -> addHost(host, names)).isPresent()) {
                found.add(true);
            } else if (PhpArray.variable(expression).filter(variable -> !variable.startsWith("APP_")).isPresent()) {
                missing.add(true);
            }
        });
        if (found.isEmpty() && !missing.isEmpty()) {
            withoutAddress.add(name);
        }
    }

    private static boolean addHost(String host, Map<String, String> names) {
        Optional<String> name = ExternalSystems.nameOf(host);
        name.ifPresent(known -> names.putIfAbsent(key(known), known));
        return name.isPresent();
    }

    private static Optional<String> host(String url) {
        Matcher matcher = URL.matcher(url);
        return matcher.matches() ? Optional.of(matcher.group(1)) : Optional.empty();
    }

    /** Compares "my_service" in the configuration with the address "my-service.com". */
    private static String key(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return (lower.contains(".") ? lower.substring(0, lower.indexOf('.')) : lower).replaceAll("[^a-z0-9]", "");
    }

    // ==================== Processes ====================

    private static List<Process> processes(Application application) {
        List<Process> processes = new ArrayList<>();
        boolean hasHorizon = application.configuration.containsKey("horizon");
        if (hasHorizon || application.hasJobs && !Set.of("", "sync", "null").contains(queue(application))) {
            processes.add(new Process(application.directory, "queue workers", hasHorizon ? "Laravel Horizon" : "Laravel", false));
        }
        if (application.hasSchedule) {
            processes.add(new Process(application.directory, "scheduler", "Laravel", false));
        }
        if (application.configuration.containsKey("reverb")) {
            processes.add(new Process(application.directory, "websocket server", "Laravel Reverb", true));
        }
        return processes;
    }
}
