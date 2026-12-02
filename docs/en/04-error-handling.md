# Error handling

This project distinguishes three kinds of errors: HTTP-level errors handled by
`GlobalExceptionHandler`, item-level errors handled by Spring Batch's skip mechanism, and
business-state errors signaled by `PayrollRun.status`.

---

## HTTP errors - GlobalExceptionHandler

`@RestControllerAdvice` with one `@ExceptionHandler` per exception type. Every handler
returns `ResponseEntity<ApiResponse<ErrorResponse>>` with `success = false`.

```java
@ExceptionHandler(ResourceNotFoundException.class)
ResponseEntity<ApiResponse<ErrorResponse>> handleNotFound(...) { ... }   // 404

@ExceptionHandler(MethodArgumentNotValidException.class)
ResponseEntity<ApiResponse<ErrorResponse>> handleValidation(...) { ... } // 400

@ExceptionHandler(BusinessRuleException.class)
ResponseEntity<ApiResponse<ErrorResponse>> handleBusinessRule(...) { ... } // 422

@ExceptionHandler(Exception.class)
ResponseEntity<ApiResponse<ErrorResponse>> handleGeneric(...) { ... }    // 500
```

`ErrorResponse` carries `timestamp`, `status`, `error`, `message`, `path`, and an optional
`fieldErrors` list (populated only for 400 validation errors).

One example of `BusinessRuleException` in practice: calling
`POST /api/v1/payroll/runs/{id}/resume` on a run that is not currently `AWAITING_REVIEW`
returns 422 with a descriptive message, rather than silently launching the wrong job.

---

## Item-level errors - skip mechanism

The `importTimesheets` step is configured as fault-tolerant:

```java
.faultTolerant()
.skipLimit(importSkipLimit)
.skip(InvalidTimesheetRowException.class)
.skipListener(timesheetSkipListener)
```

When `TimesheetItemProcessor` throws `InvalidTimesheetRowException` (unknown employee, bad
hours, bad date), the step does not fail. It increments the skip counter and calls
`TimesheetSkipListener.onSkipInProcess(item, throwable)`.

`TimesheetSkipListener` persists the skipped row into `rejected_timesheet_entries`:

```java
RejectedTimesheetEntry rejected = new RejectedTimesheetEntry();
rejected.setRawLine(item.toString());
rejected.setReason(throwable.getMessage());
rejected.setPayrollRun(payrollRunRepository.getReferenceById(payrollRunId));
rejectedTimesheetEntryRepository.save(rejected);
```

No rejection is ever silently discarded. Every skipped row is traceable: the raw CSV line
is preserved, the reason is recorded, and the row is linked to the `PayrollRun` that
produced it. `ImportStepExecutionListener` logs a read/written/skipped summary when the
step completes.

If the skip counter exceeds `skipLimit`, the step fails. This prevents a scenario where
the entire import file is invalid but the job reports success with zero valid rows.

---

## Business-state errors - PayrollRun.status

`PayrollRun.status` is the business-level state of a payroll run. It is never the same
thing as `JobExecution.status`, which is Spring Batch's technical execution state.

| `PayrollRun.status` | When it is set |
|---|---|
| `STARTED` | At `POST /api/v1/payroll/runs`, before the job is launched |
| `AWAITING_REVIEW` | By `FlagForReviewTasklet` when anomalies are detected |
| `COMPLETED` | By `ExportPayrollSummaryTasklet` after a successful export |
| `FAILED` | In the exception handler when the `JobExecution` itself fails |

When the job detects anomalous hours, it routes to `FlagForReviewTasklet` and the
`JobExecution` completes normally (`BatchStatus.COMPLETED`). This keeps the two status
concepts separate: the job did exactly what it was designed to do (flag the run for review),
even though the business outcome is not yet `COMPLETED`. Conflating the two would make
restart semantics confusing: a `JobExecution` in `COMPLETED` state cannot be restarted, but
a `PayrollRun` in `AWAITING_REVIEW` state must be resumed.

---

## Anomaly detection vs. technical failure

An employee with 350 hours in a month is a business anomaly, not a technical error. The
job must not fail: it must route to the review branch, preserve all data written so far,
and wait for a human decision. Using a `JobExecutionDecider` for this routing is the
idiomatic Spring Batch pattern. Failing the step or throwing an exception would conflate a
business exception with a technical one and would force a full re-run rather than a
targeted resume.
