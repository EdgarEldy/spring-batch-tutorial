# Batch processing

This document traces `monthlyPayrollJob` from launch to completion, covering the five steps
in order, the conditional routing, and the partitioning added in `feature/parallel-processing`.

---

## monthlyPayrollJob at a glance

```
importTimesheets (chunk-oriented)
       |
       v
aggregateHoursPerEmployee (Tasklet)
       |
       v
anomalyReviewDecider (JobExecutionDecider)
       |
 REVIEW_REQUIRED         PROCEED
       |                    |
       v                    v
flagForReview          calculatePayslips (partitioned)
  (Tasklet)                 |
                            v
                   exportPayrollSummary (Tasklet)
                            |
                   PayrollRun.status = COMPLETED
```

The job is launched by `POST /api/v1/payroll/runs`, which creates a `PayrollRun` row
(`status = STARTED`) and calls `JobLauncher.run(monthlyPayrollJob, jobParameters)`.
Every execution receives two `JobParameters` that uniquely identify it:

- `payrollRunId` (Long): the database id of the `PayrollRun` row
- `period` (String): formatted as `<year>-<month>`, used to name the export file

---

## Step 1 - importTimesheets

**Type:** chunk-oriented (`FlatFileItemReader` -> `TimesheetItemProcessor` -> `TimesheetItemWriter`)

`FlatFileItemReader<TimesheetCsvRow>` reads one CSV row at a time from the import file.
`TimesheetItemProcessor` validates each row: `hours_worked` must be a number in `(0, 24]`,
`work_date` must be a valid ISO date, and the row's email must resolve to a known employee.
Any failure throws `InvalidTimesheetRowException`, which the step is configured to skip:

```java
.faultTolerant()
.skipLimit(importSkipLimit)
.skip(InvalidTimesheetRowException.class)
.skipListener(timesheetSkipListener)
```

`TimesheetSkipListener` persists every skipped row into `rejected_timesheet_entries` with
the original raw CSV line and the reason for rejection, linked to the current `PayrollRun`.
`ImportStepExecutionListener` logs a read/written/skipped summary at step completion.

---

## Step 2 - aggregateHoursPerEmployee

**Type:** Tasklet

A single grouped SQL query (`SUM(hours_worked) GROUP BY employee_id`) over the current
run's timesheet entries. This is a Tasklet because the work is one SQL call, not an
item-by-item transformation.

After aggregating, the tasklet checks whether any employee exceeded the anomaly threshold
(default 300 h/month) and writes two values into the step's `ExecutionContext`:

```java
executionContext.put("hasAnomalies", hasAnomalies);
executionContext.putInt("anomalyEmployeeCount", (int) anomalyCount);
```

Only these two metadata values go into the `ExecutionContext`. The aggregated rows
themselves are never stored there: `ExecutionContext` is for small metadata, not bulk data.
`EmployeeHoursItemReader` recomputes the same aggregation independently via the same
repository method in Step 4.

---

## Step 3 (branch) - anomalyReviewDecider

**Type:** `JobExecutionDecider`

`AnomalyReviewDecider.decide(jobExecution, stepExecution)` reads the `hasAnomalies` flag
from the `StepExecution` passed as the second argument (which is the `StepExecution` of
the most recently executed step, `aggregateHoursPerEmployee`).

- Returns `REVIEW_REQUIRED` if `hasAnomalies == true`. The job flow routes to `flagForReview`.
- Returns `PROCEED` if `hasAnomalies == false`. The flow continues to `calculatePayslips`.

> No `ExecutionContextPromotionListener` is needed to promote the flag to job scope. The
> decider receives `aggregateHoursPerEmployee`'s own `StepExecution` directly as its
> parameter, so it reads the flag from there without any promotion.

On the `REVIEW_REQUIRED` path, `FlagForReviewTasklet` sets `PayrollRun.status = AWAITING_REVIEW`
and returns `RepeatStatus.FINISHED`. The `JobExecution` itself still completes with
`BatchStatus.COMPLETED` - an anomalous payroll run is a business exception, not a technical
failure. The human reviews the anomaly out of band, then calls
`POST /api/v1/payroll/runs/{id}/resume` to continue.

---

## Step 4 - calculatePayslips

**Type:** chunk-oriented (partitioned master/worker)

`EmployeeHoursItemReader` re-runs the aggregation query as a paginated read, one page per
chunk. `PayslipItemProcessor` computes:

- `gross_pay = total_hours * hourly_rate`, with a 1.5x multiplier on hours beyond 160/month
- `deductions` as a flat percentage of `gross_pay`
- `net_pay = gross_pay - deductions`

`PayslipItemWriter` persists each `Payslip` to the database.

In `feature/parallel-processing`, this step becomes a partitioned master/worker step.
`EmployeePartitioner` splits the employee id space into N contiguous, non-overlapping ranges.
Each range runs as a separate worker step (`calculatePayslipsWorker`) on a dedicated
`ThreadPoolTaskExecutor`. The master step is exposed under the same `calculatePayslips` bean
name, so neither `monthlyPayrollJob` nor `payrollFinalizeJob` changes.

---

## Step 5 - exportPayrollSummary

**Type:** Tasklet

One query joining `Payslip` and `Employee` for the current run, one `FlatFileItemWriter`-backed
CSV write of the whole result set, and one `PayrollRun.status = COMPLETED` transition.

The output file is named `payroll-summary-<period>.csv` where `period` is injected via
`@Value("#{jobParameters['period']}")` (late binding, `@StepScope`). Using `@StepScope`
here is mandatory: `period` is only known at execution time, not at bean-definition time.

---

## payrollFinalizeJob

A second `Job` bean that reuses the exact same `calculatePayslips` and
`exportPayrollSummary` step beans. It is launched by `POST /api/v1/payroll/runs/{id}/resume`
when a `PayrollRun` is in `AWAITING_REVIEW`. Its distinct name (`payrollFinalizeJob` vs.
`monthlyPayrollJob`) ensures a resume launch never collides with the original run's instance
in the `JobRepository`, even when both share the same `payrollRunId`/`period` parameters.
