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
    /** 法人の名前（代表組織の名前。番号だけではどの法人か分からないため。#303）。 */
    private String legalEntityName;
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
    /** 全社の暦の時: 同じ期間に掛かる有効な法人の暦の件数（お問い合わせの期限は法人の暦を先に使う）。 */
    private long legalEntityCalendars;
    /** 今日が有効期間の中で、有効な暦か。 */
    private boolean current;
}
