package com.docarchitect.core.scanner.impl.deployment;

import com.docarchitect.core.model.ComponentType;
import com.docarchitect.core.util.Technology;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;

/**
 * What a cloud resource is for. The names are those of the Terraform providers, and of modules that many projects use.
 */
final class CloudResource {

    /** A kind of database, cache or queue. The product is null if an attribute has it. */
    private record Store(Pattern pattern, String product, ComponentType type) {
    }

    private record Platform(Pattern pattern, String name) {
    }

    /** Attributes with the product, such as "aurora-postgresql" and "POSTGRES_16". */
    private static final List<String> ENGINES = List.of("engine", "engine_type", "database_version");

    private static final List<Store> STORES = List.of(
        store("aws_(db_instance|rds_cluster)|azurerm_mssql_managed_instance|google_sql_database_instance", null, ComponentType.DATABASE),
        store("azurerm_postgresql(_flexible)?_server|.*/postgresql", "PostgreSQL", ComponentType.DATABASE),
        store("azurerm_(mysql(_flexible)?|mariadb)_server|.*/mysql", "MySQL", ComponentType.DATABASE),
        store("azurerm_(mssql|sql)_database|.*/mssql", "SQL Server", ComponentType.DATABASE),
        store("aws_dynamodb_table|.*/dynamodb-table/aws", "DynamoDB", ComponentType.DATABASE),
        store("aws_docdb_cluster|azurerm_cosmosdb_mongo_database", "MongoDB", ComponentType.DATABASE),
        store("aws_(opensearch|elasticsearch)_domain|.*/opensearch/aws(//.*)?", "OpenSearch", ComponentType.DATABASE),
        store("aws_redshift_cluster|aws_redshiftserverless_workgroup", "Amazon Redshift", ComponentType.DATABASE),
        store("aws_neptune_cluster", "Amazon Neptune", ComponentType.DATABASE),
        store("aws_s3_bucket|.*/s3-bucket/aws", "Amazon S3", ComponentType.DATABASE),
        store("google_firestore_database|google_firestore_document", "Firestore", ComponentType.DATABASE),
        store("google_bigquery_dataset|.*/bigquery/google", "BigQuery", ComponentType.DATABASE),
        store("google_spanner_instance", "Cloud Spanner", ComponentType.DATABASE),
        store("google_bigtable_instance", "Bigtable", ComponentType.DATABASE),
        store("google_storage_bucket|.*/cloud-storage/google(//.*)?", "Google Cloud Storage", ComponentType.DATABASE),
        store("azurerm_cosmosdb_account", "Azure Cosmos DB", ComponentType.DATABASE),
        store("azurerm_storage_account", "Azure Storage", ComponentType.DATABASE),
        store("aws_(elasticache_(cluster|replication_group|serverless_cache)|memorydb_cluster)|google_redis_(instance|cluster)"
            + "|azurerm_(redis_cache|managed_redis)|.*/(elasticache(-redis)?|memorystore)/\\w+(//.*)?", "Redis", ComponentType.CACHE),
        store("aws_mq_broker", null, ComponentType.MESSAGE_BROKER),
        store("aws_msk(_serverless)?_cluster|.*/msk-kafka-cluster/aws|google_managed_kafka_cluster", "Kafka", ComponentType.MESSAGE_BROKER),
        store("aws_sqs_queue|.*/sqs/aws", "Amazon SQS", ComponentType.MESSAGE_BROKER),
        store("aws_sns_topic|.*/sns/aws", "Amazon SNS", ComponentType.MESSAGE_BROKER),
        store("aws_kinesis_stream", "Amazon Kinesis", ComponentType.MESSAGE_BROKER),
        store("aws_cloudwatch_event_bus|.*/eventbridge/aws", "Amazon EventBridge", ComponentType.MESSAGE_BROKER),
        store("google_pubsub_topic|.*/pubsub/google", "Google Pub/Sub", ComponentType.MESSAGE_BROKER),
        store("azurerm_servicebus_namespace", "Azure Service Bus", ComponentType.MESSAGE_BROKER),
        store("azurerm_eventhub_namespace", "Azure Event Hubs", ComponentType.MESSAGE_BROKER),
        store(".*/rds(-aurora)?/aws", null, ComponentType.DATABASE));

    private static final List<Platform> PLATFORMS = List.of(
        platform("aws_ecs_service|.*/ecs/aws//modules/service", "Amazon ECS"),
        platform("aws_apprunner_service|.*/app-runner/aws", "AWS App Runner"),
        platform("aws_lambda_function|.*/lambda/aws", "AWS Lambda"),
        platform("google_cloud_run(_v2)?_service|.*/cloud-run/google(//.*)?", "Google Cloud Run"),
        platform("google_cloudfunctions2?_function", "Google Cloud Functions"),
        platform("azurerm_container_app", "Azure Container Apps"),
        platform("azurerm_((linux|windows)_web_app|app_service)", "Azure App Service"),
        platform("azurerm_((linux|windows)_)?function_app(_flex_consumption)?", "Azure Functions"),
        platform("kubernetes_(deployment|stateful_set|daemon_?set)(_v1)?", "Kubernetes"));

    /** What passes an address or a secret on, so the thing behind it is what a service uses. */
    private static final Pattern PASSES_ON = Pattern.compile(
        "\\w*(secret|ssm_parameter|task_definition|ingress_connection|function_url|lambda_alias|cluster_instance|app_configuration_key"
            + "|sql_database|flexible_server_database|cosmosdb_sql_database|service_discovery_service|servicebus_(queue|topic)|eventhub"
            + "|storage_container|cluster_endpoint)\\w*|kubernetes_(config_map|service|secret)(_v1)?");

    /** Connects a function or a service to a queue, from outside both of them. */
    private static final Pattern CONNECTS = Pattern.compile(
        "aws_(lambda_event_source_mapping|sns_topic_subscription|cloudwatch_event_target|pipes_pipe)|google_(pubsub_subscription|eventarc_trigger)");

    private CloudResource() {
    }

    private static Store store(String pattern, String product, ComponentType type) {
        return new Store(Pattern.compile(pattern), product, type);
    }

    private static Platform platform(String pattern, String name) {
        return new Platform(Pattern.compile(pattern), name);
    }

    /**
     * Finds the product of a database, cache or queue.
     *
     * @param kind type of the resource, or source of the module
     * @param attributes gives the value of an attribute, or null
     * @return the product, or empty if this is something else
     */
    static Optional<Technology> store(String kind, UnaryOperator<String> attributes) {
        return STORES.stream().filter(store -> store.pattern().matcher(kind).matches()).findFirst().map(store -> {
            if (store.product() != null) {
                return new Technology(store.product(), store.type());
            }
            return ENGINES.stream().map(attributes).filter(value -> value != null && !value.isBlank())
                .flatMap(value -> Technology.ofImage(value.replace('_', '-')).or(() -> value.toLowerCase(Locale.ROOT).startsWith("sqlserver")
                    ? Optional.of(new Technology("SQL Server", store.type())) : Optional.empty()).stream())
                .findFirst().orElse(new Technology(store.type() == ComponentType.DATABASE ? "SQL database" : "Message broker", store.type()));
        });
    }

    /**
     * Finds the service of the cloud that runs code.
     *
     * @param kind type of the resource, or source of the module
     * @return its name, or empty if this doesn't run code
     */
    static Optional<String> platform(String kind) {
        return PLATFORMS.stream().filter(platform -> platform.pattern().matcher(kind).matches()).map(Platform::name).findFirst();
    }

    /**
     * Tells whether this only passes an address or a secret on.
     *
     * @param kind type of the resource
     * @return true for secrets, parameters, task definitions and the like
     */
    static boolean passesOn(String kind) {
        return PASSES_ON.matcher(kind).matches();
    }

    /**
     * Tells whether this starts code when there is a message.
     *
     * @param kind type of the resource
     * @return true for subscriptions and triggers
     */
    static boolean connects(String kind) {
        return CONNECTS.matcher(kind).matches();
    }
}
