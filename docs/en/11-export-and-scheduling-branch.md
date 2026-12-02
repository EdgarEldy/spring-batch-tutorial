# Branch: feature/export-and-scheduling

This branch adds the final step of `monthlyPayrollJob` - the CSV export - and the two
mechanisms to trigger a payroll run: a REST endpoint for on-demand launches, and a
`@Scheduled` cron trigger for automatic monthly runs.

---

## What you will learn

- How to write a CSV file from a Tasklet using `FlatFileItemWriter` driven by hand
- How `@StepScope` and late-binding (`@Value("#{jobParameters['key']}")`) work in a Tasklet
- How `JobParameters` are used to name the output file dynamically
- How `@Scheduled` integrates with `JobLauncher` for automatic job triggering
- How to list past payroll runs via a paginated endpoint

---

## Step 5 - exportPayrollSummary (Tasklet)

This step reads all payslips for the current run (joined with employee data), writes them
to a CSV file, and transitions `PayrollRun.status` to `COMPLETED`.

It is a Tasklet because both operations - the query and the file write - are single units
of work. There is no natural "item" here: the query returns the full result set at once, and
the file is written as one block. Forcing this into a chunk-oriented step would add
`ItemReader`/`ItemProcessor`/`ItemWriter` indirection with no benefit.

`ExportPayrollSummaryTasklet` is declared `@StepScope` and receives two parameters via late
binding:

```java
@Component
@StepScope
public class ExportPayrollSummaryTasklet implements Tasklet {

    public ExportPayrollSummaryTasklet(
            PayslipRepository payslipRepository,
            PayrollRunRepository payrollRunRepository,
            @Value("#{jobParameters['payrollRunId']}") Long payrollRunId,
            @Value("#{jobParameters['period']}") String period,
            @Value("${payroll.export.output-dir}") String outputDir) { ... }
}
```

`@StepScope` is mandatory here. `@Value("#{jobParameters['period']}")` resolves from the
`JobParameters` of the current step execution, which are only available at runtime - not
at bean-definition time when the Spring context starts. If the bean were singleton-scoped,
`period` would be null at startup. With `@StepScope`, Spring creates a new instance of
the bean for each step execution, with that execution's parameters already available.

---

## FlatFileItemWriter used by hand

Inside the Tasklet, a `FlatFileItemWriter<PayrollSummaryRow>` is built, opened, used for a
single write, and closed:

```java
FlatFileItemWriter<PayrollSummaryRow> writer = new FlatFileItemWriterBuilder<PayrollSummaryRow>()
    .name("payrollSummaryItemWriter")
    .resource(new FileSystemResource(summaryFile))
    .shouldDeleteIfExists(true)   // idempotent: overwrite any file from a previous attempt
    .headerCallback(out -> out.write(
        "employee_id,first_name,last_name,email,department,total_hours,gross_pay,deductions,net_pay"))
    .delimited()
    .delimiter(",")
    .fieldExtractor(row -> new Object[] { ... })
    .build();

writer.open(new ExecutionContext());
try {
    writer.write(new Chunk<>(summaryRows));
} finally {
    writer.close();
}
```

`shouldDeleteIfExists(true)` makes the export idempotent: if a previous attempt for the
same period left a file behind (e.g. after a restart), it is overwritten rather than
appended to or causing an error.

The file is named `payroll-summary-<period>.csv`, where `period` is the `JobParameter`
value. For a run with `period = "2026-01"`, the output is `payroll-summary-2026-01.csv`.

After a successful write, the Tasklet sets `PayrollRun.status = COMPLETED` and stamps
`completedAt`. This is the single place that owns the `COMPLETED` transition.

---

## @Scheduled monthly trigger

`SchedulingConfig` enables `@EnableScheduling`. A method in `PayrollJobLauncherServiceImpl`
(or a dedicated scheduler bean) is annotated `@Scheduled`:

```java
@Scheduled(cron = "0 0 3 1 * *")   // 3:00 AM on the first day of every month
public void scheduledMonthlyRun() {
    int previousMonth = LocalDate.now().minusMonths(1).getMonthValue();
    int year = LocalDate.now().minusMonths(1).getYear();
    payrollJobLauncherService.launch(previousMonth, year);
}
```

The cron expression `0 0 3 1 * *` fires at 03:00 on the first day of every month. At that
point, the previous month's period is known and the job is launched automatically for it.
This is the production path: manual `POST /api/v1/payroll/runs` exists for on-demand
launches (reruns, testing) but the normal monthly cadence is automated.

---

## Paginated run listing

`GET /api/v1/payroll/runs` returns a paginated list of `PayrollRun` records backed by
`PayrollRunRepository`. This gives an admin visibility into run history without having to
query `BATCH_JOB_EXECUTION` directly. `PayrollRun` holds business-level status and timing;
`BATCH_JOB_EXECUTION` holds the technical execution detail. The endpoint exposes only the
business view.

---

## Key files

| File | Purpose |
|---|---|
| `src/main/java/.../batch/exportstep/ExportPayrollSummaryTasklet.java` | CSV export + COMPLETED transition |
| `src/main/java/.../config/SchedulingConfig.java` | @EnableScheduling |
| `src/main/java/.../service/impl/PayrollJobLauncherServiceImpl.java` | Scheduled trigger + launch logic |
| `src/main/java/.../controller/PayrollController.java` | GET /api/v1/payroll/runs |
| `src/main/java/.../dto/csv/PayrollSummaryRow.java` | Export row record |
