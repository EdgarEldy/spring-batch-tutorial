package com.edgareldy.springbatchtutorial.service.impl;

import com.edgareldy.springbatchtutorial.entity.PayrollRun;
import com.edgareldy.springbatchtutorial.service.PayrollXmlJobLauncherService;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.job.parameters.InvalidJobParametersException;
import org.springframework.batch.core.job.parameters.JobParameters;
import org.springframework.batch.core.job.parameters.JobParametersBuilder;
import org.springframework.batch.core.launch.JobExecutionAlreadyRunningException;
import org.springframework.batch.core.launch.JobInstanceAlreadyCompleteException;
import org.springframework.batch.core.launch.JobOperator;
import org.springframework.batch.core.launch.JobRestartException;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

/**
 * Default {@link PayrollXmlJobLauncherService} implementation, launching
 * {@code monthlyPayrollXmlJob} and {@code payrollXmlFinalizeJob} through
 * Spring Batch's {@link JobOperator}. Each call builds {@code JobParameters}
 * from the {@link PayrollRun}'s own id and its period; the two {@code Job}
 * beans are distinctly named, so a {@code payrollRunId}/{@code period} pair
 * used to launch both never collides in the {@code JobRepository} even when
 * the parameter values are identical.
 * <p>
 * Both {@code Job} constructor parameters are {@code @Qualifier}-annotated
 * by bean name: {@code monthlyPayrollJob} is {@code @Primary} in the context,
 * so without an explicit qualifier here, Spring's autowiring would silently
 * inject that bean for every {@code Job} parameter instead of the XML jobs.
 * <p>
 * Created by Edgar Muhamyangabo on 12/2/26
 * Author : Edgar Muhamyangabo
 * Date : 12/2/26
 * Project : spring-batch-tutorial
 */
@Service
public class PayrollXmlJobLauncherServiceImpl implements PayrollXmlJobLauncherService {

    private final JobOperator jobOperator;
    private final Job monthlyPayrollXmlJob;
    private final Job payrollXmlFinalizeJob;

    public PayrollXmlJobLauncherServiceImpl(
            JobOperator jobOperator,
            @Qualifier("monthlyPayrollXmlJob") Job monthlyPayrollXmlJob,
            @Qualifier("payrollXmlFinalizeJob") Job payrollXmlFinalizeJob) {
        this.jobOperator = jobOperator;
        this.monthlyPayrollXmlJob = monthlyPayrollXmlJob;
        this.payrollXmlFinalizeJob = payrollXmlFinalizeJob;
    }

    @Override
    public JobExecution launchMonthlyPayrollXmlJob(PayrollRun payrollRun) {
        try {
            return jobOperator.start(monthlyPayrollXmlJob, toJobParameters(payrollRun));
        } catch (JobExecutionAlreadyRunningException | JobRestartException
                 | JobInstanceAlreadyCompleteException | InvalidJobParametersException ex) {
            throw new IllegalStateException(
                    "Unable to launch monthlyPayrollXmlJob for payrollRunId=" + payrollRun.getId(), ex);
        }
    }

    @Override
    public JobExecution launchPayrollXmlFinalizeJob(PayrollRun payrollRun) {
        try {
            return jobOperator.start(payrollXmlFinalizeJob, toJobParameters(payrollRun));
        } catch (JobExecutionAlreadyRunningException | JobRestartException
                 | JobInstanceAlreadyCompleteException | InvalidJobParametersException ex) {
            throw new IllegalStateException(
                    "Unable to launch payrollXmlFinalizeJob for payrollRunId=" + payrollRun.getId(), ex);
        }
    }

    private JobParameters toJobParameters(PayrollRun payrollRun) {
        return new JobParametersBuilder()
                .addLong("payrollRunId", payrollRun.getId())
                .addString("period", toPeriod(payrollRun))
                .toJobParameters();
    }

    private String toPeriod(PayrollRun payrollRun) {
        return String.format("%04d-%02d", payrollRun.getPeriodYear(), payrollRun.getPeriodMonth());
    }
}
