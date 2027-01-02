---
id: adr-032-infrastructure-as-code
title: "ADR-032: Read Infrastructure as Code"
description: Terraform with its own grammar, rendered Helm charts, and the order of the scanners that are missing
tags:
  - adr
  - scanner
  - deployment
---

# ADR-032: Read Infrastructure as Code

| Property | Value |
|----------|-------|
| **Status** | Accepted |
| **Date** | 2027-01-02 |
| **Deciders** | Development Team |
| **Technical Story** | Databases, queues and services that are only in Terraform or Helm were not in the result |

---

## Context

Many systems have no Docker Compose file. What runs is then described in Terraform, Helm, Bicep or a program that uses Pulumi or the AWS CDK. Without
these files, a scan shows the code but not the databases and queues around it.

---

## Decision

- `TerraformScanner` reads Terraform and OpenTofu for AWS, Azure and Google Cloud. An ANTLR grammar in this project parses the files and keeps the
  references between resources, because a reference is what connects a service to its database.
- The scanner reports the same facts as the Kubernetes and Docker Compose scanners, so a database from Terraform and a service from code meet in the
  same diagram.
- Helm charts are not parsed here. A template is only YAML after Helm has filled it in. Run `helm template` first, and DocArchitect reads the result
  as Kubernetes files.
- The next scanners, in order of how often they hide what runs: **Bicep and ARM**, **CloudFormation and SAM**, **AWS CDK**, **Pulumi**. Bicep gets a
  grammar, and CloudFormation is YAML or JSON. CDK and Pulumi are programs, so their output is read (`cdk synth`, `pulumi preview --json`) and not their code.
- Files that no scanner reads are named on the front page.

---

## Consequences

### Positive

- Systems in the cloud show their databases, queues and functions, and who uses them.
- The order of the missing scanners is known, and a contributor can take the next one.

### Negative

- The grammar has to follow changes in the Terraform language.
- Values that are only known when Terraform runs are missing, and so are modules that aren't in the project.
- Access rules are not read, so the result doesn't say what is open to the internet.
- Helm has to be run by someone else before the scan.

---

## Alternatives Considered

- **An existing HCL library for Java**: It resolves references away, and brings more dependencies.
- **The output of `terraform plan`**: It is complete, but needs access to the cloud account.
- **Running Helm in DocArchitect**: It would put another program in the image, and run templates from the scanned project.

---

## References

- [ADR-029: Deployment model](029-deployment-model.md)
- [ADR-030: Routes and blind spots](030-routes-and-blind-spots.md)
- [Scanner reference](../scanners.md#terraform)
