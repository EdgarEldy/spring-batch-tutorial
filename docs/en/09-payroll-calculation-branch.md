# Branch: feature/payroll-calculation

This branch adds two more steps to `monthlyPayrollJob`, chained after `importTimesheets`:
`aggregateHoursPerEmployee` (a Tasklet) and `calculatePayslips` (a chunk-oriented step).
Together they read the imported timesheet data, sum hours per employee, compute gross pay
and net pay, and persist a `Payslip` row for each employee.

---

## What you will learn

- When to use a Tasklet instead of a chunk-oriented step, and why
- How to pass small metadata between steps via `ExecutionContext`
- How `JpaPagingItemReader` pages through a database query
- How to implement gross/net pay computation with an overtime multiplier
- Why the aggregation query runs twice (once in the Tasklet, once in the reader) rather
  than storing the results in `ExecutionContext`

---

## Step 2 - aggregateHoursPerEmployee (Tasklet)

A Tasklet is the right choice here because the whole operation is a single SQL `GROUP BY`
query - not a stream of items to process one by one. Using a chunk-oriented step would
require inventing an artificial "item" abstraction where there is none, adding complexity
with no benefit.

```java
@Override
public RepeatStatus execute(StepContribution contribution, ChunkContext chunkContext) {
    List<EmployeeHoursAggregate> hoursPerEmployee =
        timesheetEntryRepository.aggregateHoursByEmployee(payrollRunId);

    long anomalyCount = hoursPerEmployee.stream()
        .filter(a -> a.totalHours().compareTo(anomalyThresholdHours) > 0)
        .count();

    ExecutionContext ctx = chunkContext.getStepContext()
        .getStepExecution().getExecutionContext();
    ctx.put("hasAnomalies", anomalyCount > 0);
    ctx.putInt("anomalyEmployeeCount", (int) anomalyCount);

    return RepeatStatus.FINISHED;
}
```

`RepeatStatus.FINISHED` signals that the Tasklet is done after one call. For a one-shot
operation like this, that is always the return value.

---

## ExecutionContext: small metadata only

After the aggregation, `AggregateHoursTasklet` writes two values into the step's
`ExecutionContext`: a boolean `hasAnomalies` and an integer `anomalyEmployeeCount`. These
are the only things stored there.

The aggregated rows themselves are **not** stored in `ExecutionContext`. The `ExecutionContext`
is designed for small metadata (flags, counts, checkpoint offsets), not for passing
collections of objects between steps. Storing a list of aggregated rows there would bloat
the serialized state in `BATCH_STEP_EXECUTION_CONTEXT` and make the step unreliable for
large datasets.

Instead, `EmployeeHoursItemReader` in the next step calls the same repository method again,
independently. The aggregation logic is defined once in the repository and executed twice:
once to detect anomalies, once to feed the calculation step.

---

## Step 3 - calculatePayslips (chunk-oriented)

**EmployeeHoursItemReader** wraps a `JpaPagingItemReader` that paginates through
`TimesheetEntryRepository.aggregateHoursByEmployee(payrollRunId)`. Each page becomes one
chunk. This is the right model for calculation: we do not know the number of employees up
front, and each employee's data is independent, so processing them in chunks is natural.

**PayslipItemProcessor** computes the payslip figures:

```java
// First 160 hours at normal rate; hours beyond that at 1.5x (overtime)
BigDecimal normalHours = totalHours.min(OVERTIME_THRESHOLD);        // <= 160
BigDecimal overtimeHours = totalHours.subtract(normalHours).max(ZERO); // > 0 only if over 160
BigDecimal grossPay = normalHours.multiply(hourlyRate)
    .add(overtimeHours.multiply(hourlyRate.multiply(OVERTIME_MULTIPLIER)));
BigDecimal deductions = grossPay.multiply(deductionRate);
BigDecimal netPay = grossPay.subtract(deductions);
```

The computation method is intentionally pure (no database calls, no Spring context): it
takes inputs and returns a result. This makes it straightforward to test in isolation with
exact boundary cases (exactly 160h, 160.01h).

**PayslipItemWriter** persists each `Payslip` to the database. Each chunk is committed as
one transaction.

---

## Why the same aggregation query runs twice

A common first instinct is to run the aggregation once in the Tasklet and pass the results
to the reader via `ExecutionContext`. This would work for 5 employees but would fail for
10,000: `ExecutionContext` is serialized and stored in the database on each commit, so
stuffing a large collection into it creates performance and storage problems.

The clean solution is to treat the aggregation as a reusable query, defined once in
`TimesheetEntryRepository`, and called independently by both the Tasklet (for anomaly
detection) and the reader (for pagination). Both calls produce the same results for the
same `payrollRunId`. The slight duplication in query execution is the correct trade-off for
keeping `ExecutionContext` lean.

---

## Key files

| File | Purpose |
|---|---|
| `src/main/java/.../batch/aggregationstep/AggregateHoursTasklet.java` | Hour aggregation + anomaly detection |
| `src/main/java/.../batch/calculationstep/EmployeeHoursItemReader.java` | Paginated read of aggregated hours |
| `src/main/java/.../batch/calculationstep/PayslipItemProcessor.java` | Gross/net pay computation |
| `src/main/java/.../batch/calculationstep/PayslipItemWriter.java` | Payslip persistence |
| `src/main/java/.../dto/csv/EmployeeHoursAggregate.java` | Per-employee aggregation result record |
| `src/main/java/.../entity/Payslip.java` | Payslip JPA entity |
