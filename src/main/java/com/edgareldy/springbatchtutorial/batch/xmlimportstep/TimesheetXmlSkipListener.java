package com.edgareldy.springbatchtutorial.batch.xmlimportstep;

import com.edgareldy.springbatchtutorial.dto.xml.TimesheetXmlRow;
import com.edgareldy.springbatchtutorial.entity.PayrollRun;
import com.edgareldy.springbatchtutorial.entity.RejectedTimesheetEntry;
import com.edgareldy.springbatchtutorial.entity.TimesheetEntry;
import com.edgareldy.springbatchtutorial.repository.PayrollRunRepository;
import com.edgareldy.springbatchtutorial.repository.RejectedTimesheetEntryRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.batch.core.configuration.annotation.StepScope;
import org.springframework.batch.core.listener.SkipListener;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Persists every fragment skipped by the {@code importTimesheetsXml} step
 * into {@code rejected_timesheet_entries} - an XML parse error skipped at
 * read time ({@link #onSkipInRead}) or a row that failed validation or
 * employee resolution in {@code TimesheetXmlItemProcessor}
 * ({@link #onSkipInProcess}) - so a rejection is always traced, never
 * silently dropped. Mirrors the same contract as {@code TimesheetSkipListener}
 * for the CSV path, with XML-specific raw-line formatting in
 * {@code onSkipInProcess}.
 * <p>
 * Created by Edgar Muhamyangabo on 12/2/26
 * Author : Edgar Muhamyangabo
 * Date : 12/2/26
 * Project : spring-batch-tutorial
 */
@Component
@StepScope
public class TimesheetXmlSkipListener implements SkipListener<TimesheetXmlRow, TimesheetEntry> {

    private static final Logger log = LoggerFactory.getLogger(TimesheetXmlSkipListener.class);
    private static final int RAW_LINE_MAX_LENGTH = 500;
    private static final int REASON_MAX_LENGTH = 255;

    private final RejectedTimesheetEntryRepository rejectedTimesheetEntryRepository;
    private final PayrollRunRepository payrollRunRepository;
    private final Long payrollRunId;

    public TimesheetXmlSkipListener(
            RejectedTimesheetEntryRepository rejectedTimesheetEntryRepository,
            PayrollRunRepository payrollRunRepository,
            @Value("#{jobParameters['payrollRunId']}") Long payrollRunId) {
        this.rejectedTimesheetEntryRepository = rejectedTimesheetEntryRepository;
        this.payrollRunRepository = payrollRunRepository;
        this.payrollRunId = payrollRunId;
    }

    @Override
    public void onSkipInRead(Throwable t) {
        // XML parse errors (e.g. UnmarshallingFailureException) do not carry a
        // structured raw fragment the way FlatFileParseException carries the raw
        // line, so the exception message is used as the best available trace.
        persist(t.getMessage(), t);
    }

    @Override
    public void onSkipInProcess(TimesheetXmlRow item, Throwable t) {
        persist(toXmlFragment(item), t);
    }

    @Override
    public void onSkipInWrite(TimesheetEntry item, Throwable t) {
        // A skip at write time signals a repository or constraint problem, not a
        // bad input fragment - logged for visibility but not written to
        // rejected_timesheet_entries because there is no raw fragment to attach.
        log.warn("Skip during write phase for payrollRunId={}, entry employeeId={}: {}",
                payrollRunId, item.getEmployee() != null ? item.getEmployee().getId() : null, t.getMessage(), t);
    }

    private String toXmlFragment(TimesheetXmlRow item) {
        // Field values are XML-escaped before inline concatenation because JAXB
        // decodes entities on read (e.g., &amp; -> &), so a re-assembled fragment
        // built from raw decoded values could be syntactically invalid XML.
        return "<timesheet>"
                + "<email>" + escape(item.getEmail()) + "</email>"
                + "<workDate>" + escape(item.getWorkDate()) + "</workDate>"
                + "<hoursWorked>" + escape(item.getHoursWorked()) + "</hoursWorked>"
                + "</timesheet>";
    }

    private String escape(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private void persist(String rawLine, Throwable t) {
        PayrollRun payrollRun = payrollRunRepository.getReferenceById(payrollRunId);
        String reason = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();

        RejectedTimesheetEntry rejected = new RejectedTimesheetEntry();
        rejected.setRawLine(truncate(rawLine, RAW_LINE_MAX_LENGTH));
        rejected.setReason(truncate(reason, REASON_MAX_LENGTH));
        rejected.setPayrollRun(payrollRun);
        rejectedTimesheetEntryRepository.save(rejected);

        log.warn("Skipped XML timesheet fragment for payrollRunId={}: {}", payrollRunId, rejected.getReason());
    }

    private String truncate(String value, int maxLength) {
        if (value == null) {
            return "";
        }
        return value.length() > maxLength ? value.substring(0, maxLength) : value;
    }
}
