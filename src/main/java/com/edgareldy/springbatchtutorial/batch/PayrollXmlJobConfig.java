package com.edgareldy.springbatchtutorial.batch;

import com.edgareldy.springbatchtutorial.batch.decision.AnomalyReviewDecider;
import com.edgareldy.springbatchtutorial.batch.importstep.ImportStepExecutionListener;
import com.edgareldy.springbatchtutorial.batch.importstep.TimesheetItemWriter;
import com.edgareldy.springbatchtutorial.batch.xmlexportstep.ExportPayrollSummaryXmlTasklet;
import com.edgareldy.springbatchtutorial.batch.xmlimportstep.TimesheetXmlItemProcessor;
import com.edgareldy.springbatchtutorial.batch.xmlimportstep.TimesheetXmlSkipListener;
import com.edgareldy.springbatchtutorial.dto.xml.TimesheetXmlRow;
import com.edgareldy.springbatchtutorial.entity.TimesheetEntry;
import com.edgareldy.springbatchtutorial.exception.InvalidTimesheetRowException;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.Step;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.infrastructure.item.xml.StaxEventItemReader;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * Assembles the XML-flavour payroll jobs: {@code importTimesheetsXml}
 * (chunk-oriented step reading XML fragments via {@code StaxEventItemReader},
 * validating with {@code TimesheetXmlItemProcessor}, and persisting with the
 * shared {@code TimesheetItemWriter}), {@code exportPayrollSummaryXml}
 * (tasklet that writes the summary as an XML document), and two jobs -
 * {@code monthlyPayrollXmlJob} (full XML pipeline with the same conditional
 * flow as {@code monthlyPayrollJob}) and {@code payrollXmlFinalizeJob} (resume
 * path after anomaly clearance). Reuses the shared
 * {@code aggregateHoursPerEmployee}, {@code flagForReview},
 * {@code calculatePayslips}, and {@code anomalyReviewDecider} beans from
 * {@code PayrollJobConfig}.
 * <p>
 * Created by Edgar Muhamyangabo on 12/2/26
 * Author : Edgar Muhamyangabo
 * Date : 12/2/26
 * Project : spring-batch-tutorial
 */
@Configuration
public class PayrollXmlJobConfig {

    @Value("${payroll.import.chunk-size}")
    private int importChunkSize;

    @Value("${payroll.import.skip-limit}")
    private int importSkipLimit;

    @Bean
    public Step importTimesheetsXml(
            JobRepository jobRepository,
            PlatformTransactionManager transactionManager,
            StaxEventItemReader<TimesheetXmlRow> timesheetXmlItemReader,
            TimesheetXmlItemProcessor timesheetXmlItemProcessor,
            TimesheetItemWriter timesheetItemWriter,
            TimesheetXmlSkipListener timesheetXmlSkipListener,
            ImportStepExecutionListener importStepExecutionListener) {
        return new StepBuilder("importTimesheetsXml", jobRepository)
                .<TimesheetXmlRow, TimesheetEntry>chunk(importChunkSize)
                .reader(timesheetXmlItemReader)
                .processor(timesheetXmlItemProcessor)
                .writer(timesheetItemWriter)
                .transactionManager(transactionManager)
                .faultTolerant()
                .skipLimit(importSkipLimit)
                .skip(InvalidTimesheetRowException.class)
                .skipListener(timesheetXmlSkipListener)
                .listener(importStepExecutionListener)
                .build();
    }

    @Bean
    public Step exportPayrollSummaryXml(
            JobRepository jobRepository,
            PlatformTransactionManager transactionManager,
            ExportPayrollSummaryXmlTasklet exportPayrollSummaryXmlTasklet) {
        return new StepBuilder("exportPayrollSummaryXml", jobRepository)
                .tasklet(exportPayrollSummaryXmlTasklet, transactionManager)
                .build();
    }

    /**
     * Full XML payroll pipeline: same conditional flow as
     * {@code monthlyPayrollJob} but reading from an XML source. Not annotated
     * {@code @Primary} because {@code monthlyPayrollJob} in
     * {@code PayrollJobConfig} already holds that role.
     */
    @Bean
    public Job monthlyPayrollXmlJob(
            JobRepository jobRepository,
            Step importTimesheetsXml,
            Step aggregateHoursPerEmployee,
            AnomalyReviewDecider anomalyReviewDecider,
            Step flagForReview,
            Step calculatePayslips,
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

    /**
     * Resumes a {@code PayrollRun} that a human has cleared out of
     * {@code AWAITING_REVIEW} when that run was started via the XML pipeline:
     * reuses the same {@code calculatePayslips} step and writes the XML
     * summary via {@code exportPayrollSummaryXml}. A distinct job name means
     * a resume launch never collides with the original run's
     * {@code monthlyPayrollXmlJob} instance in the {@code JobRepository}.
     */
    @Bean
    public Job payrollXmlFinalizeJob(
            JobRepository jobRepository,
            Step calculatePayslips,
            Step exportPayrollSummaryXml) {
        return new JobBuilder("payrollXmlFinalizeJob", jobRepository)
                .start(calculatePayslips)
                .next(exportPayrollSummaryXml)
                .build();
    }
}
