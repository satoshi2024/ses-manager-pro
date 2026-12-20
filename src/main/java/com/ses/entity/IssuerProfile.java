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
 * 発行法人プロフィール（t_issuer_profile、#823）。
 * 帳票の発行者情報の正本。法人ごとに有効な行は1件（uk_issuer_profile_legal_entity）。
 * 任意項目は編集で空にしたらNULL保存できるよう ALWAYS にする（保存は常に全項目を送る管理画面経由のみ）。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("t_issuer_profile")
public class IssuerProfile extends BaseEntity {

    /** 法人ID（m_organization_unit.legal_entity_id） */
    private Long legalEntityId;

    /** 正式名称（帳票の発行者名。組織マスタの表示名とは分ける） */
    private String legalName;

    /** 郵便番号 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String postalCode;

    /** 住所1行目 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String addressLine1;

    /** 住所2行目 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String addressLine2;

    /** 電話番号 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String phone;

    /** FAX（任意） */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String fax;

    /** 代表者役職 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String representativeTitle;

    /** 代表者氏名 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String representativeName;

    /** 適格請求書発行事業者 登録番号（T+13桁） */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String registrationNumber;

    /** ロゴ画像のdocument ID（任意） */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long logoDocumentId;

    /** 角印画像のdocument ID（任意。あれば印字） */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long sealDocumentId;

    /** 帳票種別ごとの既定備考JSON（INVOICE/QUOTATION/SALES_ORDER/TIMESHEET） */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String defaultRemarksJson;

    /** 自社担当者名（帳票の担当欄） */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String staffName;

    /** 有効開始日（NULLは無期限に有効） */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate effectiveFrom;

    /** 有効終了日（NULLは無期限） */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate effectiveTo;

    /** プロフィールの版（保存ごとに+1。楽観ロックのversionとは別） */
    private Integer profileVersion;

    /** 楽観ロック用バージョン */
    @Version
    private Integer version;
}
