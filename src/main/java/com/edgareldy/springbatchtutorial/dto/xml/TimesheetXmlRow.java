package com.edgareldy.springbatchtutorial.dto.xml;

import jakarta.xml.bind.annotation.XmlAccessType;
import jakarta.xml.bind.annotation.XmlAccessorType;
import jakarta.xml.bind.annotation.XmlElement;
import jakarta.xml.bind.annotation.XmlRootElement;

/**
 * JAXB-annotated DTO representing one {@code <timesheet>} XML fragment read
 * from the XML import file by {@code TimesheetXmlItemReaderConfig}: each
 * fragment maps to a single employee's work entry before validation and
 * conversion to a {@code TimesheetEntry} entity by
 * {@code TimesheetXmlItemProcessor}. Uses a plain class rather than a record
 * because JAXB requires a public no-argument constructor for unmarshalling.
 * <p>
 * Created by Edgar Muhamyangabo on 12/2/26
 * Author : Edgar Muhamyangabo
 * Date : 12/2/26
 * Project : spring-batch-tutorial
 */
@XmlRootElement(name = "timesheet")
@XmlAccessorType(XmlAccessType.FIELD)
public class TimesheetXmlRow {

    @XmlElement
    private String email;

    @XmlElement
    private String workDate;

    @XmlElement
    private String hoursWorked;

    /** Required by JAXB for unmarshalling. */
    public TimesheetXmlRow() {
    }

    public String getEmail() {
        return email;
    }

    public void setEmail(String email) {
        this.email = email;
    }

    public String getWorkDate() {
        return workDate;
    }

    public void setWorkDate(String workDate) {
        this.workDate = workDate;
    }

    public String getHoursWorked() {
        return hoursWorked;
    }

    public void setHoursWorked(String hoursWorked) {
        this.hoursWorked = hoursWorked;
    }
}
