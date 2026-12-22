package com.ses.dto.engineer;

import java.time.LocalDate;

/** 要員の所属BP（履歴1件）。current は今日時点で有効な所属。 */
public record EngineerBpAffiliationDto(Long id, Long bpCompanyId, String bpCompanyName,
                                       LocalDate validFrom, LocalDate validTo, boolean current) {
}
