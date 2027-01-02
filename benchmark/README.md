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
its tables in PHP, and 44 of 47 are found.

## Unseen systems

The scanners were improved with the twelve systems above, so that score says little about other systems. `unseen/` has six systems that nothing had been
adjusted to when they were first measured, and compares the names of endpoints, tables, relations and connections instead of counting them.

- `systems.txt`: repositories and commits. Each goes into a directory with the name in `known.json`
- `known.json`: the known answers, written down before the first scan, and corrected once (see below)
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

### After the fixes

The gaps above were then fixed, so **these six systems aren't unseen any more**. The numbers below show that the gaps are closed, and not how well
doc-architect does with a system that it hasn't met. Only new systems can show that.

With the code of this change, 2,929 of 2,939 known facts are found, and 97% of what is reported is right (average over the measurements):

| System | Endpoints | Tables | Relations | Connections |
|---|---|---|---|---|
| Bank of Anthos | 21 of 21 | 3 of 3 | 1 of 1 | 12 of 12 |
| Apollo | 215 of 217 | 34 of 34 | | |
| Woodpecker | 124 of 125 | 19 of 19 | | |
| Monica | 1,017 of 1,019 | 129 of 129 | 271 of 276 | |
| Dispatch | 286 of 286 | 106 of 106 | 230 of 230 | |
| Jellyfin | 405 of 405 | 31 of 31 | 25 of 25 | |

Two things in the measurement changed at the same time:

- The answers for Dispatch missed 31 relations, because `collect.py` only read keys written as text (`ForeignKey("user.id")`) and not
  `ForeignKey(User.id)`. It also read some classes from old migrations. With the corrected answers, the first result is still 55%.
- Connections to external systems such as Google Cloud don't count any more, as in the first benchmark. The answers never had them.
  Of what was reported in the first result, 67% is right when counted this way.

Once a scanner is improved with a system, it is no longer unseen. Add a new one then.
