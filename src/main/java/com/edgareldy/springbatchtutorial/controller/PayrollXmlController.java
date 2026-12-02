package com.edgareldy.springbatchtutorial.controller;

import com.edgareldy.springbatchtutorial.dto.batch.PayrollRunResponse;
import com.edgareldy.springbatchtutorial.dto.common.ApiResponse;
import com.edgareldy.springbatchtutorial.dto.batch.CreatePayrollRunRequest;
import com.edgareldy.springbatchtutorial.entity.PayrollRun;
import com.edgareldy.springbatchtutorial.service.PayrollRunService;
import com.edgareldy.springbatchtutorial.service.PayrollXmlJobLauncherService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Exposes the XML payroll run lifecycle: creating a run and launching
 * {@code monthlyPayrollXmlJob} (which reads timesheets from an XML file
 * instead of a CSV file), and resuming a run flagged
 * {@code AWAITING_REVIEW} by launching {@code payrollXmlFinalizeJob}.
 * Mirrors {@link PayrollController} endpoint-for-endpoint, demonstrating
 * that swapping the input format from CSV to XML is entirely contained in
 * the batch layer: the business logic (aggregation, calculation, anomaly
 * detection) and the REST surface are unchanged.
 * <p>
 * Created by Edgar Muhamyangabo on 12/2/26
 * Author : Edgar Muhamyangabo
 * Date : 12/2/26
 * Project : spring-batch-tutorial
 */
@RestController
@RequestMapping("/api/v1/payroll/xml/runs")
public class PayrollXmlController {

    private final PayrollRunService payrollRunService;
    private final PayrollXmlJobLauncherService payrollXmlJobLauncherService;

    public PayrollXmlController(
            PayrollRunService payrollRunService,
            PayrollXmlJobLauncherService payrollXmlJobLauncherService) {
        this.payrollRunService = payrollRunService;
        this.payrollXmlJobLauncherService = payrollXmlJobLauncherService;
    }

    @PostMapping
    public ResponseEntity<ApiResponse<PayrollRunResponse>> createRun(
            @Valid @RequestBody CreatePayrollRunRequest request) {
        PayrollRun payrollRun = payrollRunService.createRun(request.periodMonth(), request.periodYear());
        payrollXmlJobLauncherService.launchMonthlyPayrollXmlJob(payrollRun);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.success(toResponse(payrollRun), "Payroll run created and monthlyPayrollXmlJob launched"));
    }

    @PostMapping("/{id}/resume")
    public ResponseEntity<ApiResponse<PayrollRunResponse>> resumeRun(@PathVariable Long id) {
        PayrollRun payrollRun = payrollRunService.resumeRun(id);
        payrollXmlJobLauncherService.launchPayrollXmlFinalizeJob(payrollRun);
        return ResponseEntity.ok(
                ApiResponse.success(toResponse(payrollRun), "Payroll run resumed and payrollXmlFinalizeJob launched"));
    }

    private PayrollRunResponse toResponse(PayrollRun payrollRun) {
        return new PayrollRunResponse(
                payrollRun.getId(),
                payrollRun.getPeriodMonth(),
                payrollRun.getPeriodYear(),
                payrollRun.getStatus(),
                payrollRun.getStartedAt(),
                payrollRun.getCompletedAt());
    }
}
