package com.ses.entity.gl;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import lombok.Data;

import java.time.LocalDateTime;

/** 勘定科目内訳明細書に人が入れた値（t_gl_etax_form_row。AC-14 #1578）。役員の氏名・給与を含む。 */
@Data
@TableName("t_gl_etax_form_row")
public class GlEtaxFormRow {

    public static final String KIND_MANUAL = "MANUAL";
    public static final String KIND_SUPPLEMENT = "SUPPLEMENT";

    @TableId(type = IdType.AUTO)
    private Long id;
    private String tenantId;
    private Long legalEntityId;
    private Long periodId;
    private String formCode;
    private String sectionCode;
    private String rowKind;
    private String sourceKey;
    private String valuesJson;
    private Integer alwaysList;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String routeSection;
    private Long createdBy;
    private LocalDateTime createdAt;
    private Long updatedBy;
    private LocalDateTime updatedAt;
    @Version
    private Integer version;
    @TableLogic
    private Integer deletedFlag;
}
