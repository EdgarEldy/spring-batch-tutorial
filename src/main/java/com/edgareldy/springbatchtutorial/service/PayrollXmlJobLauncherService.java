package com.edgareldy.springbatchtutorial.service;

import com.edgareldy.springbatchtutorial.entity.PayrollRun;
import org.springframework.batch.core.job.JobExecution;

/**
 * Contract for launching {@code monthlyPayrollXmlJob} and
 * {@code payrollXmlFinalizeJob} for a given {@link PayrollRun}. Implemented
 * by {@code PayrollXmlJobLauncherServiceImpl}. Mirrors
 * {@link PayrollJobLauncherService} for the XML processing pipeline.
 * <p>
 * Created by Edgar Muhamyangabo on 12/2/26
 * Author : Edgar Muhamyangabo
 * Date : 12/2/26
 * Project : spring-batch-tutorial
 */
public interface PayrollXmlJobLauncherService {

    /**
     * Launches {@code monthlyPayrollXmlJob} with {@code payrollRunId} and
     * {@code period} as identifying {@code JobParameters}, so every run gets
     * its own, non-colliding {@code JobInstance}.
     */
    JobExecution launchMonthlyPayrollXmlJob(PayrollRun payrollRun);

    /**
     * Launches {@code payrollXmlFinalizeJob} to resume a {@link PayrollRun}
     * once a human has cleared its anomaly out-of-band. Uses the same
     * {@code payrollRunId}/{@code period} values as the original
     * {@code monthlyPayrollXmlJob} launch, but under a distinctly named
     * {@code Job}, so it never collides with that earlier {@code JobInstance}
     * in the {@code JobRepository}.
     */
    JobExecution launchPayrollXmlFinalizeJob(PayrollRun payrollRun);
}
