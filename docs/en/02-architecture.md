# Architecture

This document describes the project structure, the technical stack, the database schema,
and the shared infrastructure components that every branch builds on.

---

## Package structure

```
src/main/java/com/edgareldy/springbatchtutorial/
  config/           - Spring configuration beans (BatchConfig, OpenApiConfig, SchedulingConfig)
  entity/           - JPA entities (Employee, TimesheetEntry, PayrollRun, Payslip, ...)
  repository/       - Spring Data JPA repositories
  dto/
    common/         - ApiResponse<T>, PageResponse<T>
    batch/          - JobLaunchResponse, PayrollRunResponse, CreatePayrollRunRequest
    csv/            - TimesheetCsvRow, EmployeeHoursAggregate, PayrollSummaryRow
  service/          - Service interfaces (PayrollRunService, PayrollJobLauncherService)
    impl/           - Service implementations
  controller/       - PayrollController (trigger, status, resume, list)
  batch/
    PayrollJobConfig.java        - assembles all Steps into monthlyPayrollJob + payrollFinalizeJob
    importstep/                  - TimesheetCsvItemReaderConfig, TimesheetItemProcessor, ...
    aggregationstep/             - AggregateHoursTasklet
    decision/                    - AnomalyReviewDecider
    reviewstep/                  - FlagForReviewTasklet
    calculationstep/             - EmployeeHoursItemReader, PayslipItemProcessor, ...
    exportstep/                  - ExportPayrollSummaryTasklet
    partition/                   - EmployeePartitioner
  exception/        - ResourceNotFoundException, BusinessRuleException, GlobalExceptionHandler
```

---

## BatchConfig

`BatchConfig` extends `JdbcDefaultBatchConfiguration` and pins the `JobRepository` and
`PlatformTransactionManager` to the same PostgreSQL `DataSource` that hosts the business
schema. This ensures both schemas (business and `BATCH_JOB_EXECUTION`/`BATCH_STEP_EXECUTION`)
always resolve to one database.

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

Spring Boot's auto-configuration would default to an in-memory `JobRepository` when no
datasource is explicitly configured. Using an in-memory store would silently lose all job
history on restart, which is unacceptable for a payroll system.

---

## Database schema

Flyway manages two migration scripts:

**V1 - Business schema** (5 tables + employee seed data):

```
employees (id, first_name, last_name, email, department, hourly_rate, bank_account)
timesheet_entries (id, employee_id, work_date, hours_worked, source_file, imported_at)
payroll_runs (id, period_month, period_year, status, started_at, completed_at)
payslips (id, payroll_run_id, employee_id, total_hours, gross_pay, deductions, net_pay, generated_at)
rejected_timesheet_entries (id, raw_line, reason, payroll_run_id)
```

**V2 - Spring Batch metadata schema**: the official PostgreSQL schema provided by Spring
Batch (`BATCH_JOB_EXECUTION`, `BATCH_STEP_EXECUTION`, `BATCH_JOB_EXECUTION_PARAMS`, ...).

Hibernate is set to `ddl-auto: validate` in every profile. It validates the schema matches
the entity model on startup but never creates or modifies tables. Flyway is the single
source of truth for schema changes.

---

## ApiResponse envelope

Every response (success and error alike) is wrapped in `ApiResponse<T>`:

```java
public record ApiResponse<T>(
    boolean success,
    String message,
    T data,
    Instant timestamp
) {
    public static <T> ApiResponse<T> success(T data, String message) {
        return new ApiResponse<>(true, message, data, Instant.now());
    }

    public static <T> ApiResponse<T> error(String message) {
        return new ApiResponse<>(false, message, null, Instant.now());
    }
}
```

Paginated list responses use `ApiResponse<PageResponse<T>>` as the envelope, where
`PageResponse` carries `content`, `page`, `size`, `totalElements`, and `totalPages`.
Job-triggering endpoints return `ApiResponse<JobLaunchResponse>` (execution id, initial
status) or `ApiResponse<PayrollRunResponse>` (business-level `PayrollRun` state).

---

## GlobalExceptionHandler

`@RestControllerAdvice` with one `@ExceptionHandler` method per exception type. Every
handler returns `ResponseEntity<ApiResponse<ErrorResponse>>` with `success = false`.

| Exception | HTTP status |
|---|---|
| `ResourceNotFoundException` | 404 |
| `MethodArgumentNotValidException` | 400 (with field-level detail in `fieldErrors`) |
| `BusinessRuleException` | 422 |
| `Exception` (catch-all) | 500 |

`ErrorResponse` carries `timestamp`, `status`, `error`, `message`, `path`, and an optional
`fieldErrors` list.

---

## Two-status model

`PayrollRun.status` (business) and `JobExecution.status` (technical Spring Batch) are
always kept strictly separate. Code never conflates the two, and API responses never expose
raw `JobExecution.status` values directly.

| `PayrollRun.status` | Meaning |
|---|---|
| `STARTED` | Job launched, still processing |
| `AWAITING_REVIEW` | Anomaly detected, run paused for human review |
| `COMPLETED` | Export done successfully |
| `FAILED` | Job failed with a technical error |

`JobExecution.status` reflects the technical outcome (COMPLETED, FAILED, STARTED) and is
only consulted internally, never surfaced to callers as a business state.
