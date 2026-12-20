package com.ses.entity;
import com.ses.common.base.BaseEntity;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data; import lombok.EqualsAndHashCode;

/**
 * 契約書テンプレート（m_contract_template）。
 * audience は CUSTOMER（顧客向け）/ BP（BP向け）で、使える金額の差し込み項目を分ける（#829）。
 * allowedFieldsJson は本文で使われている差し込み項目キーのJSON配列（保存時にサーバが算出）。
 */
@Data @EqualsAndHashCode(callSuper=true) @TableName("m_contract_template")
public class ContractTemplate extends BaseEntity {
    private String name;
    private String contractType;
    private String htmlContent;
    private Integer version;
    private Integer activeFlag;
    private Long createdBy;
    /** CUSTOMER / BP（NULLは既存行で顧客向け扱い） */
    private String audience;
    /** A4 / A5 / B5（NULLはA4） */
    private String paperSize;
    private String allowedFieldsJson;
}
