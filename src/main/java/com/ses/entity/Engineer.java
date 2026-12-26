package com.ses.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import com.ses.common.base.BaseEntity;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Min;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * 要員テーブルエンティティ
 */
@Data
@EqualsAndHashCode(callSuper = true)
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("t_engineer")
public class Engineer extends BaseEntity {

    /** 要員のtenant所有権。NULLのlegacy行は修復完了まで業務母集団へ入れない。 */
    private String tenantId;

    /** 法人境界。未設定行は公開APIのSQL境界から除外される。 */
    private Long legalEntityId;

    @NotBlank(message = "氏名は必須です")
    private String fullName;
    private String fullNameKana;
    private String initialName;
    // 生年月日・性別・国籍（#1067）。編集で空にしたらNULL保存できるようALWAYS＋出現記録（#268方式）。
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String gender;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate birthDate;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String nationality;
    private String nearestStation;
    private String phone;

    /** 最寄り駅の都道府県（任意項目は編集で空にしたらNULL保存できるようALWAYS。#268） */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String prefecture;

    /** 最寄り駅の鉄道会社・路線（#268） */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String railwayCompany;

    /**
     * 雇用形態: 正社員, 契約社員, BP
     */
    private String employmentType;
    
    /**
     * 稼動状態: 稼動中, 退場予定, Bench, 提案中
     */
    private String status;

    /**
     * 退社完了日（V224。NULLは在籍中）。退社の完了で status は変えず、ここへ完了日を入れる。
     * 退社済み（非NULL）は既定で一覧・検索・マッチング・KPI・通知・一括操作から外し、
     * data自体は削除しない。復職・入社の完了でNULLへ戻す（書込みは専用mapper経由。
     * 部分更新で黙って消えないよう ALWAYS にはしない）。
     */
    private LocalDate resignedAt;

    /** 退社済みか（resigned_at が入っているか）。 */
    @com.fasterxml.jackson.annotation.JsonIgnore
    public boolean isResigned() {
        return resignedAt != null;
    }
    
    /**
     * 希望単価(円/月)。画面・API・DBとも円で扱う（例: 70万円 = 700000）。
     */
    @PositiveOrZero(message = "希望単価は0以上で入力してください")
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private BigDecimal expectedUnitPrice;

    /** 要員の既定原価部門。契約に明示がある場合は契約を優先する（#268）。 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long costCenterId;

    /**
     * 所属組織。管理会計の帰属と組織スコープの一次情報。
     * アカウント連携({@code t_engineer_account_link})は要員セルフサービスを使う要員にしか存在しないため、
     * ここがNULLのときだけ連携ユーザーの主所属で解決する。
     */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long organizationId;

    /** 時間外上限の適用除外フラグ。NULLはHR未確認であり、calculatorはUNKNOWNにする。 */
    private Integer overtimeExemptFlag;
    
    private LocalDate availableDate;
    @Min(value = 0, message = "経験年数は0以上で入力してください")
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Integer experienceYears;
    private String japaneseLevel;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String resumeSummary;

    /** 職務要約（スキルシート用。V235） */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String careerSummary;

    /** 自己PR（スキルシート用。V235） */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String selfPr;
    private String photoUrl;
    /** 備考（外部要員の要員化でBP会社名・取込備考・未確定スキル確認待ちメモが入る。#1441。
     *  編集で空にしたらNULL保存できるようALWAYS＋出現記録（#268方式）。 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String remarks;
    @TableField(fill = FieldFill.INSERT)
    private Long createdBy;

    /** 楽観ロック用バージョン */
    @Version
    private Integer version;

    /**
     * JSON／呼出元で明示的に出現した ALWAYS フィールド名（CON-01 と同じ方式。#268 再レビュー）。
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
     * 出現記録を差し替える。DTO から BeanUtils で全項目コピーした後は setter が
     * 未送信項目まで記録してしまうため、DTO 側の出現記録で上書きする。
     * 項目を空にする場合は builder ではなく setter を使うこと
     * （builder の明示 null は出現記録されず「未送信」扱いになる）。
     */
    public void resetPresentAlwaysFields(Collection<String> fields) {
        presentAlwaysFields = fields == null ? new HashSet<>() : new HashSet<>(fields);
    }

    public void setGender(String gender) {
        this.gender = gender;
        markPresent("gender");
    }

    public void setBirthDate(LocalDate birthDate) {
        this.birthDate = birthDate;
        markPresent("birthDate");
    }

    public void setNationality(String nationality) {
        this.nationality = nationality;
        markPresent("nationality");
    }

    public void setPrefecture(String prefecture) {
        this.prefecture = prefecture;
        markPresent("prefecture");
    }

    public void setRailwayCompany(String railwayCompany) {
        this.railwayCompany = railwayCompany;
        markPresent("railwayCompany");
    }

    public void setExpectedUnitPrice(BigDecimal expectedUnitPrice) {
        this.expectedUnitPrice = expectedUnitPrice;
        markPresent("expectedUnitPrice");
    }

    public void setCostCenterId(Long costCenterId) {
        this.costCenterId = costCenterId;
        markPresent("costCenterId");
    }

    public void setOrganizationId(Long organizationId) {
        this.organizationId = organizationId;
        markPresent("organizationId");
    }

    public void setExperienceYears(Integer experienceYears) {
        this.experienceYears = experienceYears;
        markPresent("experienceYears");
    }

    public void setResumeSummary(String resumeSummary) {
        this.resumeSummary = resumeSummary;
        markPresent("resumeSummary");
    }

    public void setCareerSummary(String careerSummary) {
        this.careerSummary = careerSummary;
        markPresent("careerSummary");
    }

    public void setSelfPr(String selfPr) {
        this.selfPr = selfPr;
        markPresent("selfPr");
    }

    public void setRemarks(String remarks) {
        this.remarks = remarks;
        markPresent("remarks");
    }
}
