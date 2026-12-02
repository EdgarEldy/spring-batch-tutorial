# Branch: feature/timesheet-import

This branch adds the first step of `monthlyPayrollJob`: `importTimesheets`. It reads a CSV
file of employee timesheet entries, validates each row, writes valid rows to the database,
and records rejected rows in a dedicated table - all without stopping the job when
individual rows are invalid.

---

## What you will learn

- How a chunk-oriented step processes data: reader, processor, writer, and what a "chunk" is
- How to read a CSV file with `FlatFileItemReader` and map it to a Java record
- How to validate and transform items in `ItemProcessor`
- How Spring Batch's skip mechanism works: `.faultTolerant().skip()` and `SkipListener`
- How `@StepScope` and late-binding with `@Value("#{jobParameters['key']}")` work
- How to launch a job via the REST API with unique `JobParameters`

---

## What is a chunk-oriented step?

Think of a chunk as a mini-transaction. The reader fetches items one at a time. When it has
fetched `chunkSize` items, the processor transforms them all, the writer persists them all,
and the transaction commits. If anything fails during write, only that chunk is rolled back
- items in previous committed chunks are not affected.

```
Read item 1 -> Read item 2 -> ... -> Read item N (chunk size)
  Process 1,  Process 2,  ...,  Process N
    Write [1..N] in one transaction
      Commit
Read item N+1 -> ...
```

For CSV import, this means: if the file has 1000 rows and chunk size is 100, the job makes
10 database writes. A failure on row 950 rolls back only the last 100 rows, not all 950.

---

## TimesheetCsvItemReaderConfig - FlatFileItemReader

`FlatFileItemReader<TimesheetCsvRow>` reads one line at a time from the CSV file. It is
configured as a `@StepScope` bean so it can receive the file path from `JobParameters` via
late binding:

```java
@Bean
@StepScope
public FlatFileItemReader<TimesheetCsvRow> timesheetCsvItemReader(
        @Value("${payroll.import.csv-path}") Resource csvResource) {
    return new FlatFileItemReaderBuilder<TimesheetCsvRow>()
            .name("timesheetCsvItemReader")
            .resource(csvResource)
            .linesToSkip(1)   // header row
            .delimited()
            .names("email", "workDate", "hoursWorked")
            .targetType(TimesheetCsvRow.class)
            .build();
}
```

`TimesheetCsvRow` is a Java record: `record TimesheetCsvRow(String email, String workDate,
String hoursWorked)`. All fields arrive as raw strings - validation happens in the processor.

---

## TimesheetItemProcessor - validation and transformation

The processor transforms a raw `TimesheetCsvRow` into a persistable `TimesheetEntry`. It
validates three things:

1. `hours_worked` must be parseable as a number, and must be in `(0, 24]`.
2. `work_date` must be parseable as an ISO date (`YYYY-MM-DD`).
3. The row's `email` must resolve to a known `Employee` in the database.

Any failure throws `InvalidTimesheetRowException`. The processor does not handle this
exception itself - it lets it propagate. The step's `.skip(InvalidTimesheetRowException.class)`
configuration catches it.

```java
Employee employee = employeeRepository.findByEmail(item.email())
    .orElseThrow(() -> new InvalidTimesheetRowException(
        "Unknown employee email: " + item.email()));
```

---

## Skip mechanism - fault tolerance

Without skip configuration, any exception from the processor would fail the entire step and
the entire job. With it:

```java
.faultTolerant()
.skipLimit(importSkipLimit)
.skip(InvalidTimesheetRowException.class)
.skipListener(timesheetSkipListener)
```

When `InvalidTimesheetRowException` is thrown, Spring Batch increments the skip counter and
calls `TimesheetSkipListener.onSkipInProcess(item, throwable)`. The job continues with the
next item. If the skip counter exceeds `skipLimit`, the step fails - this guards against an
entirely invalid file being processed silently.

---

## TimesheetSkipListener - rejected rows

`TimesheetSkipListener` implements `SkipListener<TimesheetCsvRow, TimesheetEntry>`. Its
`onSkipInProcess` method persists the rejected row to `rejected_timesheet_entries`:

```java
@Override
public void onSkipInProcess(TimesheetCsvRow item, Throwable t) {
    RejectedTimesheetEntry rejected = new RejectedTimesheetEntry();
    rejected.setRawLine(item.toString());
    rejected.setReason(t.getMessage());
    rejected.setPayrollRun(payrollRunRepository.getReferenceById(payrollRunId));
    rejectedTimesheetEntryRepository.save(rejected);
}
```

The raw CSV line is preserved verbatim, the reason is the exception message, and the row is
linked to the current `PayrollRun`. This makes every rejection traceable without having to
grep log files.

---

## ImportStepExecutionListener

`ImportStepExecutionListener` implements `StepExecutionListener`. Its `afterStep` method
reads `StepExecution.getReadCount()`, `getWriteCount()`, and `getProcessSkipCount()` and
logs a summary: how many rows were read, written, and skipped. This provides a quick
audit trail per execution without querying `rejected_timesheet_entries` directly.

---

## Launching via REST

`PayrollController.createAndLaunch` calls `PayrollJobLauncherServiceImpl`, which:

1. Creates a `PayrollRun` row with `status = STARTED`.
2. Builds `JobParameters` with `payrollRunId` (the new row's id) and `period`
   (formatted as `<year>-<month>`).
3. Calls `jobLauncher.run(monthlyPayrollJob, jobParameters)`.

The two parameters make every execution unique in the `JobRepository`. Without them, Spring
Batch would refuse to launch the same job twice, since it would consider a second launch
a duplicate of the first completed instance.

---

## Key files

| File | Purpose |
|---|---|
| `src/main/java/.../batch/importstep/TimesheetCsvItemReaderConfig.java` | FlatFileItemReader bean |
| `src/main/java/.../batch/importstep/TimesheetItemProcessor.java` | Validation and transformation |
| `src/main/java/.../batch/importstep/TimesheetItemWriter.java` | JPA persistence |
| `src/main/java/.../batch/importstep/TimesheetSkipListener.java` | Rejected row persistence |
| `src/main/java/.../batch/importstep/ImportStepExecutionListener.java` | Per-step summary log |
| `src/main/java/.../dto/csv/TimesheetCsvRow.java` | Raw CSV row record |
| `src/main/resources/sample-data/timesheets-import-sample.csv` | Sample import file |
