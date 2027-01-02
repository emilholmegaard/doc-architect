---
id: adr-036-data-model-in-depth
title: "ADR-036: Read the Data Model in Depth"
description: The newest schema first, with keys, indexes, nested documents and likely references
tags:
  - adr
  - data-model
  - scanner
---

# ADR-036: Read the Data Model in Depth

| Property | Value |
|----------|-------|
| **Status** | Accepted |
| **Date** | 2027-01-02 |
| **Deciders** | Development Team |
| **Technical Story** | Tables were found, but not enough to judge whether the data model is good to build on |

---

## Context

A table had a name, columns and some relations. Keys, unique columns and documents inside documents were missing. Many ORMs and database libraries weren't
read, so a system that uses one of them seemed to have no data.

---

## Decision

- `DataEntity` has indexes, nested fields and the file that it comes from.
- A file with the current schema wins over migrations: a snapshot of Entity Framework, `schema.rb`, Prisma or Diesel. Migrations are otherwise applied in order.
- Scanners were added for Mongoose, Sequelize, Knex, Alembic, Ent, PyMongo, collections in C# and other Python models.
- Two tables with the same name in different services stay apart. Each has its own file.
- Columns that only look like a reference are not relations in the model. A tool that shows them has to say that they are likely.

---

## Consequences

### Positive

- A reader can see what protects the data, and what doesn't.
- Services that use the same table name don't get mixed up.

### Negative

- What the database has, but the code doesn't say, is still missing.
- Collections without a schema only have the fields that the code names.

---

## Alternatives Considered

- **Connecting to the database**: Exact, but it needs access to production, and DocArchitect only reads code.
- **Merging by name only**: It hid the difference between two services with the same table.

---

## References

- [ADR-031: Measure the result](031-measure-with-open-source-systems.md)
- [Scanner reference](../scanners.md)
