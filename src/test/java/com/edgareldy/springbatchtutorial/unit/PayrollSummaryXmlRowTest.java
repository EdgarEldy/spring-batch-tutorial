package com.edgareldy.springbatchtutorial.unit;

import static org.assertj.core.api.Assertions.assertThat;

import com.edgareldy.springbatchtutorial.dto.xml.PayrollSummaryXmlRow;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

/**
 * Verifies that {@link PayrollSummaryXmlRow}'s all-args constructor correctly
 * initialises every field and that each getter returns the value that was
 * passed in: since the class is a plain JAXB-annotated DTO with no logic
 * beyond storage, this single test covers the full contract without a Spring
 * context or a database.
 * <p>
 * Created by Edgar Muhamyangabo on 12/2/26
 * Author : Edgar Muhamyangabo
 * Date : 12/2/26
 * Project : spring-batch-tutorial
 */
class PayrollSummaryXmlRowTest {

    @Test
    void _01_ShouldPreserveAllFields_WhenConstructedWithAllArgs() {
        Long employeeId = 42L;
        String firstName = "Alice";
        String lastName = "Martin";
        String email = "alice.martin@example.com";
        String department = "Engineering";
        BigDecimal totalHours = new BigDecimal("160.00");
        BigDecimal grossPay = new BigDecimal("7200.00");
        BigDecimal deductions = new BigDecimal("1080.00");
        BigDecimal netPay = new BigDecimal("6120.00");

        PayrollSummaryXmlRow row = new PayrollSummaryXmlRow(
                employeeId, firstName, lastName, email, department,
                totalHours, grossPay, deductions, netPay);

        assertThat(row.getEmployeeId()).isEqualTo(employeeId);
        assertThat(row.getFirstName()).isEqualTo(firstName);
        assertThat(row.getLastName()).isEqualTo(lastName);
        assertThat(row.getEmail()).isEqualTo(email);
        assertThat(row.getDepartment()).isEqualTo(department);
        assertThat(row.getTotalHours()).isEqualByComparingTo(totalHours);
        assertThat(row.getGrossPay()).isEqualByComparingTo(grossPay);
        assertThat(row.getDeductions()).isEqualByComparingTo(deductions);
        assertThat(row.getNetPay()).isEqualByComparingTo(netPay);
    }
}
