package com.ses.dto.contract;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

import java.time.LocalDate;

/**
 * 契約ステータス変更リクエスト。
 * 共用の {@code dto.common.StatusChangeRequest} と異なり、解約遷移で必要となる
 * 解約日(cancelDate)を任意項目として持つ。解約では必須、終了では任意の実終了日
 * （未指定なら承認日と元の終了日の早い方、同月内は元の終了日が end_date になる。#768）、
 * 稼動開始では無視される。
 */
@Data
public class ContractStatusChangeRequest {
    @NotBlank(message = "ステータスは必須です")
    private String status;

    /** 解約日(実質終了日)。status='解約' のとき必須、'終了' のときは任意の実終了日。 */
    private LocalDate cancelDate;
}
