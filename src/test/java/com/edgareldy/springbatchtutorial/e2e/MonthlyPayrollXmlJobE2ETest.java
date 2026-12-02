package com.edgareldy.springbatchtutorial.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import com.edgareldy.springbatchtutorial.entity.PayrollRun;
import com.edgareldy.springbatchtutorial.entity.PayrollRunStatus;
import com.edgareldy.springbatchtutorial.repository.PayrollRunRepository;
import com.edgareldy.springbatchtutorial.repository.PayslipRepository;
import java.nio.file.Path;
import java.time.LocalDateTime;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.batch.core.BatchStatus;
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
import org.springframework.test.context.TestPropertySource;

/**
 * Runs {@code monthlyPayrollXmlJob} end to end via
 * {@code JobLauncherTestUtils.launchJob} against a real PostgreSQL instance
 * (Testcontainers) and the real sample XML
 * ({@code sample-data/timesheets-import-sample.xml}). The XML contains the
 * same David Chen data as the CSV - 13 days at 24h (312h total, above the
 * 300h/month anomaly threshold) - so the job is correctly expected to route
 * through {@code aggregateHoursPerEmployee} to {@code flagForReview}, stop
 * there, and leave {@code PayrollRun.status} at {@code AWAITING_REVIEW} with
 * no payslips and no XML summary file. This is the same routing decision
 * verified for the CSV path in {@link MonthlyPayrollJobE2ETest}.
 * <p>
 * Uses period 2026-08 because the XML fragments carry 2026-08-xx work dates:
 * the aggregation query joins {@code timesheet_entries} with the
 * {@code PayrollRun}'s {@code period_year}/{@code period_month}, so using any
 * other period would cause the aggregation to find zero entries and route the
 * job straight to {@code calculatePayslips} instead. David Chen's accumulated
 * 2026-08 hours only grow as more tests import the same XML into the same
 * period, so the anomaly routing is guaranteed regardless of test execution
 * order.
 * <p>
 * {@code @SpringBatchTest} configures {@code JobLauncherTestUtils} for
 * {@code monthlyPayrollJob} (the {@code @Primary} job); {@code setJob} in
 * {@code @BeforeEach} overrides that to point to {@code monthlyPayrollXmlJob}
 * before each invocation of {@code launchJob}.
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
@TestPropertySource(properties = "payroll.xml-export.output-dir=target/test-output/monthly-payroll-xml-job-e2e")
class MonthlyPayrollXmlJobE2ETest {

    private static final String PERIOD = "2026-08";
    private static final Path OUTPUT_DIR = Path.of("target", "test-output", "monthly-payroll-xml-job-e2e");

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

    @Autowired
    private PayslipRepository payslipRepository;

    @BeforeEach
    void setJob() {
        // Override the @Primary job (monthlyPayrollJob) auto-wired by
        // @SpringBatchTest so that launchJob() runs the XML pipeline.
        jobLauncherTestUtils.setJob(monthlyPayrollXmlJob);
    }

    @AfterEach
    void restoreJob() {
        // The JobLauncherTestUtils bean is shared across the whole Spring
        // context. Restore the @Primary job after each test so that other test
        // classes relying on monthlyPayrollJob find the right one without
        // needing to know that this class swapped it.
        jobLauncherTestUtils.setJob(monthlyPayrollJob);
    }

    @Test
    void _01_ShouldFlagForReview_WhenXmlContainsDavidChensAnomalyHours() throws Exception {
        PayrollRun payrollRun = createStartedPayrollRun();
        JobParameters jobParameters = jobParametersFor(payrollRun);

        JobExecution execution = jobLauncherTestUtils.launchJob(jobParameters);

        assertThat(execution.getStatus()).isEqualTo(BatchStatus.COMPLETED);
        assertThat(execution.getExitStatus().getExitCode()).isEqualTo("COMPLETED");

        assertThat(execution.getStepExecutions()).hasSize(3);
        assertThat(execution.getStepExecutions())
                .extracting(StepExecution::getStepName)
                .containsExactlyInAnyOrder(
                        "importTimesheetsXml", "aggregateHoursPerEmployee", "flagForReview");
        assertThat(execution.getStepExecutions())
                .extracting(StepExecution::getStatus)
                .containsOnly(BatchStatus.COMPLETED);

        PayrollRun reloaded = payrollRunRepository.findById(payrollRun.getId()).orElseThrow();
        assertThat(reloaded.getStatus()).isEqualTo(PayrollRunStatus.AWAITING_REVIEW);

        long payslipsForThisRun = payslipRepository.findAll().stream()
                .filter(payslip -> payslip.getPayrollRun().getId().equals(payrollRun.getId()))
                .count();
        assertThat(payslipsForThisRun).isZero();

        // exportPayrollSummaryXml is never reached when the job routes to
        // flagForReview, so no XML summary file should exist for this run.
        assertThat(OUTPUT_DIR.resolve("payroll-summary-" + PERIOD + ".xml")).doesNotExist();
    }

    private PayrollRun createStartedPayrollRun() {
        PayrollRun payrollRun = new PayrollRun();
        payrollRun.setPeriodMonth(8);
        payrollRun.setPeriodYear(2026);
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
