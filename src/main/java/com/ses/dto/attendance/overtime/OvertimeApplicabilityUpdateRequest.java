package com.ses.dto.attendance.overtime;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.util.List;

/** 36協定の適用区分の一括登録（#1131）。 */
@Data
public class OvertimeApplicabilityUpdateRequest {

    @NotEmpty(message = "overtimeAgreement.applicability.validation.engineerRequired")
    @Size(max = 1000, message = "overtimeAgreement.applicability.validation.tooMany")
    private List<@NotNull(message = "overtimeAgreement.applicability.validation.engineerRequired") Long> engineerIds;

    /** true=適用除外、false=適用対象。 */
    @NotNull(message = "overtimeAgreement.applicability.validation.exemptRequired")
    private Boolean exempt;
}
