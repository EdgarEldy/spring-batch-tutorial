package com.edgareldy.springbatchtutorial.batch.xmlimportstep;

import com.edgareldy.springbatchtutorial.dto.xml.TimesheetXmlRow;
import com.edgareldy.springbatchtutorial.entity.Employee;
import com.edgareldy.springbatchtutorial.entity.TimesheetEntry;
import com.edgareldy.springbatchtutorial.exception.InvalidTimesheetRowException;
import com.edgareldy.springbatchtutorial.repository.EmployeeRepository;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import org.springframework.batch.infrastructure.item.ItemProcessor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;

/**
 * Validates and transforms a raw {@link TimesheetXmlRow} (read from an XML
 * import file) into a persistable {@link TimesheetEntry}: {@code hoursWorked}
 * must be a number in {@code (0, 24]}, {@code workDate} must be a valid ISO
 * date, and the row's email must resolve to a known {@link Employee} via
 * {@link EmployeeRepository}. Any failure throws
 * {@link InvalidTimesheetRowException}, which the {@code importTimesheetsXml}
 * step is configured to skip rather than fail on. Applies the same validation
 * rules as {@code TimesheetItemProcessor} for the CSV path.
 * <p>
 * Created by Edgar Muhamyangabo on 12/2/26
 * Author : Edgar Muhamyangabo
 * Date : 12/2/26
 * Project : spring-batch-tutorial
 */
@Component
public class TimesheetXmlItemProcessor implements ItemProcessor<TimesheetXmlRow, TimesheetEntry> {

    private static final BigDecimal MIN_HOURS_EXCLUSIVE = BigDecimal.ZERO;
    private static final BigDecimal MAX_HOURS_INCLUSIVE = new BigDecimal("24");

    private final EmployeeRepository employeeRepository;
    private final String sourceFileName;

    public TimesheetXmlItemProcessor(
            EmployeeRepository employeeRepository,
            @Value("${payroll.import.xml-path}") Resource xmlResource) {
        this.employeeRepository = employeeRepository;
        this.sourceFileName = xmlResource.getFilename();
    }

    @Override
    public TimesheetEntry process(TimesheetXmlRow item) {
        BigDecimal hoursWorked = parseHours(item.getHoursWorked());
        LocalDate workDate = parseWorkDate(item.getWorkDate());
        Employee employee = employeeRepository.findByEmail(item.getEmail())
                .orElseThrow(() -> new InvalidTimesheetRowException(
                        "Unknown employee email: " + item.getEmail()));

        TimesheetEntry entry = new TimesheetEntry();
        entry.setEmployee(employee);
        entry.setWorkDate(workDate);
        entry.setHoursWorked(hoursWorked);
        entry.setSourceFile(sourceFileName);
        entry.setImportedAt(LocalDateTime.now());
        return entry;
    }

    private BigDecimal parseHours(String rawHours) {
        BigDecimal hours;
        try {
            hours = new BigDecimal(rawHours.trim());
        } catch (NumberFormatException | NullPointerException ex) {
            throw new InvalidTimesheetRowException("hoursWorked is not a valid number: " + rawHours, ex);
        }
        if (hours.compareTo(MIN_HOURS_EXCLUSIVE) <= 0 || hours.compareTo(MAX_HOURS_INCLUSIVE) > 0) {
            throw new InvalidTimesheetRowException(
                    "hoursWorked must be > 0 and <= 24, was: " + hours);
        }
        return hours;
    }

    private LocalDate parseWorkDate(String rawWorkDate) {
        try {
            return LocalDate.parse(rawWorkDate.trim());
        } catch (DateTimeParseException | NullPointerException ex) {
            throw new InvalidTimesheetRowException("workDate is not a valid ISO date: " + rawWorkDate, ex);
        }
    }
}
