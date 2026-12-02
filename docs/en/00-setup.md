# Installation and first run

This guide walks you through cloning, configuring, and starting the project from scratch.
You will have a running payroll API, a PostgreSQL database with both the business schema and
the Spring Batch metadata schema, and a working Docker stack in a few minutes.

---

## Prerequisites

Install each tool below before continuing. Java version matters: Spring Boot 4.1.x requires
Java 17 and will not start on Java 8 or Java 21 without explicit configuration.

| Tool | Version | How to verify |
|---|---|---|
| Java | 17 (LTS) | `java -version` |
| Maven | via `./mvnw` wrapper (no install needed) | `./mvnw -v` |
| Docker | 24+ | `docker -v` |
| Docker Compose | 2.x (bundled with Docker Desktop) | `docker compose version` |
| Git | any recent | `git --version` |

> **Why Docker?** The application needs PostgreSQL 16 for both the business data and the
> Spring Batch metadata tables (`BATCH_JOB_EXECUTION`, `BATCH_STEP_EXECUTION`, ...).
> Docker Compose starts the database and the application together with a single command,
> without installing PostgreSQL locally.

---

## Option A - Full stack via Docker Compose (recommended)

This option builds and starts the Spring Boot application and PostgreSQL together.

```bash
git clone https://github.com/EdgarEldy/spring-batch-tutorial.git
cd spring-batch-tutorial
cp .env.example .env          # review and adjust values if needed
docker compose up --build
```

Docker Compose starts two containers:

| Container | Role | Port |
|---|---|---|
| `app` | Spring Boot application | 8080 |
| `db` | PostgreSQL 16 | 5432 |

The application is ready when you see a line like
`Started SpringBatchTutorialApplication in X seconds` in the Docker logs.
Open `http://localhost:8080/swagger-ui/index.html` to confirm.

---

## Option B - Local Maven run (dev profile)

Use this option when you want to iterate on code quickly without rebuilding Docker images.

**Step 1 - Start PostgreSQL:**

```bash
docker compose up db
```

**Step 2 - Run the application:**

```bash
# Linux / macOS
JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 ./mvnw spring-boot:run \
  -Dspring-boot.run.profiles=dev

# Windows (PowerShell)
$env:JAVA_HOME="C:\Program Files\Java\jdk-17"; ./mvnw spring-boot:run `
  -Dspring-boot.run.profiles=dev
```

> **Why specify JAVA_HOME?** If your system default is Java 21 or Java 8, the Maven wrapper
> will pick that up instead. Setting `JAVA_HOME` explicitly pins the build to Java 17.

The `dev` profile activates `application-dev.yml`, which reads database connection details
from environment variables (`DB_URL`, `DB_USERNAME`, `DB_PASSWORD`) with fallback defaults
that match the local `.env` file.

---

## Triggering a payroll run

No job starts automatically at boot (`spring.batch.job.enabled=false`). Jobs are always
triggered explicitly via the REST API or the monthly scheduler.

```bash
# Create a payroll run for January 2026 and launch monthlyPayrollJob
curl -X POST http://localhost:8080/api/v1/payroll/runs \
  -H "Content-Type: application/json" \
  -d '{"periodMonth": 1, "periodYear": 2026}'

# Check the run status (replace {id} with the returned payrollRunId)
curl http://localhost:8080/api/v1/payroll/runs/{id}
```

Swagger UI at `http://localhost:8080/swagger-ui/index.html` lets you try every endpoint
without an external client.

---

## Stopping services

```bash
# Stop containers (data is kept)
docker compose down

# Stop containers and delete all data volumes (fresh start next time)
docker compose down -v
```

---

## Troubleshooting

**Port 8080 already in use.**
Find and stop the process occupying port 8080, or change `server.port` in
`src/main/resources/application.yml`.

**Testcontainers fails with "Could not find a valid Docker environment".**
Testcontainers probes `/var/run/docker.sock` by default. If your Docker context is
`desktop-linux`, re-run Maven with the socket path set explicitly:

```bash
DOCKER_HOST=unix:///home/youruser/.docker/desktop/docker.sock ./mvnw verify
```

**Flyway migration error on startup.**
If you have changed migration files that were already applied, Flyway will refuse to start.
Run `docker compose down -v` to wipe the volume, or drop and recreate the database manually.

**password authentication failed for user "spring_batch_db".**
The dev profile reads `DB_PASSWORD` from the environment with the fallback `123456`.
Make sure your `.env` file sets `DB_PASSWORD=123456` and that the PostgreSQL role was
created with the same password.
