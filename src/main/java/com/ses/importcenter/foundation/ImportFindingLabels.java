package com.ses.importcenter.foundation;

import java.util.Map;

/**
 * finding codeと項目名の業務表示名（#391）。エラーCSVの「項目」「理由」列に使う。
 * 画面（preview）は同じ内容を4言語のmessages（{@code importCenter.finding.*}・
 * {@code importCenter.field.*}）で表示する。未知のcode・項目はそのまま返す（落とさない）。
 */
public final class ImportFindingLabels {
    private static final Map<String, String> REASONS = Map.ofEntries(
            Map.entry("AMOUNT_UNKNOWN_OR_EMPTY", "金額が空か不明です"),
            Map.entry("AMOUNT_PRECISION_EXCEEDED", "金額の小数部が多すぎます"),
            Map.entry("AMOUNT_INVALID_OR_FRACTIONAL_YEN", "金額は円単位の整数で入れてください"),
            Map.entry("AMOUNT_NEGATIVE_NOT_ALLOWED", "金額に負の値は入れられません"),
            Map.entry("AMOUNT_RANGE_INVALID", "金額の上限は下限以上にしてください"),
            Map.entry("AMOUNT_REQUIRED", "金額は必須です"),
            Map.entry("CANONICAL_CONVERSION_FAILED", "値を取り込める形に変換できませんでした"),
            Map.entry("DATE_INVALID", "日付の形式が正しくありません"),
            Map.entry("DATE_RANGE_INVALID", "終了日は開始日以降にしてください"),
            Map.entry("DATETIME_INVALID", "日時の形式が正しくありません"),
            Map.entry("DUPLICATE_SOURCE_KEY", "ファイル内で重複しています"),
            Map.entry("EMAIL_INVALID", "メールの形式が正しくありません"),
            Map.entry("EXTERNAL_KEY_INVALID", "外部キーの形式が正しくありません"),
            Map.entry("EXTERNAL_KEY_REQUIRED", "外部キーは必須です"),
            Map.entry("FIELD_LENGTH_EXCEEDED", "文字数が上限を超えています"),
            Map.entry("FIELD_REQUIRED", "必須です"),
            Map.entry("INTEGER_INVALID", "0以上の整数で入れてください"),
            Map.entry("PHONE_INVALID", "電話の形式が正しくありません"),
            Map.entry("REFERENCE_AMBIGUOUS", "参照先を1件に特定できません"),
            Map.entry("REFERENCE_DELETED", "参照先が削除されています"),
            Map.entry("REFERENCE_IDENTITY_MISMATCH", "参照先の識別が一致しません"),
            Map.entry("REFERENCE_INVALID", "参照先が正しくありません"),
            Map.entry("REFERENCE_KEY_INVALID", "参照先の外部キーの形式が正しくありません"),
            Map.entry("REFERENCE_LOOKUP_UNKNOWN", "参照先を確認できませんでした"),
            Map.entry("REFERENCE_NOT_FOUND", "参照先が見つかりません"),
            Map.entry("REFERENCE_OUT_OF_SCOPE", "参照先が取り込める範囲の外です"),
            Map.entry("REFERENCE_REQUIRED", "参照先は必須です"),
            Map.entry("RELATIONSHIP_MISMATCH", "参照先同士の関係が一致しません"),
            Map.entry("RELATIONSHIP_UNVERIFIABLE", "参照先同士の関係を確認できませんでした"),
            Map.entry("STATE_OR_ENUM_NOT_ALLOWED", "選べない値です"));
    private static final Map<String, String> FIELDS = Map.ofEntries(
            Map.entry("externalKey", "外部キー"),
            Map.entry("companyName", "会社名"),
            Map.entry("companyNameKana", "会社名カナ"),
            Map.entry("contactPerson", "担当者名"),
            Map.entry("contactEmail", "メール"),
            Map.entry("contactPhone", "電話"),
            Map.entry("address", "住所"),
            Map.entry("commercialFlow", "商流"),
            Map.entry("trustLevel", "信用度"),
            Map.entry("deliveryPreference", "納品希望"),
            Map.entry("remarks", "備考"),
            Map.entry("fullName", "氏名"),
            Map.entry("employmentType", "雇用形態"),
            Map.entry("status", "状態"),
            Map.entry("gender", "性別"),
            Map.entry("japaneseLevel", "日本語レベル"),
            Map.entry("experienceYears", "経験年数"),
            Map.entry("birthDate", "生年月日"),
            Map.entry("nationality", "国籍"),
            Map.entry("projectName", "案件名"),
            Map.entry("requiredCount", "募集人数"),
            Map.entry("startDate", "開始日"),
            Map.entry("endDate", "終了日"),
            Map.entry("description", "案件内容"),
            Map.entry("proposedAt", "提案日時"),
            Map.entry("contractType", "契約形態"),
            Map.entry("customerExternalKey", "顧客の外部キー"),
            Map.entry("engineerExternalKey", "エンジニアの外部キー"),
            Map.entry("projectExternalKey", "案件の外部キー"),
            Map.entry("positionExternalKey", "ポジションの外部キー"),
            Map.entry("organizationExternalKey", "組織の外部キー"),
            Map.entry("costCenterExternalKey", "原価部門の外部キー"),
            Map.entry("expectedUnitPrice", "希望単価"),
            Map.entry("unitPriceMin", "単価下限"),
            Map.entry("unitPriceMax", "単価上限"),
            Map.entry("sellingPrice", "売上単価"),
            Map.entry("costPrice", "原価単価"));

    private ImportFindingLabels() { }

    public static String reason(String code) {
        return code == null ? "" : REASONS.getOrDefault(code, code);
    }

    /** 項目の表示名。特定できない場合は空文字。 */
    public static String field(String field) {
        return field == null ? "" : FIELDS.getOrDefault(field, field);
    }

    /** 旧形式（項目を持たない保存済みfinding）でも項目が一意に決まるcodeの項目。 */
    public static String impliedField(String code) {
        if (code == null) return null;
        return switch (code) {
            case "EMAIL_INVALID" -> "contactEmail";
            case "PHONE_INVALID" -> "contactPhone";
            case "EXTERNAL_KEY_REQUIRED", "EXTERNAL_KEY_INVALID", "DUPLICATE_SOURCE_KEY" -> "externalKey";
            default -> null;
        };
    }
}
