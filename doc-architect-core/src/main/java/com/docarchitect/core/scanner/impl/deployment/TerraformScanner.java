package com.docarchitect.core.scanner.impl.deployment;

import com.docarchitect.core.model.Component;
import com.docarchitect.core.model.ComponentType;
import com.docarchitect.core.model.Deployment;
import com.docarchitect.core.model.Relationship;
import com.docarchitect.core.model.RelationshipType;
import com.docarchitect.core.scanner.DeploymentFacts;
import com.docarchitect.core.scanner.ScanContext;
import com.docarchitect.core.scanner.ScanResult;
import com.docarchitect.core.scanner.base.AbstractPackageDependencyScanner;
import com.docarchitect.core.scanner.base.AbstractScanner;
import com.docarchitect.core.scanner.impl.deployment.HclFile.Expression;
import com.docarchitect.core.scanner.impl.deployment.TerraformProject.Resource;
import com.docarchitect.core.util.Technology;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Reads the databases, queues and services that Terraform or OpenTofu creates in AWS, Azure and Google Cloud, and how they use
 * each other.
 *
 * <p>A service uses a database if its settings have the address, also when it comes through a secret, a variable or the output
 * of another module. Access rights don't count, because they are often wider than what the code uses. Networks, roles and
 * clusters aren't part of the result.</p>
 *
 * <p>Nothing is run or calculated, and values that are only known in the cloud are left out.</p>
 */
public class TerraformScanner extends AbstractScanner {

    private static final Set<String> PATTERNS = Set.of("**/*.tf", "**/*.tofu");
    private static final Pattern IGNORED = Pattern.compile("(^|.*/)(\\.terraform|\\.github|examples?|e2e|tests?|testing|integration-?tests?)/.*");
    /** Attributes that say where something runs, and not what it uses. */
    private static final Set<String> SURROUNDINGS = Set.of("depends_on", "lifecycle", "provisioner", "connection", "tags", "labels", "providers",
        "cluster", "cluster_arn", "role", "iam_role_arn", "task_role_arn", "execution_role_arn", "policy", "kms_key_id", "load_balancer",
        "network_configuration", "vpc_config", "logging_config", "dead_letter_config");
    private static final List<String> NAMES = List.of("name", "function_name", "service_name", "domain_name", "identifier", "cluster_identifier",
        "broker_name", "replication_group_id", "cluster_id", "table_name", "queue_name", "bucket", "bucket_name", "dataset_id", "topic", "cluster_name");
    private static final List<String> IMAGES = List.of("image", "image_uri", "image_identifier", "container_image", "docker_image_name");
    private static final Pattern GENERIC = Pattern.compile("this|main|default|primary|db|database|instance|cluster|server|cache|redis|queue|topic|bucket|service|app");
    private static final Pattern ENVIRONMENT = Pattern.compile("(^|-)(production|prod|staging|stage|development|dev|test|qa|uat|sandbox)(?=-|$)");
    private static final Pattern STORE_NAME = Pattern.compile(
        "(^|-)(db|database|sql|redis|cache|queue|topic|events?|bus|broker|mq|stream|bucket|storage|table|search)s?(-|$)|postgres|mysql|mongo|kafka|rabbit|dynamo");
    /** Storage for building and running the system, and queues for messages that failed. */
    private static final Pattern HELPER = Pattern.compile("(^|-)(log|logs|logging|tfstate|state|artifacts?|builds?|deploy\\w*|release|canary|gcr|cloudbuild|ci|cd|tests?|testing|dlq|dead-letter|deadletter|lock|locks|pipeline)(-|$)");
    private static final Pattern GATE = Pattern.compile("aws_(lb|alb|elb)(_target_group|_listener)?|aws_apigatewayv2_\\w+|aws_api_gateway_\\w+|.*/(alb|elb|apigateway-v2)/aws");
    private static final Pattern PUBLIC_ACCESS = Pattern.compile("google_cloud_run(_v2)?_service_iam_(member|binding)|google_cloudfunctions2?_function_iam_(member|binding)"
        + "|aws_lambda_function_url|aws_apigatewayv2_integration|aws_api_gateway_integration");

    /** A store or service with its name. Several resources can have the same name, such as one for each environment. */
    private record Part(Resource resource, String name) {
    }

    @Override
    public String getId() {
        return "terraform";
    }

    @Override
    public String getDisplayName() {
        return "Terraform Scanner";
    }

    @Override
    public Set<String> getSupportedLanguages() {
        return Set.of();
    }

    @Override
    public Set<String> getSupportedFilePatterns() {
        return PATTERNS;
    }

    @Override
    public int getPriority() {
        return 92;
    }

    @Override
    public boolean appliesTo(ScanContext context) {
        return files(context).findAny().isPresent();
    }

    private static Stream<Path> files(ScanContext context) {
        return PATTERNS.stream().flatMap(context::findFiles).distinct().sorted()
            .filter(file -> !IGNORED.matcher(AbstractPackageDependencyScanner.relativePath(context, file)).matches());
    }

    @Override
    public ScanResult scan(ScanContext context) {
        List<String> warnings = new ArrayList<>();
        List<TerraformProject.Source> sources = new ArrayList<>();
        files(context).forEach(file -> {
            try {
                sources.add(new TerraformProject.Source(file.toAbsolutePath().normalize(), HclFile.parse(readFileContent(file))));
            } catch (IOException | IllegalArgumentException e) {
                String path = AbstractPackageDependencyScanner.relativePath(context, file);
                log.warn("Failed to read {}: {}", path, e.getMessage());
                warnings.add(path + " isn't a valid Terraform file");
            }
        });
        TerraformProject project = new TerraformProject(sources);

        Map<Resource, Part> parts = new LinkedHashMap<>();
        Map<String, Component> containers = new LinkedHashMap<>();
        for (Resource resource : project.resources()) {
            Optional<Technology> store = CloudResource.store(resource.kind(), name -> project.text(resource, resource.block().attributes().get(name)));
            Optional<String> platform = CloudResource.platform(resource.kind());
            if (store.isPresent()) {
                addStore(context, project, resource, store.get(), parts, containers);
            } else if (platform.isPresent()) {
                String name = name(project, resource, platform.get());
                parts.put(resource, new Part(resource, name));
                containers.merge(name, service(context, project, resource, name, platform.get()), TerraformScanner::merge);
            }
        }
        return ScanResult.of(getId(), new DeploymentFacts(List.copyOf(containers.values()), relationships(project, parts, containers), null), warnings);
    }

    private static void addStore(ScanContext context, TerraformProject project, Resource resource, Technology product, Map<Resource, Part> parts,
                                 Map<String, Component> containers) {
        // Terraform creates single documents too, but they are all in one database
        String own = product.name().equals("Firestore") ? product.name() : name(project, resource, product.name());
        if (HELPER.matcher(own).find()) {
            return;
        }
        // A server can have the databases of several services
        Expression databases = resource.block().attributes().get("additional_databases");
        List<String> names = databases == null ? List.of() : databases.items().stream().map(item -> project.text(resource, item.entries().get("name")))
            .filter(name -> !name.isEmpty()).toList();
        for (String name : names.isEmpty() ? List.of(own) : names) {
            String full = STORE_NAME.matcher(name).find() || name.equals(product.name()) ? name : name + " " + product.name();
            parts.putIfAbsent(resource, new Part(resource, full));
            containers.putIfAbsent(full, new Component(full, full, product.type(), null, product.name(), null, Map.of(Deployment.SOURCE, source(context, resource))));
        }
    }

    private static Component service(ScanContext context, TerraformProject project, Resource resource, String name, String platform) {
        String image = IMAGES.stream().map(key -> project.text(resource, resource.block().find(key))).filter(text -> !text.isBlank()).findFirst().orElse(null);
        Map<String, String> metadata = new TreeMap<>(Map.of(Deployment.SOURCE, source(context, resource), DeploymentFacts.PLATFORM, platform));
        if (isPublic(project, resource)) {
            metadata.put(Deployment.ENTRY_POINT, "true");
        }
        return new Component(name, name, ComponentType.UNKNOWN, null, image, code(context, project, resource), metadata);
    }

    private static Component merge(Component first, Component second) {
        Map<String, String> metadata = new TreeMap<>(second.metadata());
        metadata.putAll(first.metadata());
        return new Component(first.id(), first.name(), first.type(), null, first.technology() != null ? first.technology() : second.technology(),
            first.repository() != null ? first.repository() : second.repository(), metadata);
    }

    private static String source(ScanContext context, Resource resource) {
        return AbstractPackageDependencyScanner.relativePath(context, resource.file());
    }

    /** Returns the directory with the code of a function, relative to the project. */
    private static String code(ScanContext context, TerraformProject project, Resource resource) {
        Path root = context.rootPath().toAbsolutePath().normalize();
        return Stream.concat(Stream.of(resource), project.uses(resource, SURROUNDINGS, other -> other.kind().equals("data.archive_file")).stream()
                .filter(other -> other.kind().equals("data.archive_file")))
            .flatMap(from -> Stream.of("source_dir", "source_path", "source_file").map(from.block().attributes()::get).filter(value -> value != null)
                .map(value -> from.file().getParent().resolve(value.text().replaceAll("^\\$\\{path\\.\\w+}/", "")).normalize()))
            .filter(path -> path.startsWith(root) && Files.exists(path)).map(path -> Files.isDirectory(path) ? path : path.getParent())
            .findFirst().map(path -> root.relativize(path).toString().replace('\\', '/')).orElse(null);
    }

    private static String name(TerraformProject project, Resource resource, String fallback) {
        return Stream.concat(NAMES.stream().map(key -> project.text(resource, resource.block().attributes().get(key))),
                Stream.of(specific(resource.block().label(resource.block().type().equals("module") ? 0 : 1)), specific(project.moduleName(resource)), fallback))
            .map(TerraformScanner::clean).filter(name -> !name.isEmpty()).findFirst().orElse(fallback);
    }

    private static String specific(String label) {
        return GENERIC.matcher(label).matches() ? "" : label;
    }

    /** Takes out what differs between environments, and what is left of unknown values. */
    private static String clean(String name) {
        // "projects/x/topics/orders" and "orders.fifo" are both "orders"
        String last = name.substring(name.lastIndexOf('/') + 1).replaceAll("\\.fifo$", "").replace('_', '-');
        return last.equals(last.toLowerCase(Locale.ROOT)) ? ENVIRONMENT.matcher(last).replaceAll("").replaceAll("-{2,}", "-").replaceAll("^[-.]+|[-.]+$", "") : last;
    }

    private static List<Relationship> relationships(TerraformProject project, Map<Resource, Part> parts, Map<String, Component> containers) {
        Set<Relationship> relationships = new LinkedHashSet<>();
        for (Part source : parts.values()) {
            if (containers.get(source.name()).type() == ComponentType.UNKNOWN) {
                project.uses(source.resource(), SURROUNDINGS, resource -> !parts.containsKey(resource) && CloudResource.passesOn(resource.kind())).stream()
                    .map(parts::get).filter(target -> target != null && !target.name().equals(source.name()))
                    .forEach(target -> relationships.add(uses(source, target)));
            }
        }
        // A subscription has both the queue and the code
        project.resources().stream().filter(resource -> CloudResource.connects(resource.kind())).forEach(connection -> {
            List<Part> ends = project.uses(connection, SURROUNDINGS, resource -> !parts.containsKey(resource) && CloudResource.passesOn(resource.kind())).stream()
                .map(parts::get).filter(part -> part != null).toList();
            ends.stream().filter(end -> containers.get(end.name()).type() == ComponentType.UNKNOWN).forEach(code ->
                ends.stream().filter(end -> containers.get(end.name()).type() != ComponentType.UNKNOWN).forEach(store -> relationships.add(uses(code, store))));
        });
        return List.copyOf(relationships);
    }

    private static Relationship uses(Part source, Part target) {
        return new Relationship(source.name(), target.name(), RelationshipType.CALLS, null, null);
    }

    private static boolean isPublic(TerraformProject project, Resource resource) {
        Expression access = resource.block().find("is_publicly_accessible");
        if (resource.kind().contains("apprunner_service") || resource.kind().contains("/app-runner/")) {
            return access == null || !access.text().equals("false");
        }
        if (resource.kind().startsWith("azurerm_")) {
            Expression enabled = resource.block().find(resource.kind().equals("azurerm_container_app") ? "external_enabled" : "public_network_access_enabled");
            return enabled == null ? !resource.kind().equals("azurerm_container_app") : enabled.text().equals("true");
        }
        return project.usesIn(resource, "load_balancer", other -> false).stream().anyMatch(other -> isOpen(project, other))
            || project.resources().stream().filter(other -> PUBLIC_ACCESS.matcher(other.kind()).matches())
                .filter(other -> !other.kind().contains("_iam_") || Stream.of("member", "members").map(other.block().attributes()::get)
                    .anyMatch(value -> value != null && value.text().contains("allUsers")))
                .filter(other -> !other.kind().endsWith("_url") || "NONE".equals(project.text(other, other.block().attributes().get("authorization_type"))))
                .anyMatch(other -> project.uses(other, Set.of("depends_on"), none -> false).contains(resource));
    }

    /** A load balancer is open unless it is made for the inside. */
    private static boolean isOpen(TerraformProject project, Resource gate) {
        return GATE.matcher(gate.kind()).matches() && project.resources().stream()
            .filter(other -> other.module() == gate.module() && GATE.matcher(other.kind()).matches())
            .noneMatch(other -> Stream.of("internal", "load_balancer_scheme").map(other.block().attributes()::get)
                .anyMatch(value -> value != null && value.text().equals("true")));
    }
}
