package com.edgareldy.springbatchtutorial.dto.xml;

import jakarta.xml.bind.annotation.XmlAccessType;
import jakarta.xml.bind.annotation.XmlAccessorType;
import jakarta.xml.bind.annotation.XmlRootElement;
import java.math.BigDecimal;

/**
 * JAXB-annotated DTO representing one {@code <payrollEntry>} XML element
 * written to the XML payroll summary file by
 * {@code ExportPayrollSummaryXmlTasklet}: built from a
 * {@code PayrollSummaryRow} projection returned by
 * {@code PayslipRepository.findSummaryByPayrollRunId}. Uses a plain class
 * rather than a record because JAXB requires a public no-argument constructor
 * for marshalling.
 * <p>
 * Created by Edgar Muhamyangabo on 12/2/26
 * Author : Edgar Muhamyangabo
 * Date : 12/2/26
 * Project : spring-batch-tutorial
 */
@XmlRootElement(name = "payrollEntry")
@XmlAccessorType(XmlAccessType.FIELD)
public class PayrollSummaryXmlRow {

    private Long employeeId;
    private String firstName;
    private String lastName;
    private String email;
    private String department;
    private BigDecimal totalHours;
    private BigDecimal grossPay;
    private BigDecimal deductions;
    private BigDecimal netPay;

    /** Required by JAXB for marshalling. */
    public PayrollSummaryXmlRow() {
    }

    public PayrollSummaryXmlRow(
            Long employeeId,
            String firstName,
            String lastName,
            String email,
            String department,
            BigDecimal totalHours,
            BigDecimal grossPay,
            BigDecimal deductions,
            BigDecimal netPay) {
        this.employeeId = employeeId;
        this.firstName = firstName;
        this.lastName = lastName;
        this.email = email;
        this.department = department;
        this.totalHours = totalHours;
        this.grossPay = grossPay;
        this.deductions = deductions;
        this.netPay = netPay;
    }

    public Long getEmployeeId() {
        return employeeId;
    }

    public String getFirstName() {
        return firstName;
    }

    public String getLastName() {
        return lastName;
    }

    public String getEmail() {
        return email;
    }

    public String getDepartment() {
        return department;
    }

    public BigDecimal getTotalHours() {
        return totalHours;
    }

    public BigDecimal getGrossPay() {
        return grossPay;
    }

    public BigDecimal getDeductions() {
        return deductions;
    }

    public BigDecimal getNetPay() {
        return netPay;
    }
}
