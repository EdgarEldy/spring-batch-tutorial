# Branch: feature/conditional-flow

This branch inserts a decision point between `aggregateHoursPerEmployee` and
`calculatePayslips`. When the aggregation detects employees with anomalous hours, the job
routes to a review step instead of proceeding directly to payslip calculation. This models
a real payroll workflow: anomalous data should be reviewed by a human before the payroll
is finalized.

---

## What you will learn

- What a `JobExecutionDecider` is and when to use it instead of failing the job
- How to route a job conditionally with `.on("STATUS").to(step)`
- Why `PayrollRun.status = AWAITING_REVIEW` and `JobExecution.status = COMPLETED` can
  coexist without contradiction
- How a second `Job` bean (`payrollFinalizeJob`) enables resuming a paused run
- How to enforce a business rule (422 on invalid resume) in the service layer

---

## The two-status model in practice

Before this branch, there was one mental model: the job either completes or fails. This
branch introduces a business state that sits between the two: `AWAITING_REVIEW`.

`PayrollRun.status` is the business-level answer to "what is this payroll run doing?":
`STARTED`, `AWAITING_REVIEW`, `COMPLETED`, or `FAILED`. It is set by application code
(Tasklets, service methods).

`JobExecution.status` is Spring Batch's answer to "what did the job framework do?":
`COMPLETED`, `FAILED`, `STARTED`, etc. It reflects whether the job executed its steps
without a technical error.

When anomalies are detected, `FlagForReviewTasklet` sets `PayrollRun.status = AWAITING_REVIEW`
and returns `RepeatStatus.FINISHED`. The `flagForReview` step completes normally, and so
does the `JobExecution`. From Spring Batch's perspective, the job did exactly what it was
configured to do: it ran the anomaly branch to completion. `JobExecution.status = COMPLETED`
is correct. The payroll run is not done from the business perspective (`PayrollRun.status =
AWAITING_REVIEW`), but that is a different concern tracked by a different status field.

If instead the job had failed on anomaly detection, restart semantics would be broken:
Spring Batch does not allow restarting a `COMPLETED` execution, but the business requires
resuming a run that completed the anomaly-detection step. The two-status separation solves
this.

---

## AnomalyReviewDecider

`AnomalyReviewDecider` implements `JobExecutionDecider`:

```java
@Override
public FlowExecutionStatus decide(JobExecution jobExecution, StepExecution stepExecution) {
    boolean hasAnomalies = stepExecution.getExecutionContext()
        .get(AggregateHoursTasklet.HAS_ANOMALIES_KEY, Boolean.class, false);

    return hasAnomalies ? REVIEW_REQUIRED : PROCEED;
}
```

The `stepExecution` parameter is the `StepExecution` of the most recently executed step in
the flow, which is `aggregateHoursPerEmployee`. The decider reads the `hasAnomalies` flag
directly from that step's `ExecutionContext`, without any promotion to job scope.

The two possible return values are distinct `FlowExecutionStatus` constants:
`REVIEW_REQUIRED` and `PROCEED`. These strings are what the job flow matches in its
`.on(...)` clauses.

---

## Job flow wiring

The job flow in `PayrollJobConfig` reads:

```java
.start(importTimesheets)
.next(aggregateHoursPerEmployee)
.next(anomalyReviewDecider)
    .on("REVIEW_REQUIRED").to(flagForReview)
.from(anomalyReviewDecider)
    .on("PROCEED").to(calculatePayslips)
.next(exportPayrollSummary)
.end()
```

After `anomalyReviewDecider`, two paths diverge:
- `REVIEW_REQUIRED`: runs `flagForReview`, then the job ends (with `COMPLETED` status).
- `PROCEED`: runs `calculatePayslips`, then `exportPayrollSummary`, then ends.

The `.next(exportPayrollSummary)` after `.on("PROCEED").to(calculatePayslips)` attaches
the export step to the PROCEED path only - the REVIEW_REQUIRED path ends at `flagForReview`.

---

## FlagForReviewTasklet

A simple Tasklet that sets `PayrollRun.status = AWAITING_REVIEW` and returns
`RepeatStatus.FINISHED`:

```java
PayrollRun payrollRun = payrollRunRepository.getReferenceById(payrollRunId);
payrollRun.setStatus(PayrollRunStatus.AWAITING_REVIEW);
payrollRunRepository.save(payrollRun);
return RepeatStatus.FINISHED;
```

This is the only place that sets `AWAITING_REVIEW`. It owns that transition, just as
`ExportPayrollSummaryTasklet` owns the `COMPLETED` transition.

---

## payrollFinalizeJob and the resume endpoint

`payrollFinalizeJob` is a second `Job` bean that reuses the same `calculatePayslips` and
`exportPayrollSummary` step beans:

```java
@Bean
public Job payrollFinalizeJob(JobRepository jobRepository,
        Step calculatePayslips, Step exportPayrollSummary) {
    return new JobBuilder("payrollFinalizeJob", jobRepository)
        .start(calculatePayslips)
        .next(exportPayrollSummary)
        .build();
}
```

Its name is different from `monthlyPayrollJob`, which matters: Spring Batch identifies a
job instance by the combination of job name and `JobParameters`. Two jobs with different
names but the same parameters are different instances and never collide in the
`JobRepository`.

`POST /api/v1/payroll/runs/{id}/resume` calls `PayrollJobLauncherServiceImpl.resume`,
which checks that the `PayrollRun` is currently `AWAITING_REVIEW` (throwing a
`BusinessRuleException` otherwise), sets its status back to `STARTED`, and launches
`payrollFinalizeJob` with the same `payrollRunId` and `period` parameters as the original
run.

---

## Key files

| File | Purpose |
|---|---|
| `src/main/java/.../batch/decision/AnomalyReviewDecider.java` | Routing decider |
| `src/main/java/.../batch/reviewstep/FlagForReviewTasklet.java` | AWAITING_REVIEW transition |
| `src/main/java/.../batch/PayrollJobConfig.java` | Conditional flow wiring + payrollFinalizeJob |
| `src/main/java/.../controller/PayrollController.java` | POST /api/v1/payroll/runs/{id}/resume |
