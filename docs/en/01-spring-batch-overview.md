# Spring Batch overview

Spring Batch is a framework for building reliable, restartable batch jobs in Java. It
provides the infrastructure for reading data from a source, transforming it, and writing
the results to a destination, with built-in support for chunk-oriented processing, error
tolerance, job restartability, and execution history stored in a relational database.

---

## Core concepts

### Job

A `Job` is the top-level unit of work. It has a unique name and is composed of one or more
`Step`s executed in a defined order (or conditional flow). `monthlyPayrollJob` is the main
job in this project: it imports timesheets, aggregates hours, calculates payslips, and
exports a summary file.

### Step

A `Step` is one discrete piece of work within a `Job`. Each step has a unique name
(`importTimesheets`, `aggregateHoursPerEmployee`, `calculatePayslips`, ...). Spring Batch
supports two equally idiomatic step implementations:

- **Chunk-oriented step**: `ItemReader` reads items one by one, `ItemProcessor` transforms
  them, and `ItemWriter` writes them in batches (chunks). Used when processing an unknown
  number of items sequentially: CSV import, payslip calculation.
- **Tasklet step**: `Tasklet.execute(...)` is called once and performs a single unit of
  work atomically. Used when the work is not naturally item-by-item: a grouped SQL
  aggregation, a file export.

### JobRepository

The `JobRepository` is Spring Batch's persistence layer. It records every `JobExecution`
and `StepExecution` in the `BATCH_JOB_EXECUTION`, `BATCH_STEP_EXECUTION`, and related
tables. This is what makes jobs restartable: Spring Batch knows exactly which steps
completed and which failed, so a restarted job picks up from where it left off.

### JobParameters

`JobParameters` are key/value pairs passed to a job at launch time. Spring Batch uses them
to identify a unique job instance: launching `monthlyPayrollJob` with
`payrollRunId=1, period=2026-01` creates a different instance from
`payrollRunId=2, period=2026-02`. Every run in this project receives both parameters to
prevent instance collisions in the `JobRepository`.

### ExecutionContext

The `ExecutionContext` is a key/value store attached to a `JobExecution` or
`StepExecution`. Steps use it to pass small metadata between themselves (a boolean flag,
a count) without loading bulk data into memory. `AggregateHoursTasklet` writes a
`hasAnomalies` flag and an anomaly employee count into the step-level
`ExecutionContext` for `AnomalyReviewDecider` to read.

### ItemReader / ItemProcessor / ItemWriter

The three interfaces that make up a chunk-oriented step:

- `ItemReader<T>` returns one item at a time (`null` signals end of input). Spring Batch
  provides `FlatFileItemReader` for CSV files and `JpaPagingItemReader` for database reads.
- `ItemProcessor<I, O>` transforms or validates one item. Returning `null` signals that
  the item should be filtered out (not written).
- `ItemWriter<T>` receives a chunk (a list of processed items) and writes them all at once.

### Tasklet

`Tasklet.execute(StepContribution, ChunkContext)` is called repeatedly until it returns
`RepeatStatus.FINISHED`. For a single-shot operation (one SQL query, one file write) this
always returns `FINISHED` on the first call.

### JobExecutionDecider

`JobExecutionDecider.decide(JobExecution, StepExecution)` returns a `FlowExecutionStatus`
string that the job flow uses to choose which step to run next. It is the idiomatic way to
introduce conditional routing between steps without failing the job on a business exception.

---

## Spring Batch version history

Spring Batch was originally developed by Accenture and SpringSource (now VMware/Broadcom)
and open-sourced in 2007. It has evolved significantly over five major versions.

**Spring Batch 1.x (2007-2008)** - the initial open-source release. Introduced the core
abstractions: `Job`, `Step`, `ItemReader`, `ItemProcessor`, `ItemWriter`, `JobRepository`,
and the chunk-oriented processing model. Configuration was entirely XML-based.

**Spring Batch 2.x (2009-2012)** - introduced Java-based configuration as an alternative
to XML, better integration with Spring 3.x, `@StepScope` and `@JobScope`, the
`JobExecutionDecider` interface for conditional flows, and partitioned steps for parallel
processing.

**Spring Batch 3.x (2014-2016)** - aligned with Spring Framework 4. Improved Java
annotation-based configuration (`@EnableBatchProcessing`), better Hibernate and JPA
integration, and cleaner builder APIs for step and job definitions.

**Spring Batch 4.x (2017-2022)** - moved away from XML configuration entirely in favor of
Java DSL builders. Introduced `JobBuilderFactory` and `StepBuilderFactory`, multi-threaded
steps, improved `FlatFileItemReader` and `FlatFileItemWriter` builders, and Spring Boot
auto-configuration for `spring-boot-starter-batch`. This is the most widely documented
version and the one most tutorials are written against.

**Spring Batch 5.x (2023)** - released alongside Spring Boot 3 and Spring Framework 6
(Jakarta EE namespace migration: `javax.*` -> `jakarta.*`). Removed the deprecated
`JobBuilderFactory` and `StepBuilderFactory` in favor of directly instantiating
`JobBuilder` and `StepBuilder` with an injected `JobRepository`. `@EnableBatchProcessing`
became optional with auto-configuration taking over. The `spring.batch.initialize-schema`
property replaced the old `spring.batch.schema-create`.

**Spring Batch 6.x (2025) - this project** - released with Spring Boot 4.1.x and Spring
Framework 7. Continues the Jakarta EE namespace. The batch infrastructure package changed
from `org.springframework.batch.item` to `org.springframework.batch.infrastructure.item`
for some classes (e.g., `FlatFileItemWriter` now under `batch.infrastructure.item.file`).
`JdbcDefaultBatchConfiguration` replaces `@EnableBatchProcessing` as the recommended way
to customize `JobRepository` and `PlatformTransactionManager`. The modern `decide` method
signature on `JobExecutionDecider` now receives the `StepExecution` of the most recently
executed step as its second argument directly, without requiring a promotion listener.

---

## Why Spring Batch for payroll?

A payroll run is a textbook batch workload:

- **Large volume**: thousands of timesheet rows imported in one operation.
- **Error tolerance**: an invalid CSV row should not abort the entire import; it should be
  skipped and recorded in `rejected_timesheet_entries`.
- **Restartability**: if a run fails mid-way, it must be resumable from the failed step,
  not re-run from scratch.
- **Auditability**: every run, every step, every skip must be traceable. The
  `BATCH_JOB_EXECUTION` and `BATCH_STEP_EXECUTION` tables provide this out of the box.
- **Separation of concerns**: import logic, aggregation logic, calculation logic, and
  export logic each live in their own step and can be tested in isolation.

An ad-hoc loop or a scheduled `@Transactional` service method would handle the happy path,
but it would fail to provide restartability, skip semantics, execution history, or any of
the monitoring that Spring Batch gives for free.
