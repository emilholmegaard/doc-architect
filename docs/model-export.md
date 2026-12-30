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
| `messageFlows` | `publisherComponentId`, `subscriberComponentId`, `topic`, `messageType`, `schema`, `broker` |
| `dataEntities` | `componentId`, `name`, `type`, `fields`, `primaryKey`, `description` |

Component references hold the `id` of a component. If no scanner found that component, they hold the class or project name instead.

A `broker` of `rest-event` or `restful-crud` marks a flow derived from REST endpoints.

## OpenAPI

Enable the export in `docarchitect.yaml`:

```yaml
output:
  openapi:
    enabled: true
    path: api/openapi.yaml   # use a .json name for JSON
```

The file is a valid OpenAPI 3.0 document with the REST endpoints that scanners found. It has these limits:

- Request and response types are only named. Scanners don't read their fields.
- If several services have an endpoint with the same method and path, only the first one is included, because OpenAPI doesn't allow duplicates. The API catalog lists all of them.
- Paths are as declared in the code. A prefix added elsewhere, such as in a gateway or a FastAPI router include, is missing.
