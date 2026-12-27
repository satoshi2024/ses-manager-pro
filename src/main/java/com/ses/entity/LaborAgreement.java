package com.ses.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import com.ses.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;

/**
 * 労使協定台帳（#1026、派遣法30条の4）。36協定（{@link OvertimeAgreement}）と同じく
 * 有効期間を持つマスタとして扱う。有効期間の終わりから3年は削除できない
 * （serviceで拒否）。協定書PDFは文書台帳（LABOR_AGREEMENT）へ入れ、
 * {@code documentId} と保存名 {@code agreementFileName} を持つ。
 *
 * <p>任意項目は編集で空にしたらNULL保存できるよう {@code FieldStrategy.ALWAYS} とする。
 * そのため {@code updateById} には必ず全項目を持つentityを渡すこと。</p>
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("m_labor_agreement")
public class LaborAgreement extends BaseEntity {

    /** 締結の相手: 過半数労働組合。 */
    public static final String COUNTERPARTY_MAJORITY_UNION = "MAJORITY_UNION";

    /** 締結の相手: 過半数代表者。 */
    public static final String COUNTERPARTY_MAJORITY_REPRESENTATIVE = "MAJORITY_REPRESENTATIVE";

    public static final String STATUS_ACTIVE = "ACTIVE";
    public static final String STATUS_INACTIVE = "INACTIVE";

    private String tenantId;

    /** 派遣元事業所（m_dispatch_office.id）。 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long dispatchOfficeId;

    /** 協定の対象の範囲。 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String targetScope;

    /** 有効期間の開始日。 */
    private LocalDate validFrom;

    /** 有効期間の末日。 */
    private LocalDate validTo;

    /** MAJORITY_UNION / MAJORITY_REPRESENTATIVE。 */
    private String counterpartyType;

    /** 相手の名称・氏名。 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String counterpartyName;

    /** 締結日。 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate concludedDate;

    /** 雇っている人全員に知らせた日。 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate notifiedDate;

    /** 周知の方法。 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String notificationMethod;

    /** 使った一般賃金の年度（例: 2026）。前年度のままなら注意を出す。 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Integer generalWageFiscalYear;

    /**
     * 締結したときの一般賃金の年度（#1519）。登録時に固定し、編集では進めない。
     * その後の年度は {@link LaborAgreementWageCheck} の記録で確認済みにする。
     */
    @TableField(updateStrategy = FieldStrategy.NEVER)
    private Integer concludedWageFiscalYear;

    /** 協定書PDFの文書台帳ID。 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long documentId;

    /** 協定書ファイルの保存名（FileReferenceProvider照合用）。 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String agreementFileName;

    /** ACTIVE / INACTIVE。 */
    private String status;

    @Version
    private Integer version;

    /**
     * 協定として使えるだけの項目がそろっているか（#1095）。
     * 対象の範囲・有効期間・締結の相手（種別と名称）・締結日・
     * 周知日と方法が必須。不足する協定は契約・雇用条件で新しく選べない。
     */
    public boolean isComplete() {
        return targetScope != null && !targetScope.isBlank()
                && validFrom != null && validTo != null
                && counterpartyType != null && !counterpartyType.isBlank()
                && counterpartyName != null && !counterpartyName.isBlank()
                && concludedDate != null
                && notifiedDate != null
                && notificationMethod != null && !notificationMethod.isBlank();
    }
}
