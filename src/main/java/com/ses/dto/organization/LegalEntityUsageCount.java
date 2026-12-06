package com.ses.dto.organization;

import lombok.Data;

/** 法人の番号を持つ（または持たない）業務の記録の、区分ごとの件数。 */
@Data
public class LegalEntityUsageCount {
    /** CUSTOMER・ENGINEER・PROJECT・CONTRACT・INVOICE・SALES・INTAKE・ATTENDANCE・CALENDAR・INTEGRATION・ACCOUNT。 */
    private String category;
    private Long recordCount;
}
