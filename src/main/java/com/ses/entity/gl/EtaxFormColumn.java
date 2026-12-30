package com.ses.entity.gl;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDate;

/** 勘定科目内訳明細書の様式の1列（m_etax_form。AC-14 #1578）。 */
@Data
@TableName("m_etax_form")
public class EtaxFormColumn {

    @TableId(type = IdType.AUTO)
    private Long id;
    private String formCode;
    private String formVersion;
    private LocalDate effectiveFrom;
    private String sectionCode;
    private String sectionName;
    private Integer columnNo;
    private String columnName;
    private String dataType;
    private Integer maxLength;
    private Integer requiredFlag;
    private Integer totalRowFlag;
    private String allowedValues;

    public boolean inTotalRow() {
        return Integer.valueOf(1).equals(totalRowFlag);
    }
}
