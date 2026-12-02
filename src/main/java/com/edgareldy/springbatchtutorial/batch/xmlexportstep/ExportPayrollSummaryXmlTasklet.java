package com.edgareldy.springbatchtutorial.batch.xmlexportstep;

import com.edgareldy.springbatchtutorial.dto.csv.PayrollSummaryRow;
import com.edgareldy.springbatchtutorial.dto.xml.PayrollSummaryXmlRow;
import com.edgareldy.springbatchtutorial.entity.PayrollRun;
import com.edgareldy.springbatchtutorial.entity.PayrollRunStatus;
import com.edgareldy.springbatchtutorial.repository.PayrollRunRepository;
import com.edgareldy.springbatchtutorial.repository.PayslipRepository;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.batch.core.configuration.annotation.StepScope;
import org.springframework.batch.core.scope.context.ChunkContext;
import org.springframework.batch.core.step.StepContribution;
import org.springframework.batch.core.step.tasklet.Tasklet;
import org.springframework.batch.infrastructure.item.Chunk;
import org.springframework.batch.infrastructure.item.ExecutionContext;
import org.springframework.batch.infrastructure.item.xml.StaxEventItemWriter;
import org.springframework.batch.infrastructure.item.xml.builder.StaxEventItemWriterBuilder;
import org.springframework.batch.infrastructure.repeat.RepeatStatus;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.oxm.jaxb.Jaxb2Marshaller;
import org.springframework.stereotype.Component;

/**
 * Final step of {@code monthlyPayrollXmlJob}/{@code payrollXmlFinalizeJob}:
 * reads {@code Payslip}/{@code Employee} rows for the current run via
 * {@link PayslipRepository#findSummaryByPayrollRunId(Long)}, converts them to
 * {@link PayrollSummaryXmlRow}, and writes the whole result as a
 * {@code <payrollSummary>} XML document in a single
 * {@code StaxEventItemWriter}-backed pass. This is a {@code Tasklet} rather
 * than a chunk-oriented step for the same reason as
 * {@code ExportPayrollSummaryTasklet}: the query is a single grouped join and
 * the file is written as one block. On success, sets the business-level
 * {@link PayrollRun#setStatus(PayrollRunStatus) PayrollRun.status} to
 * {@code COMPLETED} and stamps {@code completedAt}.
 * <p>
 * Created by Edgar Muhamyangabo on 12/2/26
 * Author : Edgar Muhamyangabo
 * Date : 12/2/26
 * Project : spring-batch-tutorial
 */
@Component
@StepScope
public class ExportPayrollSummaryXmlTasklet implements Tasklet {

    private static final Logger log = LoggerFactory.getLogger(ExportPayrollSummaryXmlTasklet.class);

    private final PayslipRepository payslipRepository;
    private final PayrollRunRepository payrollRunRepository;
    private final Long payrollRunId;
    private final String period;
    private final String outputDir;
    private final Jaxb2Marshaller marshaller;

    public ExportPayrollSummaryXmlTasklet(
            PayslipRepository payslipRepository,
            PayrollRunRepository payrollRunRepository,
            @Value("#{jobParameters['payrollRunId']}") Long payrollRunId,
            @Value("#{jobParameters['period']}") String period,
            @Value("${payroll.xml-export.output-dir}") String outputDir) throws Exception {
        this.payslipRepository = payslipRepository;
        this.payrollRunRepository = payrollRunRepository;
        this.payrollRunId = payrollRunId;
        this.period = period;
        this.outputDir = outputDir;
        // Initialised once per bean lifecycle (this bean is @StepScope, so once
        // per step execution) rather than on every writeSummaryFile call,
        // avoiding repeated JAXBContext construction.
        this.marshaller = new Jaxb2Marshaller();
        this.marshaller.setClassesToBeBound(PayrollSummaryXmlRow.class);
        this.marshaller.afterPropertiesSet();
    }

    @Override
    public RepeatStatus execute(StepContribution contribution, ChunkContext chunkContext) throws Exception {
        List<PayrollSummaryRow> summaryRows = payslipRepository.findSummaryByPayrollRunId(payrollRunId);

        List<PayrollSummaryXmlRow> xmlRows = summaryRows.stream()
                .map(r -> new PayrollSummaryXmlRow(
                        r.employeeId(), r.firstName(), r.lastName(),
                        r.email(), r.department(),
                        r.totalHours(), r.grossPay(), r.deductions(), r.netPay()))
                .toList();

        Path summaryFile = writeSummaryFile(xmlRows);

        PayrollRun payrollRun = payrollRunRepository.getReferenceById(payrollRunId);
        payrollRun.setStatus(PayrollRunStatus.COMPLETED);
        payrollRun.setCompletedAt(LocalDateTime.now());
        payrollRunRepository.save(payrollRun);

        log.info("exportPayrollSummaryXml summary: payrollRunId={}, rows={}, file={}",
                payrollRunId, xmlRows.size(), summaryFile);

        return RepeatStatus.FINISHED;
    }

    /**
     * Builds and drives a {@code StaxEventItemWriter} by hand ({@code open}/
     * {@code write}/{@code close}) rather than wiring it as the step's
     * {@code ItemWriter}: the whole result set is written in a single call,
     * consistent with this step being a {@code Tasklet} rather than a
     * chunk-oriented step.
     */
    private Path writeSummaryFile(List<PayrollSummaryXmlRow> xmlRows) throws Exception {
        Path directory = Path.of(outputDir);
        Files.createDirectories(directory);
        Path summaryFile = directory.resolve("payroll-summary-" + period + ".xml");

        StaxEventItemWriter<PayrollSummaryXmlRow> writer = new StaxEventItemWriterBuilder<PayrollSummaryXmlRow>()
                .name("payrollSummaryXmlItemWriter")
                .resource(new FileSystemResource(summaryFile))
                .marshaller(marshaller)
                .rootTagName("payrollSummary")
                // Overwrites any file left behind by a previous attempt for the
                // same period, keeping the export idempotent.
                .overwriteOutput(true)
                .build();

        writer.open(new ExecutionContext());
        try {
            writer.write(new Chunk<>(xmlRows));
        } finally {
            writer.close();
        }

        return summaryFile;
    }
}
