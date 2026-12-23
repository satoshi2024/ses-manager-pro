package com.ses.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import com.ses.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;

/** 派遣先の就業事業所マスタ。住所・組織の変更履歴はprofile snapshotへ取り込む。 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("m_workplace")
public class Workplace extends BaseEntity {

    private String tenantId;
    private Long customerId;
    private Long organizationId;
    private String name;
    /** 住所・電話・終了日は空へ戻せるよう、更新時はNULLも書く（full entityでの更新が前提）。 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String address;
    /** 旧・組織単位名。組織単位の正は m_workplace_unit で、この列は既存データのために残す。 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String organizationUnit;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String phone;
    private LocalDate validFrom;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate validTo;
    private String status;

    @Version
    private Integer version;
}
