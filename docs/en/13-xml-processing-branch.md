# Branch: feature/xml-processing

This branch adds a second batch pipeline that reads timesheet data from an XML file
instead of a CSV file. Every step that is not format-specific (aggregation, payslip
calculation, anomaly detection) is reused unchanged, demonstrating that swapping the
input format is entirely contained in the reader, processor, and writer layers.

---

## What you will learn

- How `StaxEventItemReader` streams XML fragments one item at a time
- How `StaxEventItemWriter` writes a list of items into a valid XML document
- Why JAXB DTOs must be plain classes, not Java records
- How `Jaxb2Marshaller` bridges JAXB and Spring Batch
- How to register `addFragmentRootElements` to tell the reader which element is one item
- Why `StaxEventItemReader` requires `@StepScope`
- How to reuse a `Step` bean across multiple `Job` beans
- How to avoid silent `@Primary` job injection with `@Qualifier`
- Why XML field values must be escaped before being stored as a rejection trace

---

## Why XML alongside CSV?

The CSV pipeline already works. This branch does not replace it; it runs in parallel with
it. The purpose is to show that Spring Batch's reader/processor/writer contract decouples
business logic from input format entirely: `aggregateHoursPerEmployee`,
`flagForReview`, `anomalyReviewDecider`, and `calculatePayslips` are identical between
the two pipelines. Only `importTimesheets` and `exportPayrollSummary` have XML-specific
implementations.

This is the same principle as the contract/implementation pattern in the service layer:
the step interface (what it reads, what it writes) is stable; the implementation (CSV vs
XML) is a plug-in.

---

## StaxEventItemReader

`StaxEventItemReader<T>` is Spring Batch's standard XML streaming reader. It uses the
Java StAX API (Streaming API for XML) to scan the document forward, emitting one fragment
per `read()` call rather than loading the whole file into memory.

A "fragment" is delimited by a root element name you register with
`addFragmentRootElements(...)`. When the reader encounters the opening tag of that element,
it buffers the subtree until the matching closing tag, hands the fragment to the
configured `Unmarshaller` (here, `Jaxb2Marshaller`), and returns the unmarshalled object
as one item:

```java
@Bean
@StepScope
public StaxEventItemReader<TimesheetXmlRow> timesheetXmlItemReader(
        @Value("${payroll.import.xml-path}") Resource xmlResource) {
    Jaxb2Marshaller unmarshaller = new Jaxb2Marshaller();
    unmarshaller.setClassesToBeBound(TimesheetXmlRow.class);

    return new StaxEventItemReaderBuilder<TimesheetXmlRow>()
            .name("timesheetXmlItemReader")
            .resource(xmlResource)
            .addFragmentRootElements("timesheet")
            .unmarshaller(unmarshaller)
            .strict(true)
            .build();
}
```

The document structure is:

```xml
<?xml version="1.0" encoding="UTF-8"?>
<timesheets>
    <timesheet>
        <email>alice.martin@example.com</email>
        <workDate>2026-08-03</workDate>
        <hoursWorked>8.00</hoursWorked>
    </timesheet>
    <!-- ... -->
</timesheets>
```

`<timesheets>` is the document root; `<timesheet>` is the fragment root. The reader
ignores `<timesheets>` and treats each `<timesheet>` element as one item. The document
root never needs to be declared to the reader.

`@StepScope` is required here because `StaxEventItemReader` is stateful: it holds an open
file handle and a current position in the stream. Without `@StepScope`, the same bean
instance would be reused across step executions, leaving the file handle open from the
previous run and reading from the wrong position.

---

## JAXB and Jaxb2Marshaller

JAXB (Jakarta XML Binding) maps between Java objects and XML elements using annotations.
Two classes in this branch use JAXB annotations:

**`TimesheetXmlRow`** (read-side DTO):
```java
@XmlRootElement(name = "timesheet")
@XmlAccessorType(XmlAccessType.FIELD)
public class TimesheetXmlRow {
    @XmlElement private String email;
    @XmlElement private String workDate;
    @XmlElement private String hoursWorked;

    public TimesheetXmlRow() {} // required by JAXB
    // ... getters and setters
}
```

**`PayrollSummaryXmlRow`** (write-side DTO):
```java
@XmlRootElement(name = "payrollEntry")
@XmlAccessorType(XmlAccessType.FIELD)
public class PayrollSummaryXmlRow {
    private Long employeeId;
    // ... other fields
    public PayrollSummaryXmlRow() {} // required by JAXB
    public PayrollSummaryXmlRow(Long employeeId, ...) { ... } // convenience constructor
}
```

Both are plain classes, not Java records. JAXB requires a public no-arg constructor
to instantiate objects during unmarshalling. Java records do not have a no-arg constructor
(their only constructor is the canonical all-args one), so they cannot be used directly
as JAXB-annotated types.

`Jaxb2Marshaller` is Spring's adapter over JAXB. It implements both `Marshaller` (write)
and `Unmarshaller` (read), which is why a single instance can be used for both the reader
and the writer. `setClassesToBeBound(...)` tells it which classes to compile a `JAXBContext`
for.

When `Jaxb2Marshaller` is created programmatically (not declared as a `@Bean`), you must
call `afterPropertiesSet()` before using it. Spring calls this method automatically on
`@Bean`-managed instances; outside the container lifecycle, the call is your
responsibility:

```java
this.marshaller = new Jaxb2Marshaller();
this.marshaller.setClassesToBeBound(PayrollSummaryXmlRow.class);
this.marshaller.afterPropertiesSet(); // builds the JAXBContext
```

---

## StaxEventItemWriter

`StaxEventItemWriter<T>` is the write-side counterpart of `StaxEventItemReader`. It wraps
each object in a `<fragment>` element (produced by the `Marshaller`) and writes them under
a configurable root tag, producing a valid XML document:

```xml
<payrollSummary>
    <payrollEntry>
        <employeeId>1</employeeId>
        <email>alice.martin@example.com</email>
        <!-- ... -->
    </payrollEntry>
    <!-- ... -->
</payrollSummary>
```

`ExportPayrollSummaryXmlTasklet` drives the writer by hand because the step is a `Tasklet`
(the whole result set is fetched and written in one block):

```java
StaxEventItemWriter<PayrollSummaryXmlRow> writer = new StaxEventItemWriterBuilder<PayrollSummaryXmlRow>()
        .name("payrollSummaryXmlItemWriter")
        .resource(new FileSystemResource(summaryFile))
        .marshaller(marshaller)
        .rootTagName("payrollSummary")
        .overwriteOutput(true)
        .build();

writer.open(new ExecutionContext());
try {
    writer.write(new Chunk<>(xmlRows));
} finally {
    writer.close();
}
```

`overwriteOutput(true)` makes the export idempotent: if a previous attempt left a partial
file for the same period, the new run overwrites it.

---

## Reusing existing steps

`aggregateHoursPerEmployee`, `flagForReview`, `calculatePayslips`, and
`anomalyReviewDecider` are declared as `@Bean` in `PayrollJobConfig`. Spring Batch allows
the same `Step` bean to appear in multiple `Job` definitions: each launch creates a new
`StepExecution` backed by its own row in `BATCH_STEP_EXECUTION`. There is no interference
between runs.

`PayrollXmlJobConfig` injects these beans by type and name, the same way any other
`@Configuration` class would, and places them in the job flow:

```java
@Bean
public Job monthlyPayrollXmlJob(
        JobRepository jobRepository,
        Step importTimesheetsXml,
        Step aggregateHoursPerEmployee,     // from PayrollJobConfig
        AnomalyReviewDecider anomalyReviewDecider,
        Step flagForReview,                 // from PayrollJobConfig
        Step calculatePayslips,             // from PayrollJobConfig
        Step exportPayrollSummaryXml) {
    return new JobBuilder("monthlyPayrollXmlJob", jobRepository)
            .start(importTimesheetsXml)
            .next(aggregateHoursPerEmployee)
            .next(anomalyReviewDecider)
                .on(AnomalyReviewDecider.REVIEW_REQUIRED.getName()).to(flagForReview)
            .from(anomalyReviewDecider)
                .on(AnomalyReviewDecider.PROCEED.getName()).to(calculatePayslips)
            .next(exportPayrollSummaryXml)
            .end()
            .build();
}
```

---

## @Qualifier and the @Primary conflict

`monthlyPayrollJob` in `PayrollJobConfig` is annotated `@Primary`. When a `Job` is
injected into a service or test without qualification, Spring always resolves it to
`monthlyPayrollJob`. With three jobs now in the context (`monthlyPayrollJob`,
`monthlyPayrollXmlJob`, `payrollXmlFinalizeJob`), any constructor parameter typed as
`Job` without `@Qualifier` silently receives `monthlyPayrollJob`, even if the declared
parameter name suggests otherwise.

`PayrollXmlJobLauncherServiceImpl` uses `@Qualifier` on every constructor parameter to
prevent this:

```java
public PayrollXmlJobLauncherServiceImpl(
        @Qualifier("monthlyPayrollXmlJob") Job monthlyPayrollXmlJob,
        @Qualifier("payrollXmlFinalizeJob") Job payrollXmlFinalizeJob,
        JobOperator jobOperator) { ... }
```

Without these qualifiers, both fields would receive `monthlyPayrollJob` at startup, and
the resume flow would launch the wrong job silently.

---

## XML escaping in the skip listener

`TimesheetXmlSkipListener.onSkipInProcess` reconstructs a `<timesheet>` fragment from the
already-unmarshalled `TimesheetXmlRow` and stores it as the raw line in
`rejected_timesheet_entries`. Because JAXB decoded XML entities on read (for example,
`&amp;` in the source file becomes `&` in the Java object), re-assembling the fragment
from raw field values without escaping would produce syntactically invalid XML:

```java
private String toXmlFragment(TimesheetXmlRow item) {
    return "<timesheet>"
            + "<email>" + escape(item.getEmail()) + "</email>"
            + "<workDate>" + escape(item.getWorkDate()) + "</workDate>"
            + "<hoursWorked>" + escape(item.getHoursWorked()) + "</hoursWorked>"
            + "</timesheet>";
}

private String escape(String value) {
    if (value == null) return "";
    return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
}
```

For read-time skips (`onSkipInRead`), the item is not available because the XML parse
failed before an object could be constructed. In that case, the exception message is used
as the best available trace: it typically includes the element name, the unexpected token,
or the line number reported by the StAX parser.

---

## New endpoints

This branch adds `PayrollXmlController`, which mirrors `PayrollController`
endpoint-for-endpoint:

| Method | Path | Action |
|---|---|---|
| `POST` | `/api/v1/payroll/xml/runs` | Create a `PayrollRun` and launch `monthlyPayrollXmlJob` |
| `POST` | `/api/v1/payroll/xml/runs/{id}/resume` | Resume a `AWAITING_REVIEW` run with `payrollXmlFinalizeJob` |

Both return `ApiResponse<PayrollRunResponse>`. The business status transitions
(`RUNNING` → `AWAITING_REVIEW` / `COMPLETED`) are managed by the same step listeners
and tasklets that govern the CSV pipeline.

---

## Test strategy

The same three-layer strategy applies:

**Unit** (`TimesheetXmlItemProcessorTest`) — validates the processor in isolation with a
Mockito-mocked `EmployeeRepository`: valid rows produce `TimesheetEntry`, invalid hours /
date / unknown email throw `InvalidTimesheetRowException`. No Spring context, no database.

**Unit** (`PayrollSummaryXmlRowTest`) — verifies the all-args constructor sets all fields
correctly. Useful guard against future field additions that break the constructor call in
the tasklet.

**Integration** (`ImportTimesheetsXmlStepIntegrationTest`) — launches `importTimesheetsXml`
in isolation via `JobLauncherTestUtils.launchStep(...)` against a real Testcontainers
PostgreSQL instance. Asserts that 30 valid rows are written and 3 invalid rows are
rejected.

**E2E** (`MonthlyPayrollXmlJobE2ETest`) — launches the full `monthlyPayrollXmlJob` via
`JobLauncherTestUtils.launchJob(...)`. The sample XML contains rows that exceed the anomaly
threshold, so the job ends in `AWAITING_REVIEW`, which is what the E2E test asserts.

Both XML test classes share the Spring context with the existing CSV test classes, which
means they share the same `JobLauncherTestUtils` singleton. Because `JobLauncherTestUtils`
caches the `@Primary` job (`monthlyPayrollJob`) at context load time, switching to the XML
job in a test requires an explicit `setJob()` call, restored in `@AfterEach`:

```java
@BeforeEach
void setJob() {
    jobLauncherTestUtils.setJob(monthlyPayrollXmlJob);
}

@AfterEach
void restoreJob() {
    jobLauncherTestUtils.setJob(monthlyPayrollJob);
}
```

Without the `@AfterEach` restore, any subsequent CSV test that relies on
`JobLauncherTestUtils` without calling `setJob` would run against the XML job and fail.

---

## Key files

| File | Purpose |
|---|---|
| `src/main/java/.../batch/xmlimportstep/TimesheetXmlItemReaderConfig.java` | `StaxEventItemReader` bean, fragment root element, JAXB unmarshaller |
| `src/main/java/.../batch/xmlimportstep/TimesheetXmlItemProcessor.java` | Validation and transformation, same rules as the CSV processor |
| `src/main/java/.../batch/xmlimportstep/TimesheetXmlSkipListener.java` | Skip tracing to `rejected_timesheet_entries` with XML escaping |
| `src/main/java/.../batch/xmlexportstep/ExportPayrollSummaryXmlTasklet.java` | `StaxEventItemWriter`-backed XML export, `PayrollRun.status = COMPLETED` |
| `src/main/java/.../batch/PayrollXmlJobConfig.java` | `monthlyPayrollXmlJob` and `payrollXmlFinalizeJob` wiring |
| `src/main/java/.../dto/xml/TimesheetXmlRow.java` | JAXB read-side DTO (plain class, not record) |
| `src/main/java/.../dto/xml/PayrollSummaryXmlRow.java` | JAXB write-side DTO (plain class, not record) |
| `src/main/java/.../controller/PayrollXmlController.java` | REST endpoints for the XML pipeline |
| `src/main/resources/sample-data/timesheets-import-sample.xml` | Sample XML input (30 valid + 3 invalid rows) |
| `src/test/java/.../unit/TimesheetXmlItemProcessorTest.java` | Unit tests for the processor |
| `src/test/java/.../unit/PayrollSummaryXmlRowTest.java` | Unit test for the write-side DTO constructor |
| `src/test/java/.../integration/ImportTimesheetsXmlStepIntegrationTest.java` | Step-level integration test |
| `src/test/java/.../e2e/MonthlyPayrollXmlJobE2ETest.java` | End-to-end job test |
