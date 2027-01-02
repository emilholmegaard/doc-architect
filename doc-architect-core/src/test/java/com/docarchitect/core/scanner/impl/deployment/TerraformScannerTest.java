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
 * Tests for {@link TerraformScanner}.
 */
class TerraformScannerTest extends ScannerTestBase {

    private final TerraformScanner scanner = new TerraformScanner();

    private DeploymentFacts scan() {
        ScanResult result = scanner.scan(context);
        assertThat(result.warnings()).isEmpty();
        return result.deployment();
    }

    private static List<String> relationships(DeploymentFacts facts) {
        return facts.relationships().stream().map(relationship -> relationship.sourceId() + " → " + relationship.targetId()).toList();
    }

    private static List<String> publicContainers(DeploymentFacts facts) {
        return facts.containers().stream().filter(container -> container.metadata().containsKey(Deployment.ENTRY_POINT)).map(Component::name).toList();
    }

    @Test
    void scan_withStores_findsProducts() throws IOException {
        createFile("infra/main.tf", """
            variable "env" { default = "dev" }
            resource "aws_db_instance" "orders" {
              identifier = "${var.env}-orders"
              engine     = "postgres"
            }
            resource "aws_db_instance" "erp" { engine = "sqlserver-se" }
            resource "aws_db_instance" "unknown" { engine = var.engine }
            resource "google_sql_database_instance" "main" { database_version = "MYSQL_8_0" }
            module "cart" {
              source = "terraform-aws-modules/dynamodb-table/aws"
              name   = "prod-carts"
            }
            module "accounts" {
              source               = "GoogleCloudPlatform/sql-db/google//modules/postgresql"
              additional_databases = [{ name = "accounts-db" }, { name = "ledger-db" }]
            }
            resource "aws_mq_broker" "mq" { engine_type = "RabbitMQ" }
            resource "aws_elasticache_replication_group" "redis" { replication_group_id = "sessions" }
            resource "aws_sqs_queue" "failed" { name = "orders-dlq" }
            resource "aws_s3_bucket" "logs" { bucket = "access-logs" }
            resource "aws_iam_role" "role" { name = "orders" }
            """);

        assertThat(scanner.appliesTo(context)).isTrue();
        assertThat(scan().containers()).extracting(Component::name, Component::type, Component::technology)
            .containsExactlyInAnyOrder(
                tuple("orders PostgreSQL", ComponentType.DATABASE, "PostgreSQL"),
                tuple("erp SQL Server", ComponentType.DATABASE, "SQL Server"),
                tuple("unknown SQL database", ComponentType.DATABASE, "SQL database"),
                tuple("MySQL", ComponentType.DATABASE, "MySQL"),
                tuple("carts DynamoDB", ComponentType.DATABASE, "DynamoDB"),
                tuple("accounts-db", ComponentType.DATABASE, "PostgreSQL"),
                tuple("ledger-db", ComponentType.DATABASE, "PostgreSQL"),
                tuple("mq", ComponentType.MESSAGE_BROKER, "RabbitMQ"),
                tuple("sessions Redis", ComponentType.CACHE, "Redis"));
    }

    @Test
    void scan_withAddressThroughModulesAndSecrets_connectsServices() throws IOException {
        createFile("live/main.tf", """
            module "data" { source = "../modules/data" }
            module "app" {
              source  = "../modules/app"
              db_host = module.data.host
            }
            """);
        createFile("modules/data/main.tf", """
            resource "aws_rds_cluster" "orders" {
              cluster_identifier = "orders"
              engine             = "aurora-postgresql"
            }
            output "host" { value = aws_rds_cluster.orders.endpoint }
            """);
        createFile("modules/app/main.tf", """
            variable "db_host" {}
            resource "aws_secretsmanager_secret" "db" { name = "db" }
            resource "aws_secretsmanager_secret_version" "db" {
              secret_id     = aws_secretsmanager_secret.db.id
              secret_string = jsonencode({ host = var.db_host })
            }
            module "orders" {
              source = "./service"
              name   = "orders"
              image  = "shop/orders:1"
              secrets = { DB = aws_secretsmanager_secret_version.db.arn }
            }
            module "web" {
              source  = "./service"
              name    = "web"
              image   = "shop/web:1"
              secrets = { API = "http://${module.orders.name}" }
            }
            """);
        createFile("modules/app/service/main.tf", """
            locals { containers = [{ image = var.image, secrets = [for k, v in var.secrets : { name = k, valueFrom = v }] }] }
            resource "aws_ecs_task_definition" "this" { container_definitions = jsonencode(local.containers) }
            resource "aws_ecs_service" "this" {
              name            = var.name
              task_definition = aws_ecs_task_definition.this.arn
            }
            output "name" { value = aws_ecs_service.this.name }
            """);

        DeploymentFacts facts = scan();

        assertThat(facts.containers()).extracting(Component::name, container -> container.metadata().get(DeploymentFacts.PLATFORM))
            .containsExactlyInAnyOrder(tuple("orders PostgreSQL", null), tuple("orders", "Amazon ECS"), tuple("web", "Amazon ECS"));
        assertThat(relationships(facts)).containsExactlyInAnyOrder("orders → orders PostgreSQL", "web → orders");
    }

    @Test
    void scan_withFunctions_findsCodeQueuesAndPublicAccess() throws IOException {
        createFile("functions/mail/index.js", "exports.handler = () => {}");
        createFile("main.tf", """
            data "archive_file" "mail" { source_dir = "${path.module}/functions/mail" }
            resource "aws_lambda_function" "mail" {
              function_name = "mail"
              filename      = data.archive_file.mail.output_path
            }
            resource "aws_sqs_queue" "mails" { name = "mails-queue" }
            resource "aws_lambda_event_source_mapping" "mail" {
              event_source_arn = aws_sqs_queue.mails.arn
              function_name    = aws_lambda_function.mail.arn
            }
            resource "google_cloud_run_service" "web" { name = "web" }
            resource "google_cloud_run_service" "jobs" { name = "jobs" }
            resource "google_cloud_run_service_iam_member" "all" {
              service = google_cloud_run_service.web.name
              member  = "allUsers"
            }
            resource "azurerm_container_app" "shop" {
              name = "shop"
              ingress { external_enabled = true }
            }
            resource "aws_apprunner_service" "inside" {
              service_name = "inside"
              network_configuration { ingress_configuration { is_publicly_accessible = false } }
            }
            """);

        DeploymentFacts facts = scan();

        assertThat(relationships(facts)).containsExactly("mail → mails-queue");
        assertThat(facts.containers()).filteredOn(container -> container.name().equals("mail")).extracting(Component::repository)
            .containsExactly("functions/mail");
        assertThat(publicContainers(facts)).containsExactlyInAnyOrder("web", "shop");
    }

    @Test
    void scan_withLoadBalancers_onlyOpenOnesArePublic() throws IOException {
        String service = """
            resource "aws_lb" "gate" { internal = %s }
            resource "aws_lb_target_group" "gate" { port = 80 }
            resource "aws_ecs_service" "app" {
              name = "%s"
              load_balancer { target_group_arn = aws_lb_target_group.gate.arn }
            }
            """;
        createFile("open/main.tf", service.formatted("false", "web"));
        createFile("closed/main.tf", service.formatted("true", "admin"));

        assertThat(publicContainers(scan())).containsExactly("web");
    }

    @Test
    void scan_withInvalidAndIgnoredFiles_warnsAndGoesOn() throws IOException {
        createFile("broken.tf", "resource \"aws_sqs_queue\" {{");
        createFile("good.tf", "resource \"aws_sqs_queue\" \"orders\" {}\nmodule \"self\" { source = \"./\" }");
        createFile("examples/demo/main.tf", "resource \"aws_sqs_queue\" \"demo\" {}");

        ScanResult result = scanner.scan(context);

        assertThat(result.warnings()).containsExactly("broken.tf isn't a valid Terraform file");
        assertThat(result.deployment().containers()).extracting(Component::name).containsExactly("orders Amazon SQS");
    }
}
