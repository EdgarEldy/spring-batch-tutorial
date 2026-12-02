# Conventions

This document covers the coding conventions, commit rules, and project workflow conventions
used throughout the tutorial.

---

## Conventional Commits

All commits follow the Conventional Commits format, enforced by CI on every Pull Request:

```
<type>(<scope>): <short summary>

<body explaining the why, not the what>

<footer - refs, breaking changes>
```

**Types:**

| Type | When |
|---|---|
| `feat` | New feature or file |
| `fix` | Bug fix |
| `refactor` | Code change that is neither a fix nor a feature |
| `test` | Adding or updating tests |
| `docs` | Documentation only |
| `chore` | Tooling, config, deps |
| `ci` | CI pipeline changes |
| `style` | Formatting, no logic change |
| `perf` | Performance improvement |

---

## Atomic commit rule

**One commit per file added or modified.** Never group unrelated files in a single commit.

Good:
```
feat(timesheet-import): add TimesheetItemProcessor

Validates hours_worked (> 0 and <= 24) and resolves the employee from the
CSV email column, throwing InvalidTimesheetRowException on any failure so
the importTimesheets step's skip mechanism handles the rejection rather than
aborting the entire import.
```

Bad:
```
feat: add timesheet import feature with entity, reader, processor and writer
```

The body of a commit explains the *why*: a hidden constraint, a design decision, an
alternative that was rejected, a bug that would exist without this commit. It does not
describe what the code already says clearly through its names.

---

## Javadoc on every class

Every Java class (config, entities, DTOs, controllers, services, repositories, steps, jobs,
exceptions) carries a class-level Javadoc block:

```java
/**
 * <One or two sentences describing what THIS class does specifically.>
 * <p>
 * Created by Edgar Muhamyangabo on <M/D/YY>
 * Author : Edgar Muhamyangabo
 * Date : <M/D/YY>
 * Project : spring-batch-tutorial
 */
```

The description must be specific to this class, not a paraphrase of its name. Date format
is `M/D/YY` with no leading zero.

Method and line comments are added only where the code alone is not enough to understand
the reason: a hidden constraint, a surprising behavior, a workaround. Not to paraphrase a
method name that is already clear.

---

## Contract/implementation pattern for services

Every business operation is declared in an interface (`PayrollRunService`) and implemented
in a separate class (`PayrollRunServiceImpl`) under `service/impl/`. Controllers and tests
inject the interface, never the implementation class. `@Transactional` and `@Service` are
placed on the implementation.

---

## .env / .env.example pattern

Sensitive values (database credentials) are never hardcoded. `application-dev.yml` reads
them from environment variables with fallbacks:

```yaml
spring:
  datasource:
    url: ${DB_URL:jdbc:postgresql://localhost:5432/spring_batch_db}
    username: ${DB_USERNAME:spring_batch_db}
    password: ${DB_PASSWORD:123456}
```

`.env.example` is committed to the repository as a template documenting required variables
without containing real credentials. `.env` is gitignored and contains the actual local
values. `docker-compose.yml` reads `.env` automatically and passes its values to both the
PostgreSQL container (`POSTGRES_*`) and the application container (`DB_*`).

---

## git-flow branching model

This repository follows git-flow:

| Branch | Purpose |
|---|---|
| `master` | Production history. Every commit is a tagged release. |
| `develop` | Integration branch. Always reflects the latest delivered features. |
| `feature/*` | One unit of work from the specification. |
| `release/*` | Stabilization before tagging. |
| `hotfix/*` | Urgent fix against a released version. |

No commit is ever made directly on `master` or `develop`. Every feature branch ends with a
Pull Request targeting `develop`. Merges use `--merge` (not squash) to preserve the
atomic per-file commit history in `develop`.

---

## Spring Batch naming convention

Every `Job` and `Step` has a unique, explicit name that reflects what it does:
`monthlyPayrollJob`, `importTimesheets`, `aggregateHoursPerEmployee`, `calculatePayslips`,
`exportPayrollSummary`. Generic names like `step1` or `processingStep` are never used.

Every job execution receives `JobParameters` that make it unique: `payrollRunId` and
`period`. This prevents instance collisions in the `JobRepository` when the same job is
launched multiple times for different periods.
