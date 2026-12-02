# Branch: feature/core-architecture

This is the first branch. It builds the technical foundation that all subsequent branches
depend on. No business logic runs here: the goal is a working infrastructure - Spring Batch
wired to PostgreSQL, Flyway migrations applied, the HTTP envelope in place, Docker and CI
configured. Any later branch that adds a step or an endpoint builds on exactly what this
branch delivers.

---

## What you will learn

- How Spring Batch's `JobRepository` connects to PostgreSQL, and why the connection must be
  made explicit rather than left to auto-configuration
- How to manage two separate database schemas (business and Batch metadata) in a single
  PostgreSQL instance via Flyway
- How `spring.batch.job.enabled=false` prevents accidental job launches at startup
- How to build a consistent HTTP response envelope with `ApiResponse<T>`
- How to centralise error handling with `@RestControllerAdvice`
- How to wire Docker Compose and GitHub Actions CI

---

## Why extend JdbcDefaultBatchConfiguration?

Spring Boot's `spring-boot-starter-batch` auto-configures a `JobRepository` automatically.
By default it tries to find a `DataSource` bean, but if none is explicitly provided to
`JdbcDefaultBatchConfiguration`, it falls back to an in-memory store. An in-memory
`JobRepository` loses all job history on restart: every execution looks like the first,
restart semantics are broken, and the `BATCH_JOB_EXECUTION` tables simply do not exist.

The solution is `BatchConfig extends JdbcDefaultBatchConfiguration`:

```java
@Configuration
public class BatchConfig extends JdbcDefaultBatchConfiguration {

    private final DataSource dataSource;

    public BatchConfig(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    @Override
    protected DataSource getDataSource() { return dataSource; }

    @Override
    protected PlatformTransactionManager getTransactionManager() {
        return new JdbcTransactionManager(dataSource);
    }
}
```

This pins both the `JobRepository` (for metadata reads/writes) and the
`PlatformTransactionManager` (for step transactions) to the same PostgreSQL `DataSource`
that hosts the business schema. Both schemas now live in one database, one connection pool,
one transaction boundary.

---

## Two Flyway migration scripts

**V1 - Business schema**: creates `employees`, `timesheet_entries`, `payroll_runs`,
`payslips`, and `rejected_timesheet_entries`, plus a fixed seed set of five employees.
This seed data is inserted by Flyway rather than a `DataSeeder` bean because this tutorial
does not build employee-management CRUD - the employee list is a fixed input.

**V2 - Spring Batch metadata schema**: the official PostgreSQL DDL provided by Spring Batch.
Running this via Flyway means the metadata tables are version-controlled and created on the
first startup like any other migration, rather than being created by some implicit
auto-configuration that may not behave consistently across environments.

> **Why not `spring.batch.initialize-schema=always`?** This property tells Spring Batch to
> run its own embedded SQL script on startup. Using Flyway instead keeps all schema changes
> in one versioned, ordered history, visible in `git log`, and subject to the same review
> process as business migrations. It also prevents silent schema re-initialization if the
> property is accidentally left on in production.

---

## spring.batch.job.enabled=false

By default, Spring Batch launches all `Job` beans automatically at application startup.
This would mean a payroll run fires every time the application restarts - including on the
first boot, when there is no data and no intent to run anything. Setting
`spring.batch.job.enabled=false` in `application.yml` disables this behavior. Jobs are
always triggered explicitly: via the REST API or the `@Scheduled` cron trigger added in
`feature/export-and-scheduling`.

---

## ApiResponse and GlobalExceptionHandler

`ApiResponse<T>` is a Java record with four fields: `success`, `message`, `data`, and
`timestamp`. Every response from every controller, success or error, is wrapped in it. This
creates a consistent contract: callers always receive a JSON object with the same shape,
regardless of whether the request succeeded.

`GlobalExceptionHandler` (`@RestControllerAdvice`) maps each exception type to an HTTP
status and an `ApiResponse<ErrorResponse>`. Without it, unhandled exceptions would leak
Spring's default error format, which mixes framework internals with the response body.

---

## Docker and CI

`docker-compose.yml` starts a PostgreSQL 16 container with a health check, and the
application container that depends on it. Database credentials are read from environment
variables via `${VAR:-default}` syntax. `.env.example` is a committed template; `.env` is
gitignored and contains the actual local values.

`.github/workflows/ci.yml` runs `mvn verify` on every push and pull request, using
Testcontainers to spin up a PostgreSQL container for tests. `.github/workflows/pr-checks.yml`
validates every commit message in the PR range against the Conventional Commits pattern.

---

## Key files

| File | Purpose |
|---|---|
| `src/main/java/.../config/BatchConfig.java` | Pins JobRepository + TM to PostgreSQL |
| `src/main/java/.../dto/common/ApiResponse.java` | Response envelope record |
| `src/main/java/.../exception/GlobalExceptionHandler.java` | Centralised error handling |
| `src/main/resources/application.yml` | `spring.batch.job.enabled=false` |
| `src/main/resources/db/migration/V1__init_schema.sql` | Business schema + employee seed |
| `src/main/resources/db/migration/V2__init_spring_batch_metadata.sql` | Batch metadata schema |
| `docker-compose.yml` | Local development stack |
| `.env.example` | Environment variable template |
| `.github/workflows/ci.yml` | GitHub Actions CI pipeline |
