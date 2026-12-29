package com.ses.entity.gl;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/** 国税庁の勘定科目コード表の1行（版ごと。AC-13 #1577）。 */
@Data
@TableName("m_gl_etax_code")
public class GlEtaxCode {

    public static final String REPEAT_UPPER = "UPPER";

    @TableId(type = IdType.AUTO)
    private Long id;
    private String tableVersion;
    private String industryCode;
    /** BS / PL / SS / NT */
    private String statementType;
    private String code;
    private String label;
    private Integer levelNo;
    /** 1=タイトル項目（値を入れない） */
    private Integer titleFlag;
    /** 1=合計の科目 */
    private Integer totalFlag;
    /** UPPER / OPTIONAL / REQUIRED。null=1回だけ */
    private String repeatKind;
    private String sectionName;
    private Integer sortNo;

    public boolean title() {
        return Integer.valueOf(1).equals(titleFlag);
    }

    public boolean total() {
        return Integer.valueOf(1).equals(totalFlag);
    }
}
