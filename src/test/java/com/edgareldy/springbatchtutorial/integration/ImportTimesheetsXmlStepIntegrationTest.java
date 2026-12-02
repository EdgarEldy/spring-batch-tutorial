package com.edgareldy.springbatchtutorial.integration;

import static org.assertj.core.api.Assertions.assertThat;

import com.edgareldy.springbatchtutorial.e2e.PostgresTestcontainerConfiguration;
import com.edgareldy.springbatchtutorial.entity.PayrollRun;
import com.edgareldy.springbatchtutorial.entity.PayrollRunStatus;
import com.edgareldy.springbatchtutorial.entity.RejectedTimesheetEntry;
import com.edgareldy.springbatchtutorial.repository.PayrollRunRepository;
import com.edgareldy.springbatchtutorial.repository.RejectedTimesheetEntryRepository;
import com.edgareldy.springbatchtutorial.repository.TimesheetEntryRepository;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.ExitStatus;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.job.parameters.JobParameters;
import org.springframework.batch.core.job.parameters.JobParametersBuilder;
import org.springframework.batch.core.step.StepExecution;
import org.springframework.batch.test.JobLauncherTestUtils;
import org.springframework.batch.test.context.SpringBatchTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

/**
 * Runs the {@code importTimesheetsXml} step in isolation via
 * {@code JobLauncherTestUtils.launchStep} against a real PostgreSQL instance
 * (Testcontainers) and the real sample XML
 * ({@code sample-data/timesheets-import-sample.xml}), seeded with a real
 * {@link PayrollRun} row up front to satisfy
 * {@code rejected_timesheet_entries.payroll_run_id}'s NOT NULL foreign key.
 * Verifies that all 30 valid fragments land in {@code timesheet_entries} and
 * that the three known-invalid rows (hoursWorked = 0.00, hoursWorked = 25.00,
 * unknown employee email) land in {@code rejected_timesheet_entries} with the
 * right reason, linked to the run that produced them. Uses a dedicated period
 * (2031-09) so this test's {@link PayrollRun} never collides with the
 * 2026-08 runs created by the CSV test suite.
 * <p>
 * Created by Edgar Muhamyangabo on 12/2/26
 * Author : Edgar Muhamyangabo
 * Date : 12/2/26
 * Project : spring-batch-tutorial
 */
@ActiveProfiles("test")
@Import(PostgresTestcontainerConfiguration.class)
@SpringBatchTest
@SpringBootTest
class ImportTimesheetsXmlStepIntegrationTest {

    // 30 of the 33 fragments in the sample XML are valid:
    // Alice x5, Bob x5, Carla x4, Emma x3, David x13 (all at 24h which is
    // the maximum allowed). The 3 invalid ones mirror the CSV: David at 0h,
    // David at 25h, and an unknown.employee email.
    private static final int EXPECTED_VALID_ROWS = 30;
    private static final int EXPECTED_REJECTED_ROWS = 3;
    private static final int EXPECTED_READ_COUNT = 33;

    @Autowired
    private JobLauncherTestUtils jobLauncherTestUtils;

    @Autowired
    @Qualifier("monthlyPayrollXmlJob")
    private Job monthlyPayrollXmlJob;

    @Autowired
    @Qualifier("monthlyPayrollJob")
    private Job monthlyPayrollJob;

    @Autowired
    private PayrollRunRepository payrollRunRepository;

    @BeforeEach
    void setJob() {
        // launchStep searches for the step within the configured job: override
        // the @Primary job so the lookup finds importTimesheetsXml.
        jobLauncherTestUtils.setJob(monthlyPayrollXmlJob);
    }

    @AfterEach
    void restoreJob() {
        // The JobLauncherTestUtils bean is shared across the whole Spring
        // context (all @SpringBootTest classes in the same Surefire fork share
        // one cached context). Restore the @Primary job after each test so
        // that other test classes that rely on monthlyPayrollJob find the right
        // one and do not need to know that this class swapped it.
        jobLauncherTestUtils.setJob(monthlyPayrollJob);
    }

    @Autowired
    private TimesheetEntryRepository timesheetEntryRepository;

    @Autowired
    private RejectedTimesheetEntryRepository rejectedTimesheetEntryRepository;

    @Test
    void _01_ShouldImportValidFragments_WhenXmlFileContainsValidAndInvalidRows() throws Exception {
        PayrollRun payrollRun = createStartedPayrollRun();
        long validRowsBefore = timesheetEntryRepository.count();

        JobExecution execution = jobLauncherTestUtils.launchStep(
                "importTimesheetsXml", jobParametersFor(payrollRun));

        assertThat(execution.getExitStatus()).isEqualTo(ExitStatus.COMPLETED);
        assertThat(timesheetEntryRepository.count() - validRowsBefore).isEqualTo(EXPECTED_VALID_ROWS);

        assertThat(execution.getStepExecutions()).hasSize(1);
        StepExecution stepExecution = execution.getStepExecutions().iterator().next();
        assertThat(stepExecution.getStatus()).isEqualTo(BatchStatus.COMPLETED);
        assertThat(stepExecution.getReadCount()).isEqualTo(EXPECTED_READ_COUNT);
        assertThat(stepExecution.getWriteCount()).isEqualTo(EXPECTED_VALID_ROWS);
        assertThat(stepExecution.getSkipCount()).isEqualTo(EXPECTED_REJECTED_ROWS);
        assertThat(stepExecution.getProcessSkipCount()).isEqualTo(EXPECTED_REJECTED_ROWS);
        assertThat(stepExecution.getReadSkipCount()).isZero();
        assertThat(stepExecution.getWriteSkipCount()).isZero();

        List<RejectedTimesheetEntry> rejectedForThisRun = rejectedTimesheetEntryRepository.findAll().stream()
                .filter(r -> r.getPayrollRun().getId().equals(payrollRun.getId()))
                .toList();

        assertThat(rejectedForThisRun).hasSize(EXPECTED_REJECTED_ROWS);
        assertThat(rejectedForThisRun)
                .anySatisfy(rejected -> {
                    assertThat(rejected.getRawLine()).contains("<email>david.chen@example.com</email>");
                    assertThat(rejected.getRawLine()).contains("<hoursWorked>0.00</hoursWorked>");
                    assertThat(rejected.getReason()).contains("hoursWorked must be > 0 and <= 24");
                })
                .anySatisfy(rejected -> {
                    assertThat(rejected.getRawLine()).contains("<email>david.chen@example.com</email>");
                    assertThat(rejected.getRawLine()).contains("<hoursWorked>25.00</hoursWorked>");
                    assertThat(rejected.getReason()).contains("hoursWorked must be > 0 and <= 24");
                })
                .anySatisfy(rejected -> {
                    assertThat(rejected.getRawLine()).contains("<email>unknown.employee@example.com</email>");
                    assertThat(rejected.getReason()).contains("Unknown employee email");
                });
    }

    private PayrollRun createStartedPayrollRun() {
        PayrollRun payrollRun = new PayrollRun();
        // Period 2031-09 is dedicated to this test class so its PayrollRun
        // never collides with the 2026-08 runs of the CSV-based test suite.
        payrollRun.setPeriodMonth(9);
        payrollRun.setPeriodYear(2031);
        payrollRun.setStatus(PayrollRunStatus.STARTED);
        payrollRun.setStartedAt(LocalDateTime.now());
        return payrollRunRepository.save(payrollRun);
    }

    private JobParameters jobParametersFor(PayrollRun payrollRun) {
        return new JobParametersBuilder()
                .addLong("payrollRunId", payrollRun.getId())
                .addString("period", payrollRun.getPeriodYear() + "-" + String.format("%02d", payrollRun.getPeriodMonth()))
                .toJobParameters();
    }
}
