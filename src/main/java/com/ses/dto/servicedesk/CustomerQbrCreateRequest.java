package com.ses.dto.servicedesk;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDate;

/**
 * 定例会(QBR)作成リクエスト
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CustomerQbrCreateRequest {

    @NotNull(message = "error.customerQbr.customerRequired")
    private Long customerId;

    @NotNull(message = "error.customerQbr.meetingDateRequired")
    private LocalDate meetingDate;

    // DB は VARCHAR(255)。上限を超えると500になるため入力エラー（400）にする（#357）。
    @NotBlank(message = "error.customerQbr.titleRequired")
    @Size(max = 255, message = "error.customerQbr.titleTooLong")
    private String title;

    // 本文系は TEXT 列。極端に長い入力でDBエラー（500）にしないよう上限を設ける（#357）。
    @Size(max = 10000, message = "error.customerQbr.agendaTooLong")
    private String agenda;

    @Size(max = 10000, message = "error.customerQbr.minutesTooLong")
    private String minutes;

    @Size(max = 10000, message = "error.customerQbr.actionItemsTooLong")
    private String actionItems;

    @Size(max = 10000, message = "error.customerQbr.attendeesTooLong")
    private String attendees;
}
