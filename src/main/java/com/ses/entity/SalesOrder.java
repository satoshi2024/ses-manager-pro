package com.ses.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import com.ses.common.base.BaseEntity;
import jakarta.validation.constraints.NotNull;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 注文エンティティ（t_sales_order）。
 * 顧客から受領する注文書と、自社が返す注文請書を管理する。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("t_sales_order")
public class SalesOrder extends BaseEntity {

    /** テナントID（独立DB方式のため既定 'default'） */
    private String tenantId;

    /** 法人ID（将来multi-entity用） */
    private Long legalEntityId;

    /** 注文番号 */
    private String orderNo;

    /** 顧客PO番号（任意項目は編集で空にしたらNULL保存できるようALWAYS。#240） */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String customerPoNo;

    /** 顧客ID */
    @NotNull(message = "顧客は必須です")
    private Long customerId;

    /** 顧客担当者ID */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long contactId;

    /** 生成元見積ID（nullable UNIQUE: uk_sales_order_quotation。見積由来は1見積1注文） */
    private Long quotationId;

    /** 注文日 */
    @NotNull(message = "注文日は必須です")
    private LocalDate orderDate;

    /** 期間開始日 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate startDate;

    /** 期間終了日 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate endDate;

    /**
     * 状態: 下書き / 受領確認 / 注文請提出 / 契約化 / 完了 / 取消
     * 遷移は SalesOrderServiceImpl の状態機械（design §5.3）が唯一の正。
     */
    private String status;

    /** 注文確定時点の総額snapshot（下書きはNULL） */
    private BigDecimal totalAmountSnapshot;

    /** 注文確定時点の支払条件snapshot（下書きはNULL） */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String paymentTermsSnapshot;

    /** 受領注文書document ID */
    private Long sourceDocumentId;

    /** 注文請書document ID */
    private Long acknowledgementDocumentId;

    /** 楽観ロックバージョン */
    @Version
    private Integer version;

    /** 作成者ID */
    @TableField(fill = FieldFill.INSERT)
    private Long createdBy;
    /** 発行時点の発行者snapshot（IssuerSnapshot JSON。#823。再発行でも当時の値を使う） */
    private String issuerSnapshotJson;

    // ===== #826 注文請書の請書日・取引条件・宛名（V233） =====
    /** 受領確認時点の宛名snapshot（AddresseeSnapshot JSON。受領確認遷移で凍結） */
    @com.fasterxml.jackson.annotation.JsonIgnore
    private String customerContactSnapshotJson;

    // 以下は任意項目。編集で空にしたら NULL 保存できるよう ALWAYS とし、
    // 未送信は SalesOrderSaveRequest.presentAlwaysFields で区別して既存値を保持する（#240）。
    // 更新経路はいずれもロード済み entity への updateById のため、ALWAYS でも
    // 未送信項目が null で上書きされることはない（サービス側で既存値を保持する）。
    /** 請書日（受領確認遷移で未設定なら当日を固定。既存値は保持） */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate acknowledgedDate;
    /** 顧客注文書の日付 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate customerPoDate;
    /** 作業場所 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String workLocation;
    /** 契約形態（準委任契約等） */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String contractType;
    /** 精算単位（分。15等。NULLは未設定） */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Integer settlementUnitMinutes;
    /** 精算方式（上下割／中間割／直接指定。他値は保存時に400。#858） */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String settlementMethod;
}
