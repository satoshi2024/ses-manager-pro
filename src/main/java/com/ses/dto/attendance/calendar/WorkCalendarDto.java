package com.ses.dto.attendance.calendar;

import lombok.Data;

import java.time.LocalDate;

/** 暦の一覧の1行。 */
@Data
public class WorkCalendarDto {
    private Long id;
    /** COMPANY・LEGAL_ENTITY・ORGANIZATION・ENGINEER。 */
    private String scopeType;
    private Long legalEntityId;
    private Long organizationId;
    private String organizationName;
    private Long engineerId;
    private String engineerName;
    private String name;
    private LocalDate validFrom;
    private LocalDate validTo;
    private String status;
    private Integer version;
    /** 登録済みの日の件数。 */
    private long dayCount;
    /** そのうち休日の件数。 */
    private long holidayCount;
    /** 今日が有効期間の中で、有効な暦か。 */
    private boolean current;
}
