package com.ses.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import com.ses.common.base.BaseEntity;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDate;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/** 組織マスタエンティティ。所属・実績の期間履歴を上書きせず保持する。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@EqualsAndHashCode(callSuper = true)
@TableName("m_organization_unit")
public class OrganizationUnit extends BaseEntity {

    private Long tenantId;
    private Long legalEntityId;
    private String code;
    private String name;
    private String type;
    /** 親組織。編集で空にしたらNULL保存できるようALWAYS（#306。出現記録と併用）。 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long parentId;
    private LocalDate validFrom;
    /** 有効終了日。編集で空にしたらNULL（無期限）保存できるようALWAYS（#306）。 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate validTo;
    private String status;
    /** 統合先組織。旧組織の履歴を残したまま参照先を明示する。 */
    private Long mergedInto;

    @Version
    private Integer version;

    /**
     * 明示的に出現した ALWAYS フィールド名（parentId・validTo。#306、要員 #268 と同じ方式）。
     * setter 経由で出現を記録し、未出現かつ null の項目はサービス側で既存値で補完する。
     * これにより「編集で空にした（出現＋null）」だけが NULL 保存され、
     * 「送っていない（未出現）」部分更新では既存値が黙って消えない。
     * <p>
     * Bean プロパティにすると BeanUtils.copyProperties が変更不可ビューをコピー先へ入れ、
     * その後の markPresent の add で失敗するため、setter は生成しない（@Setter(NONE)）。
     * 注意: builder で入れた値（null・非nullとも）には出現記録が付かない（「未送信」扱い）。
     * 親付替・項目クリアを意図する場合は builder ではなく setter を使うこと
     * （API経路はDTOの出現記録を {@code resetPresentAlwaysFields} で引き継ぐ）。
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

    /** 出現記録を差し替える（DTO の出現記録を entity へ引き継ぐ時）。 */
    public void resetPresentAlwaysFields(Collection<String> fields) {
        presentAlwaysFields = fields == null ? new HashSet<>() : new HashSet<>(fields);
    }

    public void setParentId(Long parentId) {
        this.parentId = parentId;
        markPresent("parentId");
    }

    public void setValidTo(LocalDate validTo) {
        this.validTo = validTo;
        markPresent("validTo");
    }
}
