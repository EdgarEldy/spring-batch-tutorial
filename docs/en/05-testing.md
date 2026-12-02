# Testing

Every branch from `feature/timesheet-import` onward delivers all three test layers before
its Pull Request is opened. No branch is considered done with only unit tests.

---

## Three-layer strategy

| Layer | Tool | What it verifies | Location |
|---|---|---|---|
| Unit | JUnit 5 + Mockito | Pure logic without a database or Batch context: payslip gross/net pay computation, CSV row validation rules, anomaly threshold detection | `src/test/.../unit/` |
| Integration | `@SpringBatchTest` + Testcontainers | Individual steps in isolation via `JobLauncherTestUtils.launchStep(...)`: real skip behavior, real persistence, repository constraints | `src/test/.../integration/` |
| E2E | `@SpringBootTest` + `@SpringBatchTest` | Complete `monthlyPayrollJob` runs: happy path, anomaly path, restart semantics | `src/test/.../e2e/` |

`mvn verify` runs all three layers and must pass locally before a task is considered complete.

---

## Unit tests

Unit tests verify pure computation with mocked dependencies, no Spring context.

```java
@Test
void _01_ShouldComputeGrossPayWithOvertimeMultiplier_WhenHoursExceed160() {
    // 200h * 45.00 rate: first 160h normal, 40h at 1.5x
    BigDecimal result = payslipItemProcessor.computeGrossPay(new BigDecimal("200"), new BigDecimal("45.00"));
    BigDecimal expected = new BigDecimal("160").multiply(new BigDecimal("45.00"))
            .add(new BigDecimal("40").multiply(new BigDecimal("67.50")));
    assertThat(result).isEqualByComparingTo(expected);
}
```

Mockito mocks `EmployeeRepository` for processor tests so no database is needed:

```java
when(employeeRepository.findByEmail("alice@example.com"))
    .thenReturn(Optional.of(employee));
```

---

## Integration tests

Integration tests use `@SpringBatchTest` and a real PostgreSQL database started by
Testcontainers. They verify individual steps in isolation.

```java
@SpringBootTest
@SpringBatchTest
@Testcontainers
class ImportTimesheetsIntegrationTest {

    @Autowired
    private JobLauncherTestUtils jobLauncherTestUtils;

    @Test
    void _01_ShouldSkipInvalidRow_WhenHoursExceed24() {
        JobParameters params = new JobParametersBuilder()
            .addLong("payrollRunId", payrollRun.getId())
            .addString("period", "2026-01")
            .toJobParameters();

        JobExecution execution = jobLauncherTestUtils.launchStep("importTimesheets", params);

        assertThat(execution.getStatus()).isEqualTo(BatchStatus.COMPLETED);
        assertThat(rejectedTimesheetEntryRepository.count()).isEqualTo(1L);
    }
}
```

`@SpringBatchTest` registers `StepScopeTestExecutionListener` and
`JobScopeTestExecutionListener` automatically, which makes `@StepScope` beans like
`ExportPayrollSummaryTasklet` (which reads `JobParameters` via late binding) work correctly
in step-scoped test contexts.

---

## E2E tests

E2E tests launch the complete job via `JobLauncherTestUtils.launchJob(params)` and verify
the full flow end to end against a real database.

```java
@Test
void _01_ShouldCompletePayrollRun_WhenNoAnomalies() throws Exception {
    JobParameters params = new JobParametersBuilder()
        .addLong("payrollRunId", payrollRun.getId())
        .addString("period", "2026-01")
        .toJobParameters();

    JobExecution execution = jobLauncherTestUtils.launchJob(params);

    assertThat(execution.getStatus()).isEqualTo(BatchStatus.COMPLETED);
    assertThat(payslipRepository.count()).isGreaterThan(0);
    assertThat(payrollRunRepository.findById(payrollRun.getId()))
        .hasValueSatisfying(run -> assertThat(run.getStatus()).isEqualTo(PayrollRunStatus.COMPLETED));
}
```

The anomaly path test seeds one employee with hours over the threshold, launches the job,
verifies that the run lands in `AWAITING_REVIEW` with no payslips written, then calls the
resume endpoint and verifies that `calculatePayslips` and `exportPayrollSummary` run and
produce the expected output.

---

## Testcontainers setup

All integration and E2E tests share a single PostgreSQL container per test class using
Testcontainers' `@Container` with `@DynamicPropertySource`:

```java
@Container
static PostgreSQLContainer<?> postgres =
    new PostgreSQLContainer<>("postgres:16")
        .withDatabaseName("spring_batch_db")
        .withUsername("spring_batch_db")
        .withPassword("123456");

@DynamicPropertySource
static void configureProperties(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", postgres::getJdbcUrl);
    registry.add("spring.datasource.username", postgres::getUsername);
    registry.add("spring.datasource.password", postgres::getPassword);
}
```

Testcontainers is used instead of an embedded H2 database because Spring Batch's metadata
schema and sequence semantics are PostgreSQL-specific. Testing against H2 would validate
different database behavior.

---

## Test naming convention

Every test method at every layer uses the `_NN_ShouldOutcome_WhenCondition` pattern:

```java
void _01_ShouldFlagEmployeeForReview_WhenHoursExceedAnomalyThreshold() { ... }
void _02_ShouldProceedToCalculation_WhenAllHoursAreWithinThreshold() { ... }
```

`NN` is a two-digit zero-padded sequence number restarting at `_01_` in each class. JUnit
does not enforce execution order on this, it is kept consistent by convention. This pattern
applies to test methods only, not to `@BeforeEach` or `@AfterEach` helpers.
