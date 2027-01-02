package com.docarchitect.core.scanner.impl.deployment;

import com.docarchitect.core.scanner.impl.deployment.HclFile.Block;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests for {@link HclFile}.
 */
class HclFileTest {

    @Test
    void parse_withNestedBlocksAndObjects_readsThem() {
        Block block = HclFile.parse("""
            # comment with { and "
            resource "aws_lambda_function" "orders" {
              function_name = "orders" // why
              memory_size   = 128
              environment {
                variables = {
                  QUEUE    = aws_sqs_queue.orders.url
                  "TABLE"  = "x-${aws_dynamodb_table.orders[0].name}", MODE : true
                }
              }
              layers = [
                aws_lambda_layer.a.arn, /* and */
                "b"
              ]
            }
            """).getFirst();

        assertThat(block.type()).isEqualTo("resource");
        assertThat(block.labels()).containsExactly("aws_lambda_function", "orders");
        assertThat(block.label(5)).isEmpty();
        assertThat(block.line()).isEqualTo(2);
        assertThat(block.attributes().get("function_name").isString()).isTrue();
        assertThat(block.attributes().get("memory_size").text()).isEqualTo("128");
        assertThat(block.attributes().get("layers").items()).extracting(HclFile.Expression::text).containsExactly("aws_lambda_layer.a.arn", "b");
        assertThat(block.find("variables").entries()).containsOnlyKeys("QUEUE", "TABLE", "MODE");
        assertThat(block.find("TABLE").references()).containsExactly("aws_dynamodb_table.orders.name");
        assertThat(block.find("missing")).isNull();
    }

    @Test
    void parse_withHeredocs_keepsLinesAndReferences() {
        var blocks = HclFile.parse("""
            resource "a" "first" {
              policy = <<-EOF
                { "Resource": "${aws_sqs_queue.orders.arn}", "other": "not.a.reference" }
              EOF
            }
            resource "b" "second" {}
            """);

        assertThat(blocks.get(0).attributes().get("policy").references()).containsExactly("aws_sqs_queue.orders.arn");
        assertThat(blocks.get(0).attributes().get("policy").text()).contains("\"Resource\"");
        assertThat(blocks.get(1).line()).isEqualTo(6);
    }

    @Test
    void parse_withFunctionsAndConditions_findsWhatTheyUse() {
        Block block = HclFile.parse("""
            locals {
              list  = [for k, v in var.services : upper(v) if v != "a.b.c"]
              pick  = var.big ? module.db["x"].endpoint : "${lower("${local.name}-y")}"
              sum   = jsonencode({ host = aws_db_instance.main.address })
            }
            """).getFirst();

        assertThat(block.attributes().get("list").references()).containsExactly("var.services");
        assertThat(block.attributes().get("pick").references()).containsExactly("var.big", "module.db.endpoint", "local.name");
        assertThat(block.find("host").references()).containsExactly("aws_db_instance.main.address");
    }

    @Test
    void parse_withInvalidFile_saysWhere() {
        assertThatThrownBy(() -> HclFile.parse("resource \"a\" \"b\" {\n")).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("line 2");
    }
}
