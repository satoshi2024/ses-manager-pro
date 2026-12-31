package com.ses.dto.resume;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * 確定APIの入力DTO。
 * レビュー後に編集された ParsedResumeDto の内容を持つ。
 */
@Data
public class ReviewedResumeDto {

    /** 要員基本情報 */
    private EngineerPart engineer;

    /** スキル一覧 */
    private List<SkillPart> skills;

    /** 経歴一覧 */
    private List<CareerPart> careers;

    /** 抽出時の注意。中間保存で消えないよう、解析結果から引き継いで保存する */
    private List<String> warnings;

    /** レビューメモ */
    private String reviewNote;

    /** レビュー画面を開いた時の取込ジョブ version（#1694）。古い画面からの保存・確定は 409。 */
    private Integer version;

    @Data
    public static class EngineerPart {
        private String fullName;
        private String fullNameKana;
        private String initialName;
        private String gender;
        private LocalDate birthDate;
        private String nationality;
        private String nearestStation;
        private String prefecture;
        private String railwayCompany;
        private String employmentType;
        private String status;
        private BigDecimal expectedUnitPrice;
        private LocalDate availableDate;
        private Integer experienceYears;
        private String japaneseLevel;
        private String resumeSummary;
        /** 読み取り時の注記。推定・補正の注記は確認者が確認済み（confirmed=true）にしないと確定できない。 */
        private List<ParsedResumeDto.FieldNote> notes;
    }

    @Data
    public static class SkillPart {
        private String name;
        private String proficiency;
        private Integer experienceYears;
        private List<ParsedResumeDto.FieldNote> notes;
    }

    @Data
    public static class CareerPart {
        private LocalDate periodFrom;
        private LocalDate periodTo;
        private String projectName;
        private String clientIndustry;
        private String role;
        private String techStack;
        private String description;
        private Integer teamSize;
        /** 担当工程（正規コードまたは日本語表記のカンマ区切り。確定時に正規化する。#830） */
        private String phases;
        private String os;
        private String db;
        private String framework;
        private List<ParsedResumeDto.FieldNote> notes;
    }
}
