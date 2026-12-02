package com.edgareldy.springbatchtutorial.batch.xmlimportstep;

import com.edgareldy.springbatchtutorial.dto.xml.TimesheetXmlRow;
import org.springframework.batch.core.configuration.annotation.StepScope;
import org.springframework.batch.infrastructure.item.xml.StaxEventItemReader;
import org.springframework.batch.infrastructure.item.xml.builder.StaxEventItemReaderBuilder;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;
import org.springframework.oxm.jaxb.Jaxb2Marshaller;

/**
 * Builds the {@code StaxEventItemReader<TimesheetXmlRow>} bean that reads
 * {@code <timesheet>} fragments from the XML import file, mapping each
 * fragment to a raw, not-yet-validated {@link TimesheetXmlRow} via JAXB
 * unmarshalling for the {@code importTimesheetsXml} step.
 * <p>
 * Declared {@code @StepScope} for the same reason as the CSV reader: a
 * {@code StaxEventItemReader} is stateful (open file handle, current fragment
 * position) and must not be shared across step executions. The XML path is
 * also injected as {@code @Value("${payroll.import.xml-path}")} rather than a
 * {@code JobParameter} because the file location is an infrastructure
 * concern, not a per-run variable.
 * <p>
 * Created by Edgar Muhamyangabo on 12/2/26
 * Author : Edgar Muhamyangabo
 * Date : 12/2/26
 * Project : spring-batch-tutorial
 */
@Configuration
public class TimesheetXmlItemReaderConfig {

    @Bean
    @StepScope
    public StaxEventItemReader<TimesheetXmlRow> timesheetXmlItemReader(
            @Value("${payroll.import.xml-path}") Resource xmlResource) {
        Jaxb2Marshaller unmarshaller = new Jaxb2Marshaller();
        unmarshaller.setClassesToBeBound(TimesheetXmlRow.class);

        return new StaxEventItemReaderBuilder<TimesheetXmlRow>()
                .name("timesheetXmlItemReader")
                .resource(xmlResource)
                .addFragmentRootElements("timesheet")
                .unmarshaller(unmarshaller)
                .strict(true)
                .build();
    }
}
