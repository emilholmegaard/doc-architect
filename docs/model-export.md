---
id: model-export
title: Model and OpenAPI Export
description: Structure of model.json and limits of the OpenAPI export
tags:
  - export
  - json
  - openapi
---

# Model and OpenAPI Export

## model.json

`doc-architect scan` writes the architecture model to `model.json` in the output directory.
`generate` and `diff` read this file, and other tools can use it too.

Lists are sorted and paths are relative to the project, so unchanged code gives an identical file.
Fields without a value are left out.

| Field | Content |
|-------|---------|
| `projectName`, `projectVersion` | From `project` in `docarchitect.yaml`, or the directory name and `1.0.0` |
| `repositories` | Names of the scanned directories |
| `components` | `id`, `name`, `type`, `description`, `technology`, `repository`, `metadata` |
| `dependencies` | `sourceComponentId`, `groupId`, `artifactId`, `version`, `scope`, `direct` |
| `relationships` | `sourceId`, `targetId`, `type`, `description`, `technology` |
| `apiEndpoints` | `componentId`, `type`, `path`, `method`, `description`, `requestSchema`, `responseSchema`, `authentication` |
| `messageFlows` | `publisherComponentId`, `subscriberComponentId`, `topic`, `messageType`, `schema`, `broker`, `publishedIn`, `subscribedIn`: the last two have a `service` and a `file` |
| `dataEntities` | `componentId`, `name`, `type`, `fields`, `primaryKey`, `description` |
| `apiSchemas` | `name`, `sourceFile`, `fields`, `values`: types that REST endpoints and messages carry, and the types of their fields |

Component references hold the `id` of a component. If no scanner found that component, they hold the class or project name instead.

A `topic` such as `${name}` is only known when the system runs. [Events Between Services](event-map.md) explains how flows are matched.

A `broker` of `rest-event` or `restful-crud` marks a flow derived from REST endpoints.

## OpenAPI

Enable the export in `docarchitect.yaml`:

```yaml
output:
  openapi:
    enabled: true
    path: api/openapi.yaml   # use a .json name for JSON
```

Types become schemas in `components/schemas`:

```yaml
Order:
  type: object
  properties:
    lines:
      type: array
      items:
        $ref: "#/components/schemas/Line"
    note:
      type: string
      nullable: true
  required:
  - lines
```

If several services have a type with the same name, the name of the directory that separates them is added, such as `Account_statistics-service`.
Set `title`, `version` and `description` under `output.openapi` to replace the project's name and version.

The file is a valid OpenAPI 3.0 document with the REST endpoints that scanners found. It has these limits:

- Fields are read for Java, C# and Python (Pydantic, SQLModel and dataclasses). Other types only have a name, in `title`.
- The response is always `default`, because status codes aren't read.
- Java fields are optional unless they are primitive or have a constraint such as `@NotNull`.
- C# enums are described by their names only. ASP.NET Core writes them as numbers or names, depending on its settings.
- If several services have an endpoint with the same method and path, only the first one is included, because OpenAPI doesn't allow duplicates. The API catalog lists all of them.
- Paths are as declared in the code. A prefix added elsewhere, such as in a gateway or a FastAPI `include_router`, is missing. A prefix in `APIRouter(prefix=...)` is included.
