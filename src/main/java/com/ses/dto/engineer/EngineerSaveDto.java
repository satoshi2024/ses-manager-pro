package com.ses.dto.engineer;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Size;
import lombok.Data;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

// 文字数・桁数の上限は t_engineer のカラム定義（V1）に合わせ、桁あふれの500を防ぐ（#266）
@Data
public class EngineerSaveDto {
    @NotBlank(message = "error.engineer.validation.nameRequired")
    @Size(max = 100, message = "error.engineer.validation.nameTooLong")
    private String fullName;
    @Size(max = 100, message = "error.engineer.validation.nameKanaTooLong")
    private String fullNameKana;
    @Size(max = 10, message = "error.engineer.validation.initialNameTooLong")
    private String initialName;

    /** 性別: DB ENUM に合わせた allowlist（空値＝未入力を許容） */
    @Pattern(regexp = "^(男性|女性|)$", message = "error.engineer.validation.genderInvalid")
    private String gender;

    @jakarta.validation.constraints.PastOrPresent(message = "error.engineer.validation.birthDateFuture")
    private LocalDate birthDate;

    @Size(max = 50, message = "error.engineer.validation.nationalityTooLong")
    private String nationality;

    @Size(max = 100, message = "error.engineer.validation.nearestStationTooLong")
    private String nearestStation;
    @Size(max = 50, message = "error.engineer.validation.prefectureTooLong")
    private String prefecture;
    @Size(max = 150, message = "error.engineer.validation.railwayCompanyTooLong")
    private String railwayCompany;

    /** 雇用形態: DB ENUM に合わせた allowlist */
    @Pattern(regexp = "^(正社員|契約社員|BP|)$", message = "error.engineer.validation.employmentTypeInvalid")
    private String employmentType;

    /** 所属BP（BP会社ID）。雇用形態がBPの登録では必須。所属は t_engineer_bp_affiliation に保存する（#984）。 */
    private Long bpCompanyId;

    @Pattern(regexp = "^(稼動中|退場予定|Bench|提案中|)$", message = "error.engineer.validation.statusInvalid")
    private String status;

    @PositiveOrZero(message = "error.engineer.validation.expectedUnitPriceNegative")
    @Digits(integer = 10, fraction = 0, message = "error.engineer.validation.expectedUnitPriceDigits")
    private BigDecimal expectedUnitPrice;
    /** 要員の既定原価部門。月次snapshotの原価帰属に利用する。 */
    private Long costCenterId;

    /** 要員の所属組織。部門損益の帰属と組織スコープの基準になる。 */
    private Long organizationId;

    private LocalDate availableDate;

    @Min(value = 0, message = "error.engineer.validation.experienceYearsRange")
    @Max(value = 100, message = "error.engineer.validation.experienceYearsRange")
    private Integer experienceYears;

    /** 日本語レベル: VARCHAR(20)。値域は '不問' を含む主要選択肢のみ許可（空値＝未入力を許容） */
    @Pattern(regexp = "^(ネイティブ|ビジネスレベル|日常会話レベル|基礎レベル|不問|)$", message = "error.engineer.validation.japaneseLevelInvalid")
    @Size(max = 20, message = "error.engineer.validation.japaneseLevelTooLong")
    private String japaneseLevel;

    private String resumeSummary;

    /** 職務要約（スキルシート用） */
    @Size(max = 4000, message = "skillSheet.validation.careerSummaryTooLong")
    private String careerSummary;

    /** 自己PR（スキルシート用） */
    @Size(max = 4000, message = "skillSheet.validation.selfPrTooLong")
    private String selfPr;
    @Size(max = 500, message = "error.engineer.validation.photoUrlTooLong")
    private String photoUrl;
    private String remarks;

    /** 楽観ロック用バージョン。新規作成時は不要、更新時は必須。 */
    private Integer version;

    /**
     * JSON に出現した ALWAYS フィールド名（#268 再レビュー）。
     * 未出現キーはここに入らないため、部分送信では既存値が保持され、
     * 明示的に null／空で送られた項目だけが NULL 保存される。
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    private final Set<String> presentAlwaysFields = new HashSet<>();

    @com.fasterxml.jackson.annotation.JsonIgnore
    public Set<String> getPresentAlwaysFields() {
        return Collections.unmodifiableSet(presentAlwaysFields);
    }

    public void setGender(String gender) {
        this.gender = gender;
        presentAlwaysFields.add("gender");
    }

    public void setBirthDate(LocalDate birthDate) {
        this.birthDate = birthDate;
        presentAlwaysFields.add("birthDate");
    }

    public void setNationality(String nationality) {
        this.nationality = nationality;
        presentAlwaysFields.add("nationality");
    }

    public void setPrefecture(String prefecture) {
        this.prefecture = prefecture;
        presentAlwaysFields.add("prefecture");
    }

    public void setRailwayCompany(String railwayCompany) {
        this.railwayCompany = railwayCompany;
        presentAlwaysFields.add("railwayCompany");
    }

    public void setExpectedUnitPrice(BigDecimal expectedUnitPrice) {
        this.expectedUnitPrice = expectedUnitPrice;
        presentAlwaysFields.add("expectedUnitPrice");
    }

    public void setCostCenterId(Long costCenterId) {
        this.costCenterId = costCenterId;
        presentAlwaysFields.add("costCenterId");
    }

    public void setOrganizationId(Long organizationId) {
        this.organizationId = organizationId;
        presentAlwaysFields.add("organizationId");
    }

    public void setExperienceYears(Integer experienceYears) {
        this.experienceYears = experienceYears;
        presentAlwaysFields.add("experienceYears");
    }

    public void setResumeSummary(String resumeSummary) {
        this.resumeSummary = resumeSummary;
        presentAlwaysFields.add("resumeSummary");
    }

    public void setCareerSummary(String careerSummary) {
        this.careerSummary = careerSummary;
        presentAlwaysFields.add("careerSummary");
    }

    public void setSelfPr(String selfPr) {
        this.selfPr = selfPr;
        presentAlwaysFields.add("selfPr");
    }

    public void setRemarks(String remarks) {
        this.remarks = remarks;
        presentAlwaysFields.add("remarks");
    }
}
