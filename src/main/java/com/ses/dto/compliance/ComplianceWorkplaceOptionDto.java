package com.ses.dto.compliance;

import lombok.Data;

/**
 * 担当割当・内部承認で就業場所（拠点）を名前から選ぶための選択肢（#517）。
 * 住所・電話は選択に不要なため返さない（allow-list）。
 */
@Data
public class ComplianceWorkplaceOptionDto {
    private Long id;
    private String name;
    private String organizationUnit;
    private String customerName;
    private String status;
}
