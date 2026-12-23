package com.ses.dto.compliance;

import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 派遣管理「台帳」タブの1行（#1023）。1人（1契約）ずつ台帳PDFを出すための一覧で、
 * 苦情・訓練・相談などの本文は含めない。
 */
@Data
public class DispatchLedgerListDto {

    private Long contractId;
    private String contractNo;
    private Long engineerId;
    private String workerName;
    private Long customerId;
    private String customerName;
    private Long dispatchOfficeId;
    private String dispatchOfficeName;
    /** INDEFINITE / FIXED_TERM（未登録はnull）。 */
    private String employmentTermType;
    private LocalDate dispatchFrom;
    private LocalDate dispatchTo;
    /** 保存期限（派遣中・未確定はnullで ongoing=true）。 */
    private LocalDate retentionDueDate;
    private boolean ongoing;
    /** 最後に確定して保管した台帳の交付記録ID（無ければnull）。 */
    private Long latestLedgerDeliveryId;
    private LocalDateTime latestLedgerStoredAt;
    /** 保管後に記録・実績が変わっているか。 */
    private boolean contentChangedAfterStored;
}
