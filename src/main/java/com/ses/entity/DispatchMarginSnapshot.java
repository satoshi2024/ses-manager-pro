package com.ses.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import com.ses.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * マージン率等の情報提供の確定snapshot（#1027、派遣法23条5項）。
 * 数字・説明文・元データhash・版を固定し、公開した版は書き換えない。
 * 直すときは新しい版を作る。公開日・URL・公開者だけ後から記録できる。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("t_dispatch_margin_snapshot")
public class DispatchMarginSnapshot extends BaseEntity {

    /** 派遣労働者の数の取り方: 直近。 */
    public static final String WORKER_BASIS_LATEST = "LATEST";
    /** 派遣労働者の数の取り方: 6月1日。 */
    public static final String WORKER_BASIS_JUNE1 = "JUNE1";

    private String tenantId;
    private Long dispatchOfficeId;
    /** 確定時点の事業所名。 */
    private String officeName;
    /** 事業年度（年度の始まる年）。 */
    private Integer fiscalYear;
    private String periodStartMonth;
    private String periodEndMonth;
    /** 版（事業所×事業年度の中で1から）。 */
    private Integer versionNo;
    /** 実績なし（労働時間の合計が0）か。 */
    private Integer noResultFlag;
    private Integer workerCount;
    /** 派遣労働者の数がいつの数か。 */
    private LocalDate workerCountAsOf;
    private String workerCountBasis;
    private Integer clientCount;
    /** 派遣料金の合計（税込換算後の値）。 */
    private BigDecimal feeTotal;
    private BigDecimal wageTotal;
    private BigDecimal laborHoursTotal;
    private BigDecimal wageHoursTotal;
    /** 派遣料金の平均額（1人1日8時間換算、四捨五入。実績なしはNULL）。 */
    private Long feeAverage;
    private Long wageAverage;
    /** マージン率（%。丸めた平均額から計算、小数第1位）。 */
    private BigDecimal marginRate;
    private Integer feeTaxIncludedFlag;
    private BigDecimal feeTaxRatePercent;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long laborAgreementId;
    private Integer agreementFlag;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String agreementScope;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate agreementValidTo;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String trainingContent;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String consultationContact;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String otherNote;
    /** 確定に使った元データのhash（確定後の変更検知用）。 */
    private String sourceHash;
    private Long confirmedBy;
    private String confirmedByName;
    private LocalDateTime confirmedAt;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate publishedDate;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String publishedUrl;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long publishedBy;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String publishedByName;

    @Version
    private Integer version;
}
