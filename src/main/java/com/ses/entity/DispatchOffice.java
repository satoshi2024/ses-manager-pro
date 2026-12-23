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
 * 派遣元事業所マスタ（#1020）。派遣事業の許可番号・許可の有効期間の末日・事業年度の末月を
 * 事業所ごとに持つ。{@code legalEntityId} は法人マスタへの外部参照値で、法人の名称・住所・
 * 代表者は発行法人プロフィール側が正本であり、ここには複製しない。
 *
 * <p>任意項目は編集で空にしたらNULL保存できるよう {@code FieldStrategy.ALWAYS} とする。
 * そのため {@code updateById} には必ず全項目を持つentityを渡すこと（疎なpatchを渡すと
 * 任意項目がNULLで上書きされる）。</p>
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("m_dispatch_office")
public class DispatchOffice extends BaseEntity {

    private String tenantId;

    /** 法人ID（外部参照値。NULLは法人を特定しない事業所）。 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long legalEntityId;

    private String name;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String address;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String phone;

    /** 派遣事業の許可番号。未入力のまま推測で埋めない。 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String licenseNumber;

    /** 許可の有効期間の末日。 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate licenseValidTo;

    /** 事業年度の末月（1〜12）。 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Integer fiscalYearEndMonth;

    /**
     * 法定帳票の長文項目の既定文（#1024）。契約詳細へ入れて契約ごとに直せる。
     * 初期値は空で、法的な文案をシステムが勝手に決めない。
     */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String defaultComplaintHandlingDetail;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String defaultContractTerminationStabilityDetail;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String defaultDisputePreventionDetail;

    /** 既定の事業所か（1: 既定）。同一法人（NULL同士も同一）で既定は1件だけ。 */
    private Integer defaultFlag;

    /** ACTIVE / INACTIVE。無効化した事業所は新しい選択肢に出さない。 */
    private String status;

    @Version
    private Integer version;
}
