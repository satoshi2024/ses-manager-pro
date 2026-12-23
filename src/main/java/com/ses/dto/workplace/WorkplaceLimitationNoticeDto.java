package com.ses.dto.workplace;

import lombok.Data;

import java.time.LocalDate;

/** 派遣先からの抵触日の通知（派遣法26条4項）。追記専用。 */
@Data
public class WorkplaceLimitationNoticeDto {
    private Long id;
    private Long workplaceId;
    private LocalDate noticeReceivedDate;
    private LocalDate periodStartDate;
    private LocalDate limitationDate;
    private Integer extensionFlag;
    private String noticeMethod;
    private String note;
}
