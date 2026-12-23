package com.ses.dto.workplace;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PastOrPresent;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.time.LocalDate;

/** 抵触日通知の追記。値が無い項目は空のまま送る（推測で埋めない）。 */
@Data
public class WorkplaceLimitationNoticeCreateRequest {
    @NotNull(message = "error.workplace.validation.noticeReceivedDateRequired")
    @PastOrPresent(message = "error.workplace.validation.noticeReceivedDateFuture")
    private LocalDate noticeReceivedDate;

    private LocalDate periodStartDate;

    @NotNull(message = "error.workplace.validation.limitationDateRequired")
    private LocalDate limitationDate;

    private Integer extensionFlag;

    @Size(max = 50, message = "error.workplace.validation.noticeMethodTooLong")
    private String noticeMethod;

    @Size(max = 2000, message = "error.workplace.validation.noteTooLong")
    private String note;
}
