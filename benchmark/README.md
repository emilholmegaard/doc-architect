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

`-v` lists the missing and wrong connections. Endpoints and tables are only counted, so a wrong name doesn't show. `unseen/` does compare names.

The gaps that are left: the edge router of Sock Shop has its settings in an image, and its order service gets two addresses in a request. BookStack creates
its tables in PHP, and only the ones with a model are found.

## Unseen systems

The scanners were improved with the twelve systems above, so that score says little about other systems. `unseen/` has six systems that nothing was adjusted
to, and compares the names of endpoints, tables, relations and connections instead of counting them.

- `systems.txt`: repositories and commits. Each goes into a directory with the name in `known.json`
- `known.json`: the known answers, written down before the first scan
- `collect.py`: reads the answers from the source without using doc-architect
- `score.py`: compares models with the answers

```bash
python3 benchmark/unseen/score.py results -v
```

The first result, on 2 January 2027 with commit d9478a1: **55% of what is known was found**, and 65% of what was reported is right. Both are averages over
the measurements, so a system with one relation counts as much as one with 276.

| System | Endpoints | Tables | Relations | Connections |
|---|---|---|---|---|
| Bank of Anthos (Python, Java, Kubernetes) | 21 of 21 | 3 of 3 | 0 of 1 | 1 of 12 |
| Apollo (Java, Spring) | 215 of 217 | 34 of 34 | | |
| Woodpecker (Go, Gin, XORM) | 124 of 125 | 18 of 19 | | |
| Monica (PHP, Laravel) | 588 of 1,019 | 106 of 129 | 187 of 276 | |
| Dispatch (Python, FastAPI, SQLAlchemy) | 0 of 286 | 74 of 106 | 75 of 199 | |
| Jellyfin (C#, ASP.NET Core, EF) | 49 of 405 | 0 of 31 | 0 of 25 | |

An endpoint counts when the method and the whole path are right. Most of Dispatch's endpoints are reported, but without the prefix of the router they are in.

Once a scanner is improved with one of these systems, it is no longer unseen. Add a new one then.
