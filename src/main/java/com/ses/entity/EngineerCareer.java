package com.ses.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import lombok.Data;
import java.time.LocalDate;

@Data
@TableName("t_engineer_career")
public class EngineerCareer {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long engineerId;
    private LocalDate periodFrom;
    private LocalDate periodTo;
    /** 案件名（t_engineer_career.project_name VARCHAR(200)。超過は500ではなく入力エラーにする #510） */
    @Size(max = 200, message = "error.engineerCareer.validation.projectNameTooLong")
    private String projectName;
    @Size(max = 100, message = "error.engineerCareer.validation.clientIndustryTooLong")
    private String clientIndustry;
    @Size(max = 100, message = "error.engineerCareer.validation.roleTooLong")
    private String role;
    private String description;
    @Size(max = 500, message = "error.engineerCareer.validation.techStackTooLong")
    private String techStack;
    /** チーム規模（1人以上。負の値・0は入力エラーにする #511） */
    @Min(value = 1, message = "error.engineerCareer.validation.teamSizeMin")
    private Integer teamSize;
    /**
     * 担当工程の正規コード（カンマ区切り。V235）。
     * REQUIREMENT/BASIC_DESIGN/DETAIL_DESIGN/DEVELOPMENT/TEST/OPERATION。
     * 空文字は「工程なしへ変更」の明示（update-strategy: not_null のため null では消せない）。
     */
    @Size(max = 200, message = "skillSheet.validation.phasesTooLong")
    // 値の正規化は保存経路（EngineerCareerApiController / 履歴書取込）で CareerPhases により行う。
    // 日本語表記・範囲表記も受けるため、ここでは形式を固定しない。
    private String phases;
    /** 環境 OS（スキルシートの環境列。V235） */
    @Size(max = 200, message = "skillSheet.validation.environmentTooLong")
    private String os;
    /** 環境 DB（V235） */
    @Size(max = 200, message = "skillSheet.validation.environmentTooLong")
    private String db;
    /** 環境 フレームワーク（V235） */
    @Size(max = 200, message = "skillSheet.validation.environmentTooLong")
    private String framework;

    /** 楽観ロック（#1696）。編集画面が開いた時の版を送り、古ければ409にする。 */
    @Version
    private Integer version;
}
