package com.edgareldy.springbatchtutorial.unit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.edgareldy.springbatchtutorial.batch.xmlimportstep.TimesheetXmlItemProcessor;
import com.edgareldy.springbatchtutorial.dto.xml.TimesheetXmlRow;
import com.edgareldy.springbatchtutorial.entity.Employee;
import com.edgareldy.springbatchtutorial.exception.InvalidTimesheetRowException;
import com.edgareldy.springbatchtutorial.repository.EmployeeRepository;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;

/**
 * Exercises {@link TimesheetXmlItemProcessor#process(TimesheetXmlRow)} as pure
 * validation logic, with {@link EmployeeRepository} mocked: no
 * {@code JobLauncher}, no Spring context, no database. Covers the
 * {@code hoursWorked} boundary ({@code (0, 24]} inclusive on the upper bound,
 * exclusive on the lower one), an invalid {@code workDate}, an email that does
 * not resolve to a known {@link Employee}, and the nominal successful
 * transformation to a {@code TimesheetEntry}.
 * <p>
 * Created by Edgar Muhamyangabo on 12/2/26
 * Author : Edgar Muhamyangabo
 * Date : 12/2/26
 * Project : spring-batch-tutorial
 */
@ExtendWith(MockitoExtension.class)
class TimesheetXmlItemProcessorTest {

    private static final String SAMPLE_XML_PATH = "sample-data/timesheets-import-sample.xml";
    private static final String VALID_WORK_DATE = "2026-08-03";
    private static final String KNOWN_EMAIL = "alice.martin@example.com";

    @Mock
    private EmployeeRepository employeeRepository;

    private TimesheetXmlItemProcessor processor;

    @BeforeEach
    void setUp() {
        Resource xmlResource = new ClassPathResource(SAMPLE_XML_PATH);
        processor = new TimesheetXmlItemProcessor(employeeRepository, xmlResource);
    }

    @Test
    void _01_ShouldReturnTimesheetEntry_WhenRowIsValid() {
        Employee employee = knownEmployee();
        when(employeeRepository.findByEmail(KNOWN_EMAIL)).thenReturn(Optional.of(employee));
        TimesheetXmlRow row = row(KNOWN_EMAIL, VALID_WORK_DATE, "8.00");

        var entry = processor.process(row);

        assertThat(entry).isNotNull();
        assertThat(entry.getEmployee()).isEqualTo(employee);
        assertThat(entry.getWorkDate()).isEqualTo(LocalDate.of(2026, 8, 3));
        assertThat(entry.getHoursWorked()).isEqualByComparingTo("8.00");
        assertThat(entry.getSourceFile()).isEqualTo("timesheets-import-sample.xml");
        assertThat(entry.getImportedAt()).isNotNull();
    }

    @Test
    void _02_ShouldThrowInvalidTimesheetRowException_WhenHoursIsZero() {
        // hoursWorked is validated before the employee is ever looked up.
        TimesheetXmlRow row = row(KNOWN_EMAIL, VALID_WORK_DATE, "0.00");

        assertThatThrownBy(() -> processor.process(row))
                .isInstanceOf(InvalidTimesheetRowException.class)
                .hasMessageContaining("hoursWorked must be > 0 and <= 24")
                .hasMessageContaining("0.00");
        verifyNoInteractions(employeeRepository);
    }

    @Test
    void _03_ShouldThrowInvalidTimesheetRowException_WhenHoursExceed24() {
        TimesheetXmlRow row = row(KNOWN_EMAIL, VALID_WORK_DATE, "25.00");

        assertThatThrownBy(() -> processor.process(row))
                .isInstanceOf(InvalidTimesheetRowException.class)
                .hasMessageContaining("hoursWorked must be > 0 and <= 24")
                .hasMessageContaining("25.00");
        verifyNoInteractions(employeeRepository);
    }

    @Test
    void _04_ShouldThrowInvalidTimesheetRowException_WhenWorkDateIsInvalid() {
        // workDate is validated after hours, so the employee lookup is never reached.
        TimesheetXmlRow row = row(KNOWN_EMAIL, "not-a-date", "8.00");

        assertThatThrownBy(() -> processor.process(row))
                .isInstanceOf(InvalidTimesheetRowException.class)
                .hasMessageContaining("workDate is not a valid ISO date")
                .hasMessageContaining("not-a-date");
        verifyNoInteractions(employeeRepository);
    }

    @Test
    void _05_ShouldThrowInvalidTimesheetRowException_WhenEmailIsUnknown() {
        String unknownEmail = "unknown.employee@example.com";
        when(employeeRepository.findByEmail(unknownEmail)).thenReturn(Optional.empty());
        TimesheetXmlRow row = row(unknownEmail, VALID_WORK_DATE, "8.00");

        assertThatThrownBy(() -> processor.process(row))
                .isInstanceOf(InvalidTimesheetRowException.class)
                .hasMessageContaining("Unknown employee email")
                .hasMessageContaining(unknownEmail);
    }

    private TimesheetXmlRow row(String email, String workDate, String hoursWorked) {
        TimesheetXmlRow r = new TimesheetXmlRow();
        r.setEmail(email);
        r.setWorkDate(workDate);
        r.setHoursWorked(hoursWorked);
        return r;
    }

    private Employee knownEmployee() {
        Employee employee = new Employee();
        employee.setId(1L);
        employee.setFirstName("Alice");
        employee.setLastName("Martin");
        employee.setEmail(KNOWN_EMAIL);
        employee.setDepartment("Engineering");
        employee.setHourlyRate(new BigDecimal("45.00"));
        employee.setBankAccount("FR7630006000011234567890189");
        return employee;
    }
}
