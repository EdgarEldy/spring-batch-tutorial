# Glossary

This glossary defines the Spring Batch terms used in this project. Each definition
includes a concrete example from the codebase.

---

## Job

The top-level unit of work. A `Job` has a unique name and contains one or more `Step`s
executed in a defined order or conditional flow. Spring Batch records every `Job` execution
in the `BATCH_JOB_EXECUTION` table.

**In this project:** `monthlyPayrollJob` is the main job. It chains five steps: import,
aggregate, decide, calculate, and export. `payrollFinalizeJob` is a second job that reuses
two of those steps for the resume flow.

---

## Step

A discrete unit of work inside a `Job`. Each step has a unique name and is either
chunk-oriented or a Tasklet. Spring Batch records each step execution in
`BATCH_STEP_EXECUTION`.

**In this project:** `importTimesheets`, `aggregateHoursPerEmployee`, `calculatePayslips`,
`exportPayrollSummary`.

---

## Chunk

A batch of items processed together in a single transaction. The step reads `chunkSize`
items, processes them, writes them, and commits. If the write fails, only that chunk rolls
back.

**In this project:** `importTimesheets` uses a chunk size of 100 (configurable). Every 100
valid timesheet rows are written to the database in one transaction.

---

## ItemReader

An interface with a single method `read()` that returns one item at a time. When all items
have been read, it returns `null` to signal the end of input.

**In this project:** `FlatFileItemReader<TimesheetCsvRow>` reads one CSV row per call.
`EmployeeHoursItemReader` paginates through aggregated hours from the database.

---

## ItemProcessor

An interface with a single method `process(item)` that transforms or validates one item.
Returning `null` filters the item out (it is not passed to the writer).

**In this project:** `TimesheetItemProcessor` validates hours and date, resolves the
employee, and returns a `TimesheetEntry`. `PayslipItemProcessor` computes gross pay, net
pay, and deductions from an `EmployeeHoursAggregate`.

---

## ItemWriter

An interface with a single method `write(chunk)` that receives a list of processed items
and persists them. Called once per chunk.

**In this project:** `TimesheetItemWriter` saves `TimesheetEntry` rows.
`PayslipItemWriter` saves `Payslip` rows.

---

## Tasklet

An alternative step implementation for work that is not naturally item-by-item. Implements
`Tasklet.execute(contribution, chunkContext)`, which runs once and returns
`RepeatStatus.FINISHED`.

**In this project:** `AggregateHoursTasklet` runs one SQL `GROUP BY` query.
`ExportPayrollSummaryTasklet` runs one query and writes one file.
`FlagForReviewTasklet` sets `PayrollRun.status = AWAITING_REVIEW`.

---

## JobRepository

Spring Batch's persistence layer. It records every `JobExecution` and `StepExecution` in
the database. This is what enables restartability: on a restart, Spring Batch queries the
`JobRepository` to find which steps completed and resumes from the first incomplete one.

**In this project:** `BatchConfig` pins the `JobRepository` to the same PostgreSQL
`DataSource` as the business schema. The metadata lives in `BATCH_JOB_EXECUTION`,
`BATCH_STEP_EXECUTION`, and related tables (created by Flyway V2).

---

## JobParameters

Key/value pairs passed to a `Job` at launch time. Spring Batch uses them to identify a
unique job instance: the same job with different parameters is a different instance.

**In this project:** every execution receives `payrollRunId` (Long) and `period` (String,
formatted `<year>-<month>`). These two values make each instance unique in the
`JobRepository`.

---

## JobExecution

A record of one specific run of a `Job` with a given set of `JobParameters`. Stored in
`BATCH_JOB_EXECUTION`. Carries the technical status (`STARTED`, `COMPLETED`, `FAILED`) and
start/end times.

**In this project:** `JobExecution.status` is a technical status managed by Spring Batch.
It is kept strictly separate from `PayrollRun.status`, which is the business status managed
by application code.

---

## StepExecution

A record of one execution of a `Step` within a `JobExecution`. Stored in
`BATCH_STEP_EXECUTION`. Carries read count, write count, skip count, and the step's
`ExecutionContext`.

**In this project:** `ImportStepExecutionListener` reads `StepExecution.getReadCount()` and
`getWriteCount()` in its `afterStep` callback to log a summary.

---

## ExecutionContext

A key/value map attached to a `JobExecution` or `StepExecution`. Used to pass small
metadata between steps (flags, counts, checkpoint offsets). Serialized and stored in
the database on each commit.

**In this project:** `AggregateHoursTasklet` writes `hasAnomalies` (boolean) and
`anomalyEmployeeCount` (int) into the step-level `ExecutionContext`. `AnomalyReviewDecider`
reads `hasAnomalies` from the same context via the `StepExecution` parameter it receives.

---

## JobExecutionDecider

An interface that returns a `FlowExecutionStatus` to route the job flow to a different
step based on runtime conditions. The alternative to failing the job on a business
exception.

**In this project:** `AnomalyReviewDecider` reads `hasAnomalies` from the previous step's
`ExecutionContext` and returns either `REVIEW_REQUIRED` or `PROCEED`. The job flow uses
these strings in `.on("REVIEW_REQUIRED").to(flagForReview)` and `.on("PROCEED").to(calculatePayslips)`.

---

## @StepScope

A Spring Batch scope that creates a new bean instance for each step execution. Required
for beans that need to read `JobParameters` at runtime (not at application startup) via
`@Value("#{jobParameters['key']}")`.

**In this project:** `AggregateHoursTasklet`, `TimesheetSkipListener`, and
`ExportPayrollSummaryTasklet` are all `@StepScope` beans that read `payrollRunId` from
`JobParameters` via late binding.

---

## Partitioner

An interface that splits a dataset into N independent `ExecutionContext` maps, one per
partition. Each partition is processed by a worker step, potentially in parallel.

**In this project:** `EmployeePartitioner` splits the employee id space into N contiguous,
non-overlapping id ranges. Each partition's `ExecutionContext` carries `minId` and `maxId`.
`EmployeeHoursItemReader` reads these values to filter its query to the partition's range.

---

## PartitionStep

A master step that uses a `Partitioner` to create N `ExecutionContext` maps, then runs a
worker step for each map, potentially in parallel via a `TaskExecutor`.

**In this project:** `calculatePayslips` in `feature/parallel-processing` is a
`PartitionStep` that fans out to `calculatePayslipsWorker` across a
`ThreadPoolTaskExecutor`.

---

## SkipListener

A listener that is called when an item is skipped due to a configured
`.skip(ExceptionClass.class)`. Methods: `onSkipInRead`, `onSkipInProcess`, `onSkipInWrite`.

**In this project:** `TimesheetSkipListener.onSkipInProcess` persists the skipped CSV row
into `rejected_timesheet_entries` with the raw line and the reason.

---

## StaxEventItemReader

A Spring Batch reader that uses the Java StAX (Streaming API for XML) to scan an XML
document forward, emitting one fragment per `read()` call. The fragment root element is
registered with `addFragmentRootElements(...)`. Each matched fragment is handed to an
`Unmarshaller` (typically `Jaxb2Marshaller`) to produce a Java object.

**In this project:** `timesheetXmlItemReader` reads `<timesheet>` fragments from
`timesheets-import-sample.xml`, each unmarshalled into a `TimesheetXmlRow`.

---

## StaxEventItemWriter

A Spring Batch writer that marshals a list of Java objects into XML elements and writes
them under a configurable root tag, producing a valid XML document. Items are marshalled
using a configured `Marshaller` (typically `Jaxb2Marshaller`).

**In this project:** `ExportPayrollSummaryXmlTasklet` drives a `StaxEventItemWriter` to
write `PayrollSummaryXmlRow` items under a `<payrollSummary>` root tag.

---

## Jaxb2Marshaller

Spring's adapter over the JAXB API. Implements both `Marshaller` (write Java to XML) and
`Unmarshaller` (read XML to Java), so a single instance can serve both
`StaxEventItemReader` and `StaxEventItemWriter`. When instantiated programmatically
(not as a `@Bean`), `afterPropertiesSet()` must be called explicitly to build the
`JAXBContext`.

**In this project:** used in `TimesheetXmlItemReaderConfig` to unmarshal `<timesheet>`
fragments and in `ExportPayrollSummaryXmlTasklet` to marshal `PayrollSummaryXmlRow`
objects.

---

## @XmlRootElement

A JAXB annotation that maps a Java class to an XML element name. Applied to the class
declaration, it tells JAXB which element name to use when marshalling the class and which
element to match when unmarshalling.

**In this project:** `@XmlRootElement(name = "timesheet")` on `TimesheetXmlRow` and
`@XmlRootElement(name = "payrollEntry")` on `PayrollSummaryXmlRow`.

---

## @XmlAccessorType

A JAXB annotation that controls how fields and properties are bound to XML elements.
`XmlAccessType.FIELD` means all non-static, non-transient fields are bound automatically,
without needing `@XmlElement` on each one (though `@XmlElement` can still be added for
explicit element naming).

**In this project:** both JAXB DTOs use `@XmlAccessorType(XmlAccessType.FIELD)` so all
fields are bound without per-field annotations.
