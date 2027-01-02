# Pricer backend

[![CI](https://github.com/AntoanYosifov/pricer-backend/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/AntoanYosifov/pricer-backend/actions/workflows/ci.yml)

**Is now a good time to buy this, and where?**

Pricer records the price of everyday groceries in Austrian supermarkets, every day. Its goal is to show where a product is cheapest right now, compared per kilo, litre or piece, and whether today's price is good compared with its own history.

A shelf tag can say "-30%". If the product cost about the same for most of the last 90 days, the real saving is close to zero. You can only see that if someone kept the old prices, so that is what this project does first.

This repository is the Spring Boot backend. The Angular frontend will live in its own repository.

## Status

| Part | State |
|---|---|
| Database schema, product list (50 staples, 23 branded products) | Done |
| Daily SPAR price run with an archive of raw responses | Running since 15 December 2026 |
| Alerts when a daily run fails or never starts | Running since 19 December 2026 |
| National price trend from Statistik Austria | Monthly import and API |
| Price badge from the tracked history | Done |
| REST API | Product list with search and pages, product details with price history, national price trend |
| Price per kilo, litre or piece | Planned |
| Frontend | Planned |
| BILLA as the second retailer | Planned |

Recording came first because history can't be collected later: a day that isn't recorded is soon gone for good.

## How a price gets in

```mermaid
flowchart LR
    S["Daily schedule<br/>06:30 Vienna"] --> R["Price run"]
    R -->|"one request per product"| P["SPAR"]
    P --> A["Save the raw response<br/>to disk"]
    A --> X["Parse"]
    X --> D[("PostgreSQL")]
    R -.->|"start / success / fail"| H["Outside monitor"]
```

1. The run asks for one product at a time, with a pause between requests. It stops early if the source signals that the request limit is near.
2. Every price response is saved **before** it is parsed. If the parser has a bug, the prices can be rebuilt from the saved files.
3. Each product gets one row per day. Running the job again updates that row and never creates a duplicate.
4. If one product fails, it is skipped and counted, and the rest continue.
5. The run records its own result, then reports it to a monitor outside this machine.

## Design decisions

- **A missing price is not a zero.** A product without a price is stored as `UNAVAILABLE`, and it can't overwrite a price already recorded that day.
- **Store facts, compute opinions.** The database keeps what the shop reported, with a separate column for each kind of promotion. Whether a price is *good* will be calculated from that, so the rules can change without touching the history.
- **The alarm lives outside the app.** The likeliest failure is a run that never starts, and a sleeping machine can't report that. So a missing signal raises the alarm.
- **The success signal goes out only after the prices are committed.** An HTTP call can't be rolled back.
- **The database guarantees one price per day.** Prices are written with PostgreSQL's `INSERT … ON CONFLICT`, backed by a unique constraint on product, outlet and day.
- **Tests use the real database engine.** Database tests run on PostgreSQL in Testcontainers. The HTTP clients are tested against WireMock, including timeouts and broken responses.

## Tech stack

Java 21 · Spring Boot 4 · PostgreSQL 17 · Flyway · Spring Data JPA and JDBC · Gradle · JUnit, Testcontainers, WireMock · GitHub Actions, CodeQL, gitleaks

## Run it locally

You need Java 21 and Docker.

```bash
git clone https://github.com/AntoanYosifov/pricer-backend.git
cd pricer-backend

# 1. Start PostgreSQL on port 5433
cp docker/.env.example docker/.env
docker compose -f docker/compose.yaml up -d

# 2. Start the app with the same credentials as in docker/.env
DB_USERNAME=example_user DB_PASSWORD=example_password ./gradlew bootRun
```

The app creates the schema, loads the product list and answers at <http://localhost:8080/actuator/health>.

**A fresh clone never contacts a shop.** The price run is off by default, and the source address is not in the repository.

| Variable | Default | Purpose |
|---|---|---|
| `DB_USERNAME`, `DB_PASSWORD` | `username`, `password` | Database login |
| `PRICER_SPAR_INGESTION_ENABLED` | `false` | Turns the daily price run on |
| `PRICER_SPAR_INGESTION_CRON` | `0 30 6 * * *` | When it runs, in Vienna time |
| `SPAR_PRICE_URL` | empty | Address of the price source |
| `PRICER_PRICE_INDEX_ENABLED` | `false` | Imports the national food price index from Statistik Austria. Looks for the previous month once a day until it is published and stored |
| `PRICER_HEARTBEAT_URL` | empty | Ping URL of the outside monitor; empty means no pings |
| `PRICER_ARCHIVE_DIR` | `var/raw` | Where raw responses are saved |

### Run it with invented prices

The `dev` profile fills a separate `pricer_dev` database with 90 days of invented prices, covering every badge state without waiting for real history, and an invented national trend. It never contacts a shop.

```bash
# Once: create the database
docker compose -f docker/compose.yaml exec postgres sh -c 'createdb -U "$POSTGRES_USER" pricer_dev'

SPRING_PROFILES_ACTIVE=dev DB_USERNAME=example_user DB_PASSWORD=example_password ./gradlew bootRun
```

Each start replaces the invented history with one that ends today. The app answers on port 8081, so it can run next to the real one, and it refuses to start on a database with any other name.

### Try the API

```bash
curl "http://localhost:8081/api/products?search=milch&page=0&size=20"
```

It returns one page of products, each with its latest price per store and the badge for that price. A price older than three days is still shown with its date, but gets no judgment. A promotion price is judged only on the day it was seen, because the promotion may have ended since.

| Parameter | Default | Meaning |
|---|---|---|
| `search` | none | Words that must all appear in the name, slug or category, in any order. Upper and lower case are the same, and so are `ä` and `ae` |
| `category` | none | The exact slug of one category |
| `page` | `0` | Page number, starting at 0 |
| `size` | `20` | Products per page, at most 100 |

`totalProducts` and `totalPages` count everything that matches. An impossible page or size answers `400`.

```bash
curl http://localhost:8081/api/products/butter
```

It returns one product, with the same fields plus the last 90 days of prices per store, oldest first. A `null` price means the product was unavailable that day. A day that was never recorded is left out, so a gap stays visible.

```bash
curl http://localhost:8081/api/products/butter/national-trend
```

It returns how prices of the product's official food group developed in Austria: up to 61 months, oldest first, and the change of the newest month against the same month a year earlier. The index is relative, with the average of `baseYear` as 100, so it is not a price in euros. The newest month is provisional and can change with the next import. A product without a trend answers with empty months. `source` holds the attribution to show next to the data, with the licence and its link.

### Tests

```bash
./gradlew build
```

Docker must be running, because the tests start their own PostgreSQL.

### Before you commit

```bash
git config core.hooksPath .githooks
```

This turns on a secret scan for every commit. It needs [gitleaks](https://github.com/gitleaks/gitleaks).

## Code layout

The code in `com.antdevrealm.pricer_backend` is grouped by what it does:

| Package | Contents |
|---|---|
| `catalog` | Retailers, outlets, categories and products, plus the loader for [`products.yaml`](src/main/resources/seed/products.yaml) |
| `price` | The recorded prices |
| `badge` | Judges a price against its own history: plain Java, no Spring, no database |
| `trend` | The national food price index from Statistik Austria: source client, parser, store and schedule |
| `ingestion` | The price run: source client, parser, archive, writer, schedule and monitoring |
| `api` | The REST endpoints: combine products, prices, badges and the national trend into one answer |
| `config` | Shared setup, such as the clock |

Dependencies go one way: `ingestion` → `price` → `catalog`. `trend` uses only `catalog`, so the prices and the badge work without it. `api` sits on top and reads from `catalog`, `price`, `badge` and `trend`; nothing depends on it.

## Agentic engineering workflow

This repository is also a hands-on AI engineering project. Features are built in a multi-agent workflow with Claude Code: I own the architecture, and the agents implement, test and review. The agents, skills and guardrails are versioned in [`.claude/`](.claude).

**The agentic loop:** issue → implementation → adversarial tests → AI review → human decision → pull request → CI

- **Agent orchestration.** A main coding agent implements the feature and delegates to specialised subagents, each with its own model, context and tool permissions.
- **Adversarial QA agent.** It writes spec-driven tests from the issue and the project documentation. It can't read the production code, so it tests what was asked for, not what was written.
- **Critic agent.** A read-only reviewer checks feature branches before the pull request opens. Context isolation keeps the review independent: it never sees the coding agent's conversation.
- **Deterministic guardrails.** Hooks block tool calls outside an agent's role, and the agents' database access is read-only. Architecture rules run as tests in every build, each with a message that says how to fix the violation.
- **Reusable agent skills.** Issue drafting, debugging, verification and handling review feedback run as versioned skills. Retrospectives feed improvements back into the set.
- **Human in the loop.** I make the architecture decisions, judge the findings and merge every pull request, once CI has passed the build, the full test suite and a secret scan.

## Data and legal

This is a non-commercial project. It is not affiliated with SPAR, BILLA or any other retailer, and the prices it records may be incomplete or wrong.

The national food price index is open data. Datenquelle: Statistik Austria - [data.statistik.gv.at](https://data.statistik.gv.at), licensed under [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/).

Collected price data is not published here. The only exceptions are a few single responses used as test fixtures. Retailer names belong to their owners.

## License

The code is available under the [MIT License](LICENSE).
