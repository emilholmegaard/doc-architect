package com.docarchitect.core.util;

import com.docarchitect.core.model.ComponentType;
import com.docarchitect.core.model.Dependency;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * A product that a system can use, such as a database or an external service.
 *
 * @param name name of the product
 * @param type what it is used for
 */
public record Technology(String name, ComponentType type) {

    private record Rule(Pattern pattern, Technology technology) {}

    /** Helpers for developers and operators, which aren't part of the architecture. */
    private static final Pattern TOOLS = Pattern.compile(
        "exporter|pgadmin|pgweb|adminer|phpmyadmin|mongo-express|redis-?commander|redis-?insight|kafka-?ui|kafdrop|akhq"
            + "|kafka-?manager|cmak|schema-registry|control-center|zookeeper|prometheus|grafana|loki|promtail|jaeger|zipkin"
            + "|otel|opentelemetry|kibana|logstash|filebeat|fluentd|fluent-bit|mailhog|mailpit|maildev|mailcatcher|inbucket"
            + "|portainer|watchtower|cadvisor|alertmanager|busybox|dockerize|wait-?for|selenium|playwright|tempo$|dejavu|swagger|heapster|kube-state-metrics");

    private static final List<Rule> IMAGES = List.of(
        image("postgres|postgis|pgvector|timescale", "PostgreSQL", ComponentType.DATABASE),
        image("mariadb", "MariaDB", ComponentType.DATABASE),
        image("mysql|percona", "MySQL", ComponentType.DATABASE),
        image("mongo", "MongoDB", ComponentType.DATABASE),
        image("mssql|azure-sql|sql-?server", "SQL Server", ComponentType.DATABASE),
        image("^oracle|oracle-(xe|free)", "Oracle", ComponentType.DATABASE),
        image("cockroach", "CockroachDB", ComponentType.DATABASE),
        image("cassandra|scylla", "Cassandra", ComponentType.DATABASE),
        image("clickhouse", "ClickHouse", ComponentType.DATABASE),
        image("neo4j", "Neo4j", ComponentType.DATABASE),
        image("influxdb", "InfluxDB", ComponentType.DATABASE),
        image("couchdb|couchbase", "Couchbase", ComponentType.DATABASE),
        image("cosmos", "Azure Cosmos DB", ComponentType.DATABASE),
        image("dynamodb", "DynamoDB", ComponentType.DATABASE),
        image("elasticsearch", "Elasticsearch", ComponentType.DATABASE),
        image("opensearch", "OpenSearch", ComponentType.DATABASE),
        image("qdrant", "Qdrant", ComponentType.DATABASE),
        image("milvus", "Milvus", ComponentType.DATABASE),
        image("minio", "MinIO", ComponentType.DATABASE),
        image("azurite", "Azure Storage", ComponentType.DATABASE),
        image("redis|valkey|garnet|dragonfly", "Redis", ComponentType.CACHE),
        image("memcached", "Memcached", ComponentType.CACHE),
        image("rabbitmq", "RabbitMQ", ComponentType.MESSAGE_BROKER),
        image("kafka|redpanda", "Kafka", ComponentType.MESSAGE_BROKER),
        image("activemq|artemis", "ActiveMQ", ComponentType.MESSAGE_BROKER),
        image("^nats", "NATS", ComponentType.MESSAGE_BROKER),
        image("pulsar", "Pulsar", ComponentType.MESSAGE_BROKER),
        image("mosquitto|emqx", "MQTT", ComponentType.MESSAGE_BROKER),
        image("servicebus", "Azure Service Bus", ComponentType.MESSAGE_BROKER),
        image("nginx", "nginx", ComponentType.API_GATEWAY),
        image("traefik", "Traefik", ComponentType.API_GATEWAY),
        image("haproxy", "HAProxy", ComponentType.API_GATEWAY),
        image("envoy", "Envoy", ComponentType.API_GATEWAY),
        image("^kong", "Kong", ComponentType.API_GATEWAY),
        image("caddy", "Caddy", ComponentType.API_GATEWAY),
        image("keycloak", "Keycloak", ComponentType.SERVICE),
        image("^consul", "Consul", ComponentType.SERVICE));

    /** Patterns for "group/artifact". An artifact without a group starts after the last slash. */
    private static final List<Rule> LIBRARIES = List.of(
        image("org\\.postgresql/|r2dbc-postgresql|npgsql|/(pg|postgres|psycopg.*|asyncpg|tokio-postgres|postgrex)$|lib/pq|/pgx|jackc/",
            "PostgreSQL", ComponentType.DATABASE),
        image("mariadb", "MariaDB", ComponentType.DATABASE),
        image("mysql|pomelo\\.entityframework", "MySQL", ComponentType.DATABASE),
        image("mssql|entityframeworkcore\\.sqlserver|\\.data\\.sqlclient|/tedious$", "SQL Server", ComponentType.DATABASE),
        image("/ojdbc|/cx_oracle|/oracledb$|oracle\\.(entityframework|manageddataaccess)", "Oracle", ComponentType.DATABASE),
        image("sqlite|libsql", "SQLite", ComponentType.DATABASE),
        image("^com\\.h2database/|/h2$", "H2", ComponentType.DATABASE),
        image("hsqldb", "HSQLDB", ComponentType.DATABASE),
        image("mongo|/(motor|beanie)$", "MongoDB", ComponentType.DATABASE),
        image("clickhouse|/(ecto_ch|ch)$", "ClickHouse", ComponentType.DATABASE),
        image("cassandra", "Cassandra", ComponentType.DATABASE),
        image("neo4j", "Neo4j", ComponentType.DATABASE),
        image("elasticsearch|/elastic\\.clients", "Elasticsearch", ComponentType.DATABASE),
        image("opensearch", "OpenSearch", ComponentType.DATABASE),
        image("minio", "MinIO", ComponentType.DATABASE),
        image("redis|/(jedis|lettuce-core|hiredis|valkey.*)$", "Redis", ComponentType.CACHE),
        image("memcache", "Memcached", ComponentType.CACHE),
        image("rabbit|/(amqplib|pika|aio-pika|bunny|spring-boot-starter-amqp|amqp091-go|lapin|amqp)$", "RabbitMQ", ComponentType.MESSAGE_BROKER),
        image("kafka|/(sarama|faust.*)$", "Kafka", ComponentType.MESSAGE_BROKER),
        image("activemq|artemis", "ActiveMQ", ComponentType.MESSAGE_BROKER),
        image("nats-io/|/(nats|nats-py|nats\\.net)$", "NATS", ComponentType.MESSAGE_BROKER),
        image("servicebus", "Azure Service Bus", ComponentType.MESSAGE_BROKER),
        image("stripe", "Stripe", ComponentType.EXTERNAL),
        image("adyen", "Adyen", ComponentType.EXTERNAL),
        image("braintree", "Braintree", ComponentType.EXTERNAL),
        image("paypal", "PayPal", ComponentType.EXTERNAL),
        image("sendgrid", "SendGrid", ComponentType.EXTERNAL),
        image("twilio", "Twilio", ComponentType.EXTERNAL),
        image("slack[-_/]?(sdk|api|bolt|go)|@slack/|slack-go/", "Slack", ComponentType.EXTERNAL),
        image("dynamodb", "DynamoDB", ComponentType.DATABASE),
        image("@aws-sdk/(client|lib)-s3|awssdk/s3|aws-java-sdk-s3|awssdk\\.s3|aws-sdk-go-v2/service/s3$|aws-sdk-s3", "Amazon S3", ComponentType.EXTERNAL),
        image("aws.*[-/.]sqs$", "Amazon SQS", ComponentType.MESSAGE_BROKER),
        image("aws.*[-/.](sns|simplenotificationservice)$", "Amazon SNS", ComponentType.MESSAGE_BROKER),
        image("google.*firestore$", "Firestore", ComponentType.DATABASE),
        image("google.*pub-?sub$", "Google Pub/Sub", ComponentType.MESSAGE_BROKER),
        image("google.*bigquery$", "BigQuery", ComponentType.DATABASE),
        image("google.*storage$", "Google Cloud Storage", ComponentType.EXTERNAL),
        image("/boto3$|/aws-sdk|@aws-sdk/|software\\.amazon\\.awssdk|com\\.amazonaws|awssdk\\.(?!extensions)",
            "Amazon Web Services", ComponentType.EXTERNAL),
        image("com\\.google\\.cloud/|^google/cloud-|@google-cloud/|/google-cloud-|cloud\\.google\\.com/go", "Google Cloud", ComponentType.EXTERNAL),
        image("azure[.-]storage|@azure/storage", "Azure Storage", ComponentType.EXTERNAL),
        image("/openai$|^openai-php/|openai-java|sashabaranov/", "OpenAI", ComponentType.EXTERNAL),
        image("/anthropic$|@anthropic-ai/|anthropic-java", "Anthropic", ComponentType.EXTERNAL),
        image("firebase-admin", "Firebase", ComponentType.EXTERNAL),
        image("sentry", "Sentry", ComponentType.EXTERNAL),
        image("mailgun", "Mailgun", ComponentType.EXTERNAL),
        image("postmark", "Postmark", ComponentType.EXTERNAL),
        image("flysystem-aws-s3", "Amazon S3", ComponentType.EXTERNAL),
        image("microsoft[.-]graph", "Microsoft Graph", ComponentType.EXTERNAL),
        image("spring-boot-starter-mail|/nodemailer$|/mailkit$|/emails$|/fastapi-mail$", "Mail server", ComponentType.EXTERNAL));

    private static final Pattern TEST_LIBRARIES = Pattern.compile("test|mock|embed|fake|stub|eslint|@types/|health");
    private static final List<String> EMBEDDED = List.of("SQLite", "H2", "HSQLDB");

    private static Rule image(String pattern, String name, ComponentType type) {
        return new Rule(Pattern.compile(pattern), new Technology(name, type));
    }

    /**
     * Finds the product in a container image or resource.
     *
     * @param image image name, or another name that says what the container is
     * @return the product, if it is known
     */
    public static Optional<Technology> ofImage(String image) {
        return find(IMAGES, imageName(image));
    }

    /**
     * Finds the product that a library connects to.
     *
     * @param dependency a dependency from a build file
     * @return the product, if the library is known and isn't only for tests
     */
    public static Optional<Technology> ofLibrary(Dependency dependency) {
        String library = (dependency.groupId() + "/" + dependency.artifactId()).toLowerCase(Locale.ROOT);
        if (!List.of("compile", "runtime", "implementation", "api", "runtimeonly").contains(dependency.scope().toLowerCase(Locale.ROOT))
            || TEST_LIBRARIES.matcher(library).find()) {
            return Optional.empty();
        }
        return find(LIBRARIES, library);
    }

    /**
     * Tells whether a container only helps developers or operators.
     *
     * @param image name of the image
     * @return true for tools such as database clients and monitoring
     */
    public static boolean isTool(String image) {
        return TOOLS.matcher(imageName(image)).find();
    }

    /**
     * Returns the name of an image without registry, tag and variables.
     *
     * @param image image from a Compose file
     * @return lower-case name
     */
    public static String imageName(String image) {
        String path = image.toLowerCase(Locale.ROOT).replaceAll("\\$\\{[^}]*}", "").replaceAll("@sha256.*", "");
        return path.substring(path.lastIndexOf('/') + 1).replaceAll(":.*", "");
    }

    /**
     * Tells whether the database runs inside the service, so it is usually only used during development.
     *
     * @return true for databases such as SQLite and H2
     */
    public boolean isEmbedded() {
        return EMBEDDED.contains(name);
    }

    /**
     * Tells whether this is a database that applications usually access through JDBC, EF or a similar layer.
     *
     * @return true for relational databases
     */
    public boolean isRelational() {
        return isEmbedded() || List.of("PostgreSQL", "MariaDB", "MySQL", "SQL Server", "Oracle").contains(name);
    }

    private static Optional<Technology> find(List<Rule> rules, String text) {
        return rules.stream().filter(rule -> rule.pattern().matcher(text).find()).map(Rule::technology).findFirst();
    }
}
