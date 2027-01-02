# Benchmark

Compares doc-architect with what is known about twelve open source systems in different languages. Two of them are spread over several repositories.

- `systems.txt`: repositories and the commit that the known answers are for
- `truth.json`: known connections, and the number of endpoints and tables
- `score.py`: compares models with the known answers

The answers come from the settings and code of the systems themselves: Compose files, manifests, `schema.rb`, `schema.prisma`, `schema.rs`, routers and
controllers. Monitoring, test and helper containers don't count (`ignore`).

## Run it

Clone the repositories into one directory for each system. Use the names in `truth.json`: the nine `microservices-demo/*` repositories go into `sock/`,
and the three `getsentry/*` repositories into `sentry/`. Scan each one, with the results in another directory:

```bash
docker run --rm -v "$PWD/systems/otel:/workspace:ro" -v "$PWD/results/otel:/out" ghcr.io/emilholmegaard/doc-architect:latest scan /workspace -o /out
```

```bash
python3 benchmark/score.py results -v
```

`-v` lists the missing and wrong connections. Endpoints and tables are only counted, so a wrong name doesn't show.

The gaps that are left: the edge router of Sock Shop has its settings in an image, and its order service gets two addresses in a request. BookStack creates
its tables in PHP, and only the ones with a model are found.
