package com.docarchitect.core.scanner.impl.deployment;

import com.docarchitect.core.model.Component;
import com.docarchitect.core.model.ComponentType;
import com.docarchitect.core.model.Deployment;
import com.docarchitect.core.scanner.DeploymentFacts;
import com.docarchitect.core.scanner.ScanResult;
import com.docarchitect.core.scanner.ScannerTestBase;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

/**
 * Tests for {@link KubernetesScanner}.
 */
class KubernetesScannerTest extends ScannerTestBase {

    private final KubernetesScanner scanner = new KubernetesScanner();

    private static String workload(String kind, String name, String container) {
        return """
            apiVersion: apps/v1
            kind: %s
            metadata: {name: %s}
            spec: {template: {metadata: {labels: {app: %s, tier: x}}, spec: {containers: [%s]}}}
            ---
            """.formatted(kind, name, name, container);
    }

    private static String service(String name, String app, String more) {
        return """
            apiVersion: v1
            kind: Service
            metadata: {name: %s, namespace: shop}
            spec: {selector: {app: %s}%s}
            ---
            """.formatted(name, app, more);
    }

    private static List<String> relationships(DeploymentFacts facts) {
        return facts.relationships().stream().map(relationship -> relationship.sourceId() + " → " + relationship.targetId()
            + (relationship.technology() == null ? "" : " " + relationship.technology())).toList();
    }

    private static List<String> publicContainers(DeploymentFacts facts) {
        return facts.containers().stream().filter(container -> container.metadata().containsKey(Deployment.ENTRY_POINT))
            .map(Component::name).toList();
    }

    @Test
    void scan_withServices_connectsWorkloadsByServiceNames() throws IOException {
        createFile("k8s/all.yaml",
            workload("Deployment", "web-deployment", "{image: 'shop/web:1', env: [{name: API, value: 'http://orders-svc.shop.svc.cluster.local:80'}]}")
            + workload("Deployment", "orders", "{image: istio/proxyv2}, {image: 'shop/orders:1', args: ['--billing=grpc://billing.shop:50051']}")
            + workload("Deployment", "billing", "{image: 'shop/billing:1'}")
            + workload("Job", "migrate", "{image: 'shop/orders:1'}")
            + service("web", "web-deployment", "") + service("orders-svc", "orders", "") + service("billing", "billing", "")
            + service("headless", "nothing", ""));

        ScanResult result = scanner.scan(context);

        assertThat(scanner.appliesTo(context)).isTrue();
        assertThat(result.deployment().containers())
            .extracting(Component::id, Component::name, Component::type, Component::technology,
                container -> container.metadata().get(DeploymentFacts.HOSTS), container -> container.metadata().get(Deployment.SOURCE))
            .containsExactly(
                tuple("billing", "billing", ComponentType.UNKNOWN, "shop/billing:1", "billing", "k8s/all.yaml"),
                tuple("orders", "orders", ComponentType.UNKNOWN, "shop/orders:1", "orders-svc", "k8s/all.yaml"),
                tuple("web-deployment", "web", ComponentType.UNKNOWN, "shop/web:1", "web", "k8s/all.yaml"));
        assertThat(relationships(result.deployment())).containsExactly("orders → billing", "web-deployment → orders HTTP");
    }

    @Test
    void scan_withConfigurations_followsReferences() throws IOException {
        createFile("k8s/apps.yml",
            workload("Deployment", "a", "{image: a, env: [{name: URL, valueFrom: {configMapKeyRef: {name: urls, key: c}}}]}")
            + workload("Deployment", "b", "{image: b, envFrom: [{configMapRef: {name: b-config}}, {configMapRef: {name: shared}}]}")
            + workload("Deployment", "c", "{image: c, envFrom: [{secretRef: {name: c-secret}}, {configMapRef: {name: shared}}]}")
            + workload("StatefulSet", "db", "{image: 'postgres:17'}") + service("db", "db", "")
            + service("a", "a", "") + service("b", "b", "") + service("c", "c", ""));
        createFile("k8s/config.yml", """
            apiVersion: v1
            kind: List
            items:
              - {apiVersion: v1, kind: ConfigMap, metadata: {name: urls}, data: {c: 'http://c:80', b: 'http://b:80'}}
              - {apiVersion: v1, kind: ConfigMap, metadata: {name: shared}, data: {all: 'http://a:80'}}
              - {apiVersion: v1, kind: Secret, metadata: {name: c-secret}, stringData: {DB_HOST: db}}
            """);
        createFile("k8s/kustomization.yaml", """
            apiVersion: kustomize.config.k8s.io/v1beta1
            kind: Kustomization
            configMapGenerator: [{name: b-config, literals: ['A=http://c:80', FLAG]}]
            """);

        // Nothing calls "a", because its address is in a ConfigMap that two workloads share
        assertThat(relationships(scanner.scan(context).deployment())).containsExactly("a → c HTTP", "b → c HTTP", "c → db");
    }

    @Test
    void scan_withRoutes_marksPublicWorkloads() throws IOException {
        StringBuilder manifests = new StringBuilder();
        for (String name : List.of("ingress", "old", "gateway", "mesh", "balancer", "openshift", "internal")) {
            manifests.append(workload("Deployment", name, "{image: " + name + "}"))
                .append(service(name, name, name.equals("balancer") ? ", type: LoadBalancer" : ""));
        }
        createFile("k8s/all.yaml", manifests + """
            apiVersion: networking.k8s.io/v1
            kind: Ingress
            metadata: {name: new}
            spec: {defaultBackend: {service: {name: ingress}}}
            ---
            apiVersion: extensions/v1beta1
            kind: Ingress
            metadata: {name: old}
            spec: {rules: [{http: {paths: [{backend: {serviceName: old, servicePort: 80}}]}}]}
            ---
            apiVersion: gateway.networking.k8s.io/v1
            kind: HTTPRoute
            metadata: {name: route}
            spec: {rules: [{backendRefs: [{name: gateway, port: 80}]}]}
            ---
            apiVersion: networking.istio.io/v1
            kind: VirtualService
            metadata: {name: mesh}
            spec: {gateways: [public], http: [{route: [{destination: {host: mesh.shop.svc.cluster.local}}]}]}
            ---
            apiVersion: route.openshift.io/v1
            kind: Route
            metadata: {name: route}
            spec: {to: {kind: Service, name: openshift}}
            """);

        assertThat(publicContainers(scanner.scan(context).deployment()))
            .containsExactly("balancer", "gateway", "ingress", "mesh", "old", "openshift");
    }

    @Test
    void scan_withOperatorsAndOtherKinds_findsThem() throws IOException {
        createFile("k8s/all.yaml", """
            apiVersion: kafka.strimzi.io/v1
            kind: Kafka
            metadata: {name: events}
            ---
            apiVersion: postgresql.cnpg.io/v1
            kind: Cluster
            metadata: {name: db}
            ---
            apiVersion: v1
            kind: Service
            metadata: {name: payments}
            spec: {type: ExternalName, externalName: payments.example.com}
            ---
            apiVersion: serving.knative.dev/v1
            kind: Service
            metadata: {name: resizer}
            spec: {template: {spec: {containers: [{image: shop/resizer}]}}}
            ---
            apiVersion: batch/v1
            kind: CronJob
            metadata: {name: report}
            spec: {jobTemplate: {spec: {template: {spec: {containers: [{image: shop/report, env: [
              {name: DB, value: 'postgres://db-rw:5432'}, {name: K, value: 'events-kafka-bootstrap:9092'},
              {name: P, value: 'https://payments/v1'}]}]}}}}}
            """);

        DeploymentFacts facts = scanner.scan(context).deployment();

        assertThat(facts.containers()).extracting(Component::name, Component::type, Component::technology).containsExactly(
            tuple("db", ComponentType.DATABASE, "PostgreSQL"), tuple("events", ComponentType.MESSAGE_BROKER, "Kafka"),
            tuple("payments", ComponentType.EXTERNAL, null), tuple("report", ComponentType.UNKNOWN, "shop/report"),
            tuple("resizer", ComponentType.UNKNOWN, "shop/resizer"));
        assertThat(relationships(facts)).containsExactly("report → db", "report → events", "report → payments HTTP");
        assertThat(publicContainers(facts)).containsExactly("resizer");
    }

    @Test
    void scan_withOverlay_mergesItWithTheBase() throws IOException {
        createFile("base/orders.yaml", workload("Deployment", "orders", "{name: app, image: 'shop/orders:1'}"));
        createFile("base/billing.yaml", workload("Deployment", "billing", "{name: app, image: 'shop/billing:1'}")
            + service("billing", "billing", ""));
        createFile("a-prod/patch.yaml", """
            apiVersion: apps/v1
            kind: Deployment
            metadata: {name: orders}
            spec: {template: {spec: {containers: [{name: app, env: [{name: B, value: 'http://billing'}]}]}}}
            """);
        createFile("a-prod/other.yaml", "apiVersion: apps/v1\nkind: Deployment\nmetadata: {name: elsewhere}\nspec: {replicas: 2}\n");

        DeploymentFacts facts = scanner.scan(context).deployment();

        assertThat(facts.containers()).extracting(Component::name).containsExactly("billing", "orders");
        assertThat(facts.containers().getLast().metadata()).containsEntry(Deployment.SOURCE, "base/orders.yaml");
        assertThat(relationships(facts)).containsExactly("orders → billing HTTP");
    }

    @Test
    void scan_withOnlyAProxy_keepsIt() throws IOException {
        createFile("k8s/edge.yaml", workload("Deployment", "edge", "{image: 'envoyproxy/envoy:v1.35'}"));

        assertThat(scanner.scan(context).deployment().containers()).extracting(Component::technology)
            .containsExactly("envoyproxy/envoy:v1.35");
    }

    @Test
    void scan_withOtherFiles_skipsThem() throws IOException {
        createFile("config.yaml", "name: x\n");
        createFile("chart/templates/app.yaml", "apiVersion: apps/v1\nkind: Deployment\nmetadata: {name: {{ .Release.Name }}}\n");
        createFile(".github/x.yaml", workload("Deployment", "ci", "{image: ci}"));
        assertThat(scanner.appliesTo(context)).isFalse();

        createFile("broken.yaml", "apiVersion: v1\nkind: [\n");
        assertThat(scanner.scan(context).warnings()).containsExactly("broken.yaml isn't a valid YAML file");
    }

    @Test
    void scan_withSharedConfiguration_connectsServicesThatReadTheSetting() throws IOException {
        createFile("k8s/all.yaml", """
            apiVersion: v1
            kind: ConfigMap
            metadata: {name: addresses}
            data: {ORDERS_ADDR: "orders:8080", USERS__ADDR: "users:8080", SPRING_DATASOURCE_URL: "jdbc:postgresql://shop-db:5432/shop"}
            ---
            """
            + workload("Deployment", "web", "{image: 'shop/web:1', envFrom: [{configMapRef: {name: addresses}}]}")
            + workload("Deployment", "orders", "{image: 'shop/orders:1', envFrom: [{configMapRef: {name: addresses}}]}")
            + workload("Deployment", "users", "{image: 'shop/users:1'}")
            + workload("Deployment", "unknown", "{image: 'shop/unknown:1', envFrom: [{configMapRef: {name: addresses}}]}")
            + workload("StatefulSet", "shop-db", "{image: 'postgres:16'}")
            + service("orders", "orders", "") + service("users", "users", "") + service("shop-db", "shop-db", ""));
        createFile("other/config.yaml", """
            apiVersion: v1
            kind: ConfigMap
            metadata: {name: addresses}
            data: {ORDERS_ADDR: "orders.elsewhere.example:8080"}
            """);
        createFile("src/web/app.py", "orders = os.environ['ORDERS_ADDR']\nother = os.environ['MY_USERS__ADDR']\n");
        createFile("src/web/tests/test_app.py", "os.environ['USERS__ADDR'] = 'x'\n");
        createFile("src/orders/src/main/java/Orders.java", "class Orders { String users = config.get(\"USERS:ADDR\"); }");

        assertThat(relationships(scanner.scan(context).deployment()))
            .contains("web → orders", "orders → users", "orders → shop-db")
            .doesNotContain("web → users").noneMatch(link -> link.startsWith("unknown"));
    }
}
