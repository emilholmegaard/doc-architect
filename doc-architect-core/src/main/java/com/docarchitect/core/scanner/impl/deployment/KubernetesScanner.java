package com.docarchitect.core.scanner.impl.deployment;

import com.docarchitect.core.model.Component;
import com.docarchitect.core.model.ComponentType;
import com.docarchitect.core.model.Deployment;
import com.docarchitect.core.model.Relationship;
import com.docarchitect.core.model.RelationshipType;
import com.docarchitect.core.scanner.DeploymentFacts;
import com.docarchitect.core.scanner.ScanContext;
import com.docarchitect.core.scanner.ScanResult;
import com.docarchitect.core.scanner.base.AbstractJacksonScanner;
import com.docarchitect.core.scanner.base.AbstractPackageDependencyScanner;
import com.docarchitect.core.util.HostReferences;
import com.docarchitect.core.util.Technology;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.MappingIterator;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Reads the workloads in Kubernetes manifests, and how they use each other.
 *
 * <p>Workloads call each other through the names of Services, which can differ from the names of the workloads. A
 * workload uses another one if its environment, its arguments, or a ConfigMap or Secret that it loads has such a name
 * as a host. Kustomize overlays are merged with their base by name.</p>
 *
 * <p>Helm templates aren't valid YAML until Helm renders them, so they are skipped.</p>
 */
public class KubernetesScanner extends AbstractJacksonScanner {

    private static final Set<String> PATTERNS = Set.of("**/*.yaml", "**/*.yml");
    private static final Pattern MANIFEST = Pattern.compile("^apiVersion:\\s*\\S", Pattern.MULTILINE);
    private static final Pattern IGNORED = Pattern.compile("(^|.*/)(\\.github|e2e|tests?|testing|integration-?tests?)/.*");
    /** Jobs run once, so they aren't part of the running system. */
    private static final Set<String> WORKLOADS =
        Set.of("Deployment", "StatefulSet", "DaemonSet", "ReplicaSet", "Pod", "CronJob", "Rollout", "DeploymentConfig");
    /** Resources of operators that run a database or broker, with the product if the kind doesn't say it. */
    private static final Map<String, String> OPERATED = Map.of("Kafka", "kafka", "RabbitmqCluster", "rabbitmq",
        "Elasticsearch", "elasticsearch", "PostgresCluster", "postgres", "Redis", "redis", "RedisCluster", "redis",
        "MongoDB", "mongo", "MongoDBCommunity", "mongo");
    private static final Pattern KIND_SUFFIX = Pattern.compile("-(deployment|deploy|statefulset|daemonset)$");
    private static final Pattern SIDECAR = Pattern.compile("istio|linkerd|envoy|cloud-?sql-proxy|vault-agent|daprd");
    private static final Pattern CLUSTER_DOMAIN = Pattern.compile("\\.[\\w-]+\\.svc(\\.cluster\\.local)?\\b");

    private final ObjectMapper yaml = new ObjectMapper(new YAMLFactory());

    /** One workload, with the parts from all files that describe it. */
    private static final class Workload {
        private final String name;
        private final ComponentType type;
        private String image;
        private String source;
        private boolean isPublic;
        private final Map<String, String> labels = new HashMap<>();
        private final Set<String> hosts = new TreeSet<>();
        private final Set<String> settings = new LinkedHashSet<>();
        /** ConfigMaps and Secrets that are loaded as a whole. */
        private final Set<String> configurations = new LinkedHashSet<>();

        private Workload(String name, ComponentType type) {
            this.name = name;
            this.type = type;
        }
    }

    /** The manifests of a project, by what they are for. */
    private static final class Cluster {
        private final Map<String, Workload> workloads = new TreeMap<>();
        private final List<JsonNode> services = new ArrayList<>();
        private final Map<String, Map<String, String>> configurations = new HashMap<>();
        private final Set<String> publicServices = new HashSet<>();
        private final Set<String> namespaces = new TreeSet<>();
    }

    @Override
    public String getId() {
        return "kubernetes";
    }

    @Override
    public String getDisplayName() {
        return "Kubernetes Scanner";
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
        return 91;
    }

    @Override
    public boolean appliesTo(ScanContext context) {
        return manifests(context).findAny().isPresent();
    }

    private Stream<Path> manifests(ScanContext context) {
        return PATTERNS.stream().flatMap(context::findFiles).distinct().sorted()
            .filter(file -> !IGNORED.matcher(AbstractPackageDependencyScanner.relativePath(context, file)).matches())
            .filter(file -> {
                try {
                    String content = readFileContent(file);
                    return MANIFEST.matcher(content).find() && !content.contains("{{");
                } catch (IOException e) {
                    return false;
                }
            });
    }

    @Override
    public ScanResult scan(ScanContext context) {
        Cluster cluster = new Cluster();
        List<String> warnings = new ArrayList<>();
        manifests(context).forEach(file -> {
            String path = AbstractPackageDependencyScanner.relativePath(context, file);
            try (MappingIterator<JsonNode> documents = yaml.readerFor(JsonNode.class).readValues(file.toFile())) {
                while (documents.hasNextValue()) {
                    JsonNode document = documents.nextValue();
                    if (document.path("kind").asText("").equals("List")) {
                        document.path("items").forEach(item -> read(cluster, item, path));
                    } else {
                        read(cluster, document, path);
                    }
                }
            } catch (IOException e) {
                log.warn("Failed to read {}: {}", path, e.getMessage());
                warnings.add(path + " isn't a valid YAML file");
            }
        });
        cluster.services.forEach(service -> addService(cluster, service));
        addConfigurations(cluster, new ServiceCode(context));

        // A patch without an image only changes a workload that isn't in this project
        List<Workload> workloads = cluster.workloads.values().stream()
            .filter(workload -> workload.image != null || workload.type != ComponentType.UNKNOWN).toList();
        return ScanResult.of(getId(), new DeploymentFacts(workloads.stream().map(KubernetesScanner::container).toList(),
            relationships(workloads, cluster.namespaces), null), warnings);
    }

    private static void read(Cluster cluster, JsonNode document, String path) {
        String kind = document.path("kind").asText("");
        String name = document.path("metadata").path("name").asText("");
        String version = document.path("apiVersion").asText("");
        JsonNode spec = document.path("spec");
        String namespace = document.path("metadata").path("namespace").asText("");
        if (!namespace.isEmpty()) {
            cluster.namespaces.add(namespace);
        }
        boolean isKnative = kind.equals("Service") && version.startsWith("serving.knative.dev/");
        if (WORKLOADS.contains(kind) || isKnative) {
            Workload workload = cluster.workloads.computeIfAbsent(name, key -> new Workload(key, ComponentType.UNKNOWN));
            readPod(workload, switch (kind) {
                case "Pod" -> document;
                case "CronJob" -> spec.path("jobTemplate").path("spec").path("template");
                default -> spec.path("template");
            }, path);
            if (isKnative) {
                workload.hosts.add(name);
                workload.isPublic = true;
            }
        } else if (OPERATED.containsKey(kind) || kind.equals("Cluster") && version.startsWith("postgresql.cnpg.io/")) {
            Technology product = Technology.ofImage(OPERATED.getOrDefault(kind, "postgres")).orElseThrow();
            Workload workload = new Workload(name, product.type());
            workload.image = product.name();
            workload.source = path;
            // Operators create Services with these names
            Stream.of("", "-kafka-bootstrap", "-rw", "-ro", "-primary", "-svc", "-es-http")
                .forEach(suffix -> workload.hosts.add(name + suffix));
            cluster.workloads.putIfAbsent(name, workload);
        } else if (kind.equals("Service")) {
            cluster.services.add(document);
        } else if (kind.equals("ConfigMap") || kind.equals("Secret")) {
            Map<String, String> data = cluster.configurations.computeIfAbsent(kind + "/" + name, key -> new TreeMap<>());
            // Values under "data" of a Secret are encoded, and nobody should have real ones in a repository
            document.path(kind.equals("Secret") ? "stringData" : "data").properties()
                .forEach(entry -> addValue(data, entry.getKey(), entry.getValue().asText()));
        } else if (kind.equals("Kustomization")) {
            document.path("configMapGenerator").forEach(generator -> {
                Map<String, String> data = cluster.configurations
                    .computeIfAbsent("ConfigMap/" + generator.path("name").asText(), key -> new TreeMap<>());
                generator.path("literals").forEach(literal -> {
                    String[] parts = literal.asText().split("=", 2);
                    addValue(data, parts[0], parts.length > 1 ? parts[1] : "");
                });
            });
        } else if (kind.equals("Ingress")) {
            // Older versions have "serviceName" instead of "service.name"
            Stream.concat(spec.findValues("serviceName").stream(),
                    spec.findValues("service").stream().map(service -> service.path("name")))
                .forEach(service -> cluster.publicServices.add(service.asText()));
        } else if (kind.equals("HTTPRoute") || kind.equals("GRPCRoute")) {
            spec.findValues("backendRefs").forEach(references ->
                references.forEach(reference -> cluster.publicServices.add(reference.path("name").asText())));
        } else if (kind.equals("VirtualService") && !spec.path("gateways").isEmpty()) {
            // The host can have the namespace after the name
            spec.findValues("destination").forEach(destination ->
                cluster.publicServices.add(destination.path("host").asText("").split("\\.")[0]));
        } else if (kind.equals("Route") && version.startsWith("route.openshift.io/")) {
            cluster.publicServices.add(spec.path("to").path("name").asText());
        }
    }

    private static void readPod(Workload workload, JsonNode pod, String path) {
        pod.path("metadata").path("labels").properties()
            .forEach(label -> workload.labels.put(label.getKey(), label.getValue().asText()));
        JsonNode spec = pod.path("spec");
        List<JsonNode> all = spec.path("containers").valueStream().toList();
        List<JsonNode> main = all.stream()
            .filter(container -> !SIDECAR.matcher(container.path("image").asText("")).find()).toList();
        // A proxy on its own is a gateway and not a sidecar
        List<JsonNode> containers = main.isEmpty() ? all : main;
        containers.stream().map(container -> container.path("image").asText("")).filter(image -> !image.isEmpty())
            .min((first, second) -> Boolean.compare(Technology.isTool(first), Technology.isTool(second)))
            .ifPresent(image -> {
                if (workload.image == null) {
                    workload.image = image;
                    workload.source = path;
                }
            });
        for (JsonNode container : containers) {
            container.path("env").forEach(variable -> {
                JsonNode source = variable.path("valueFrom");
                String key = variable.path("name").asText();
                workload.settings.add(key + "=" + variable.path("value").asText(""));
                addKey(workload, key, "ConfigMap", source.path("configMapKeyRef"));
                addKey(workload, key, "Secret", source.path("secretKeyRef"));
            });
            container.path("envFrom").forEach(source -> {
                addConfiguration(workload, "ConfigMap", source.path("configMapRef").path("name"));
                addConfiguration(workload, "Secret", source.path("secretRef").path("name"));
            });
            Stream.of("command", "args").forEach(field ->
                container.path(field).forEach(argument -> workload.settings.add(argument.asText())));
        }
        spec.path("volumes").forEach(volume -> Stream.concat(Stream.of(volume), volume.path("projected").path("sources").valueStream())
            .forEach(source -> {
                addConfiguration(workload, "ConfigMap", source.path("configMap").path("name"));
                addConfiguration(workload, "Secret", source.path("secret").path("secretName"));
                addConfiguration(workload, "Secret", source.path("secret").path("name"));
            }));
    }

    /** Remembers a single value as "variable" TAB "configuration" TAB "key", because its file may come later. */
    private static void addKey(Workload workload, String variable, String kind, JsonNode reference) {
        if (!reference.isMissingNode()) {
            workload.settings.add(variable + "\t" + kind + "/" + reference.path("name").asText() + "\t" + reference.path("key").asText());
        }
    }

    /** Keeps all values if each environment has its own file with the same configuration. */
    private static void addValue(Map<String, String> data, String key, String value) {
        data.merge(key, value, (before, after) -> List.of(before.split(" ")).contains(after) ? before : before + " " + after);
    }

    private static void addConfiguration(Workload workload, String kind, JsonNode name) {
        if (!name.isMissingNode()) {
            workload.configurations.add(kind + "/" + name.asText());
        }
    }

    private static void addService(Cluster cluster, JsonNode service) {
        String name = service.path("metadata").path("name").asText();
        JsonNode spec = service.path("spec");
        if (spec.path("type").asText("").equals("ExternalName")) {
            Technology product = Technology.ofImage(name).orElse(new Technology(null, ComponentType.EXTERNAL));
            Workload external = new Workload(name, product.type());
            external.image = product.name();
            external.hosts.add(name);
            cluster.workloads.putIfAbsent(name, external);
            return;
        }
        Map<String, String> selector = new HashMap<>();
        spec.path("selector").properties().forEach(label -> selector.put(label.getKey(), label.getValue().asText()));
        if (selector.isEmpty()) {
            return;
        }
        boolean isPublic = cluster.publicServices.contains(name)
            || List.of("LoadBalancer", "NodePort").contains(spec.path("type").asText(""));
        cluster.workloads.values().stream().filter(workload -> workload.labels.entrySet().containsAll(selector.entrySet()))
            .forEach(workload -> {
                workload.hosts.add(name);
                workload.isPublic |= isPublic;
            });
    }

    private static void addConfigurations(Cluster cluster, ServiceCode code) {
        Map<String, Integer> uses = new HashMap<>();
        cluster.workloads.values().forEach(workload ->
            workload.configurations.forEach(configuration -> uses.merge(configuration, 1, Integer::sum)));
        for (Workload workload : cluster.workloads.values()) {
            List<String> settings = new ArrayList<>();
            for (String setting : workload.settings) {
                String[] parts = setting.split("\t", -1);
                settings.add(parts.length != 3 ? setting
                    : parts[0] + "=" + cluster.configurations.getOrDefault(parts[1], Map.of()).getOrDefault(parts[2], ""));
            }
            // A configuration for several workloads doesn't say which of them uses an address in it, but their code does
            workload.configurations.forEach(configuration -> cluster.configurations.getOrDefault(configuration, Map.of())
                .forEach((key, value) -> {
                    if (uses.get(configuration) == 1 || value.length() > 2 && code.uses(workload.name, key)) {
                        settings.add(key + "=" + value);
                    }
                }));
            workload.settings.clear();
            workload.settings.addAll(settings);
        }
    }

    private static Component container(Workload workload) {
        Map<String, String> metadata = new TreeMap<>();
        if (workload.source != null) {
            metadata.put(Deployment.SOURCE, workload.source);
        }
        if (workload.isPublic) {
            metadata.put(Deployment.ENTRY_POINT, "true");
        }
        if (!workload.hosts.isEmpty()) {
            metadata.put(DeploymentFacts.HOSTS, String.join(",", workload.hosts));
        }
        return new Component(workload.name, KIND_SUFFIX.matcher(workload.name).replaceAll(""), workload.type, null,
            workload.image, null, metadata);
    }

    private static List<Relationship> relationships(List<Workload> workloads, Set<String> namespaces) {
        List<Relationship> relationships = new ArrayList<>();
        for (Workload source : workloads) {
            String settings = CLUSTER_DOMAIN.matcher("\n" + String.join("\n", source.settings) + "\n").replaceAll("");
            for (Workload target : workloads) {
                if (source == target) {
                    continue;
                }
                // "orders.shop" is the Service "orders" in the namespace "shop"
                Stream<String> hosts = target.hosts.stream().flatMap(host ->
                    Stream.concat(Stream.of(host), namespaces.stream().map(namespace -> host + "." + namespace)));
                hosts.filter(host -> HostReferences.mentions(settings, host)).findFirst().ifPresent(host -> {
                    boolean isHttp = Pattern.compile("https?://" + Pattern.quote(host) + "(?![\\w-])").matcher(settings).find();
                    relationships.add(new Relationship(source.name, target.name, RelationshipType.CALLS, null, isHttp ? "HTTP" : null));
                });
            }
        }
        return relationships;
    }
}
