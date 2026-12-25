package com.ses.dto.labor;

import lombok.Data;

import java.time.LocalDate;

/** 無期転換の申込み記録（#1259）。断る入口は無い。 */
@Data
public class LaborConversionRequest {
    private Long laborConditionId;
    private LocalDate appliedDate;
    private LocalDate receivedDate;
    private LocalDate indefiniteStartDate;
    private String remarks;
}
