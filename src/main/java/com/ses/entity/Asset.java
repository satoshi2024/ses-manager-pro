package com.ses.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import com.ses.common.base.BaseEntity;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * 資産台帳エンティティ (m_asset)
 *
 * <p>任意項目は編集で空にしたらNULL保存できるよう {@code FieldStrategy.ALWAYS} とし、
 * JSONに出現した項目を {@link #presentAlwaysFields} に記録する（Engineerと同じ方式。#295）。
 * 未出現（送っていない）項目はサービス側で既存値を保持し、部分更新で黙って消えない。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("m_asset")
public class Asset extends BaseEntity {

    /**
     * 全社一意資産管理番号 (例: AST-PC-2026-0001)
     */
    private String assetTag;

    /**
     * 製造番号/シリアルNo（任意項目。編集で空にしたらNULL保存。#295）
     */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String serialNo;

    /**
     * 資産名称 (例: ThinkPad T14 Gen4)
     */
    private String assetName;

    /**
     * 資産区分: PC, MONITOR, SMARTPHONE, SECURITY_KEY, TABLET, OTHER
     */
    private String category;

    /**
     * 所有法人ID (m_organization_unit.legal_entity_id)（任意項目。#295）
     */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long ownerCompanyId;

    /**
     * ステータス: IN_STOCK, ASSIGNED, UNDER_MAINTENANCE, LOST, DISPOSED, RESERVED
     */
    @Builder.Default
    private String status = "IN_STOCK";

    /**
     * 保管場所/拠点（任意項目。#295）
     */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String location;

    /**
     * 取得日（任意項目。#295）
     */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate purchaseDate;

    /**
     * 取得価格 (円)（任意項目。#295）
     */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private BigDecimal purchasePrice;

    /**
     * メーカー保証満了日（任意項目。#295）
     */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate warrantyExpiry;

    /**
     * リース満了日（任意項目。#295）
     */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate leaseExpiry;

    /**
     * 備考（任意項目。#295）
     */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String note;

    /** 現在の貸与先区分（ENGINEER/USER）。一覧表示用に解決する非永続項目（#840）。 */
    @TableField(exist = false)
    private String currentAssigneeType;

    /** 現在の貸与先表示名。閲覧scope内の貸与先だけ解決する非永続項目（#840）。 */
    @TableField(exist = false)
    private String currentAssigneeName;

    /**
     * 楽観ロック用バージョン
     */
    @Version
    @Builder.Default
    private Integer version = 0;

    /**
     * JSON／呼出元で明示的に出現した ALWAYS フィールド名（#295）。
     * setter 経由で出現を記録し、未出現かつ null の項目はサービス側で既存値で補完する。
     * これにより「編集で空にした（出現＋null）」だけが NULL 保存され、
     * 「送っていない（未出現）」部分更新では既存値が黙って消えない。
     * <p>
     * Bean プロパティにすると BeanUtils.copyProperties が変更不可ビュー
     * （{@link #getPresentAlwaysFields()}）をコピー先へ入れ、その後の
     * markPresent の add で UnsupportedOperationException になるため、
     * setter は生成しない（@Setter(NONE)）。
     * <p>
     * 注意: builder で明示的に null を入れても出現記録はされない
     * （「未送信」扱いになり既存値で補完される）。項目を空にしたい場合は
     * builder ではなく setter を使うこと。
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    @TableField(exist = false)
    @EqualsAndHashCode.Exclude
    @Setter(AccessLevel.NONE)
    @Builder.Default
    private Set<String> presentAlwaysFields = new HashSet<>();

    private void markPresent(String field) {
        if (presentAlwaysFields == null) {
            presentAlwaysFields = new HashSet<>();
        }
        presentAlwaysFields.add(field);
    }

    /** 明示的に出現した ALWAYS フィールド名（変更不可ビュー）。 */
    @com.fasterxml.jackson.annotation.JsonIgnore
    public Set<String> getPresentAlwaysFields() {
        return presentAlwaysFields == null ? Set.of() : Collections.unmodifiableSet(presentAlwaysFields);
    }

    /**
     * 出現記録を差し替える。項目を空にする場合は builder ではなく setter を使うこと
     * （builder の明示 null は出現記録されず「未送信」扱いになる）。
     */
    public void resetPresentAlwaysFields(Collection<String> fields) {
        presentAlwaysFields = fields == null ? new HashSet<>() : new HashSet<>(fields);
    }

    public void setSerialNo(String serialNo) {
        this.serialNo = serialNo;
        markPresent("serialNo");
    }

    public void setOwnerCompanyId(Long ownerCompanyId) {
        this.ownerCompanyId = ownerCompanyId;
        markPresent("ownerCompanyId");
    }

    public void setLocation(String location) {
        this.location = location;
        markPresent("location");
    }

    public void setPurchaseDate(LocalDate purchaseDate) {
        this.purchaseDate = purchaseDate;
        markPresent("purchaseDate");
    }

    public void setPurchasePrice(BigDecimal purchasePrice) {
        this.purchasePrice = purchasePrice;
        markPresent("purchasePrice");
    }

    public void setWarrantyExpiry(LocalDate warrantyExpiry) {
        this.warrantyExpiry = warrantyExpiry;
        markPresent("warrantyExpiry");
    }

    public void setLeaseExpiry(LocalDate leaseExpiry) {
        this.leaseExpiry = leaseExpiry;
        markPresent("leaseExpiry");
    }

    public void setNote(String note) {
        this.note = note;
        markPresent("note");
    }

    /** 版の送信有無を記録する（#1693。既定値0と「送っていない」を区別するため）。 */
    public void setVersion(Integer version) {
        this.version = version;
        markPresent("version");
    }
}
