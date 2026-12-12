package com.ses.dto.engineer;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Size;
import lombok.Data;
import java.math.BigDecimal;
import java.time.LocalDate;

// 文字数・桁数の上限は t_engineer のカラム定義（V1）に合わせ、桁あふれの500を防ぐ（#266）
@Data
public class EngineerSaveDto {
    @NotBlank(message = "氏名は必須です")
    @Size(max = 100, message = "error.engineer.validation.nameTooLong")
    private String fullName;
    @Size(max = 100, message = "error.engineer.validation.nameKanaTooLong")
    private String fullNameKana;
    @Size(max = 10, message = "error.engineer.validation.initialNameTooLong")
    private String initialName;

    /** 性別: DB ENUM に合わせた allowlist（空値＝未入力を許容） */
    @Pattern(regexp = "^(男性|女性|)$", message = "性別が不正です")
    private String gender;

    private LocalDate birthDate;

    @Size(max = 50, message = "国籍は50文字以内で入力してください")
    private String nationality;

    @Size(max = 100, message = "error.engineer.validation.nearestStationTooLong")
    private String nearestStation;
    @Size(max = 50, message = "error.engineer.validation.prefectureTooLong")
    private String prefecture;
    @Size(max = 150, message = "error.engineer.validation.railwayCompanyTooLong")
    private String railwayCompany;

    /** 雇用形態: DB ENUM に合わせた allowlist */
    @Pattern(regexp = "^(正社員|契約社員|BP|)$", message = "雇用形態が不正です")
    private String employmentType;

    @Pattern(regexp = "^(稼動中|退場予定|Bench|提案中|)$", message = "ステータスが不正です")
    private String status;

    @PositiveOrZero(message = "error.engineer.validation.expectedUnitPriceNegative")
    @Digits(integer = 10, fraction = 0, message = "error.engineer.validation.expectedUnitPriceDigits")
    private BigDecimal expectedUnitPrice;
    /** 要員の既定原価部門。月次snapshotの原価帰属に利用する。 */
    private Long costCenterId;

    /** 要員の所属組織。部門損益の帰属と組織スコープの基準になる。 */
    private Long organizationId;

    private LocalDate availableDate;

    @Min(value = 0, message = "経験年数は0以上で入力してください")
    private Integer experienceYears;

    /** 日本語レベル: VARCHAR(20)。値域は '不問' を含む主要選択肢のみ許可（空値＝未入力を許容） */
    @Pattern(regexp = "^(ネイティブ|ビジネスレベル|日常会話レベル|基礎レベル|不問|)$", message = "日本語レベルが不正です")
    @Size(max = 20, message = "日本語レベルは20文字以内で入力してください")
    private String japaneseLevel;

    private String resumeSummary;
    @Size(max = 500, message = "error.engineer.validation.photoUrlTooLong")
    private String photoUrl;
    private String remarks;

    /** 楽観ロック用バージョン。新規作成時は不要、更新時は必須。 */
    private Integer version;
}
