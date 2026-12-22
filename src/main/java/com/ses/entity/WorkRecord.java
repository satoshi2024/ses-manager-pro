package com.ses.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
@TableName("t_work_record")
public class WorkRecord {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long contractId;
    private String workMonth;
    private BigDecimal actualHours;
    private BigDecimal billingAmount;
    private BigDecimal paymentAmount;
    private String status;
    private String remarks;
    /** 勤怠確定時点の組織・原価部門。月次snapshotが後日の異動に汚染されないよう凍結する。 */
    private Long organizationId;
    private Long costCenterId;
    /** 組織・原価部門を解決済みとして固定したか。値がNULLでも1ならfallbackしない。 */
    private Integer accountingDimensionFrozen;
    /** 差戻しコメント（差戻し時に必須保存、再提出でクリア）。業務備考 remarks とは別項目。 */
    @TableField(updateStrategy = com.baomidou.mybatisplus.annotation.FieldStrategy.ALWAYS)
    private String rejectComment;
    @TableField(fill = FieldFill.INSERT)
    private Long createdBy;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    /** 適用月額単価（円。billingAmountの計算に使った単価。保存時に固定し、請求明細の基本行はこれを使う） */
    private BigDecimal appliedSellingPrice;
    /** 超過時間（h。実績>精算上限のとき。#824。保存時に精算内訳として固定する） */
    private BigDecimal overHours;
    /** 不足時間（h。実績<精算下限のとき。#824） */
    private BigDecimal underHours;
    /** 超過単価（円/h。上下割: 月額単価÷上限。#824） */
    private BigDecimal overUnitPrice;
    /** 控除単価（円/h。正の値。上下割: 月額単価÷下限。#824） */
    private BigDecimal underUnitPrice;

    /** 確定操作ユーザーID（sys_user.id。#858項目8。移行前に確定した行はNULL） */
    private Long confirmedBy;
    /** 確定者表示名snapshot（確定時点のreal_name。作業報告書の当社承認者名） */
    private String confirmedByName;
    /** 確定日時（作業報告書の当社承認日） */
    private LocalDateTime confirmedAt;

    /** 楽観ロック用バージョン */
    @Version
    private Integer version;
}
