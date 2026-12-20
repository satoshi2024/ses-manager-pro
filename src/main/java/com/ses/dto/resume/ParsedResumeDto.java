package com.ses.dto.resume;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * スキルシートの構造化解析結果DTO（AI 解析・規則解析の共通形）。
 * スキルシート（PDF/docx/xlsx/xls）から抽出された情報。
 */
@Data
public class ParsedResumeDto {

    /** 要員基本情報 */
    private EngineerPart engineer;

    /** スキル一覧 */
    private List<SkillPart> skills;

    /** 経歴一覧 */
    private List<CareerPart> careers;

    /** 抽出時の注意（単価単位不明・日付曖昧等） */
    private List<String> warnings;

    @Data
    public static class EngineerPart {
        /** 氏名 */
        private String fullName;
        /** 氏名カナ */
        private String fullNameKana;
        /** 性別（男性/女性） */
        private String gender;
        /** 生年月日 */
        private LocalDate birthDate;
        /** 国籍 */
        private String nationality;
        /** 最寄り駅 */
        private String nearestStation;
        /** 都道府県 */
        private String prefecture;
        /** 鉄道会社・路線 */
        private String railwayCompany;
        /** 経験年数 */
        private Integer experienceYears;
        /** 日本語レベル */
        private String japaneseLevel;
        /** 希望単価（円単位） */
        private BigDecimal expectedUnitPrice;
        /** 稼働可能日 */
        private LocalDate availableDate;
        /** 経歴サマリ */
        private String resumeSummary;

        /** 項目ごとの読み取りの確かさ（推定・補正した値と、読めずに空にした値）。確認画面で項目の横に出す。 */
        private List<FieldNote> notes;

        /** 項目に注記を足す。 */
        public void note(FieldNote note) {
            if (notes == null) {
                notes = new ArrayList<>();
            }
            notes.add(note);
        }
    }

    @Data
    public static class SkillPart {
        /** スキル名（正式名。例: React, AWS） */
        private String name;
        /** 習熟レベル（初級/中級/上級） */
        private String proficiency;
        /** 経験年数 */
        private Integer experienceYears;

        /** 項目ごとの読み取りの確かさ（推定・補正した値と、読めずに空にした値）。確認画面で項目の横に出す。 */
        private List<FieldNote> notes;

        /** 項目に注記を足す。 */
        public void note(FieldNote note) {
            if (notes == null) {
                notes = new ArrayList<>();
            }
            notes.add(note);
        }
    }

    @Data
    public static class CareerPart {
        /** 従事開始日 */
        private LocalDate periodFrom;
        /** 従事終了日 */
        private LocalDate periodTo;
        /** プロジェクト名 */
        private String projectName;
        /** クライアント業界 */
        private String clientIndustry;
        /** 役割 */
        private String role;
        /** 技術スタック */
        private String techStack;
        /** 業務内容 */
        private String description;
        /** チーム人数 */
        private Integer teamSize;
        /** 担当工程（正規コードのカンマ区切り。読めなければ null。#830） */
        private String phases;
        /** 環境 OS（読めなければ null） */
        private String os;
        /** 環境 DB（読めなければ null） */
        private String db;
        /** 環境 フレームワーク（読めなければ null） */
        private String framework;

        /** 項目ごとの読み取りの確かさ（推定・補正した値と、読めずに空にした値）。確認画面で項目の横に出す。 */
        private List<FieldNote> notes;

        /** 項目に注記を足す。 */
        public void note(FieldNote note) {
            if (notes == null) {
                notes = new ArrayList<>();
            }
            notes.add(note);
        }
    }

    /**
     * 1 つの項目の読み取りの注記。
     *
     * <ul>
     *   <li>{@code UNREAD}: 原文はあったが確かに読めなかったため、項目は空のまま。原文と場所を示し、確認者が入力する</li>
     *   <li>{@code INFERRED}: 書かれていない値を推定して入れた（説明文からのレベル、期間からの経験年数など）。確認者の確認が要る</li>
     *   <li>{@code CORRECTED}: 書かれた値を補正して入れた（綴りの近いスキル名など）。確認者の確認が要る</li>
     * </ul>
     */
    @Data
    public static class FieldNote {
        public static final String UNREAD = "UNREAD";
        public static final String INFERRED = "INFERRED";
        public static final String CORRECTED = "CORRECTED";

        /** 項目名（DTO のプロパティ名。例: nearestStation, proficiency, periodTo） */
        private String field;
        /** UNREAD / INFERRED / CORRECTED */
        private String status;
        /** 原文（無ければ null） */
        private String raw;
        /** 原文の場所（例: スキルシート!B12） */
        private String source;
        /** 確認者向けの説明 */
        private String message;
        /** 確認画面で確認者が確かめた（値を直した場合も含む）。解析時は常に null */
        private Boolean confirmed;
        /** 確認必須か。false は参考表示のみ（確定を止めない）。null（旧解析結果）は安全側で確認必須として扱う */
        private Boolean requiresConfirmation;

        /** 確定の前に確認者の確認が要る注記か（推定・補正した値のうち確認必須のもの）。 */
        public boolean needsConfirmation() {
            if (!INFERRED.equals(status) && !CORRECTED.equals(status)) {
                return false;
            }
            return requiresConfirmation == null || Boolean.TRUE.equals(requiresConfirmation);
        }

        public FieldNote() {
        }

        public FieldNote(String field, String status, String raw, String source, String message) {
            this(field, status, raw, source, message, null);
        }

        public FieldNote(String field, String status, String raw, String source, String message,
                         Boolean requiresConfirmation) {
            this.field = field;
            this.status = status;
            this.raw = raw;
            this.source = source;
            this.message = message;
            this.requiresConfirmation = requiresConfirmation;
        }

        public static FieldNote unread(String field, String raw, String source, String message) {
            return new FieldNote(field, UNREAD, raw, source, message, Boolean.FALSE);
        }

        public static FieldNote inferred(String field, String raw, String source, String message) {
            return new FieldNote(field, INFERRED, raw, source, message, Boolean.TRUE);
        }

        public static FieldNote inferredInfo(String field, String raw, String source, String message) {
            return new FieldNote(field, INFERRED, raw, source, message, Boolean.FALSE);
        }

        public static FieldNote corrected(String field, String raw, String source, String message) {
            return new FieldNote(field, CORRECTED, raw, source, message, Boolean.TRUE);
        }

        public static FieldNote correctedInfo(String field, String raw, String source, String message) {
            return new FieldNote(field, CORRECTED, raw, source, message, Boolean.FALSE);
        }
    }
}
