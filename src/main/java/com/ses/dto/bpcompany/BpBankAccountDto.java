package com.ses.dto.bpcompany;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * BP銀行口座情報DTO (暗号化口座番号を出力せずマスク表記のみ返却)
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class BpBankAccountDto {

    private Long id;
    private Long bpCompanyId;
    private String bankName;
    private String branchName;
    private String accountType;
    private String accountHolder;
    private String maskedLabel;
    private LocalDate validFrom;
    private LocalDate validTo;
    private String approvalStatus;
    /** 承認待ちで、今の利用者が登録した口座（#1630。本人は承認できず、却下だけできる）。 */
    private boolean selfRegistered;
    private Long approvedBy;
    private LocalDateTime approvedAt;
    private LocalDateTime createdAt;
}
