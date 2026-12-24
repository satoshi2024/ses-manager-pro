package com.ses.common.util;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * メールテンプレートで使える変数のカタログと保存時検証（#1172）。
 *
 * <p>従来は存在しない変数や閉じていない波括弧を保存でき、
 * そのまま客先へ送られていた。保存時に未知変数・不正な波括弧を弾く。
 * 変数は snake_case が正で、camelCase 表記も同じ変数として受け付ける
 * （{@link TemplateRenderer} の解決規則と揃える）。
 */
public final class EmailTemplateVariables {

    /** 利用可能な変数（snake_case）。画面のヒント表示と一致させること。 */
    public static final Set<String> KNOWN_VARIABLES = Set.of(
            "customer_name", "contact_person", "company_name",
            "sender_name", "sender_phone", "sender_email",
            "engineer_name", "engineer_initial", "project_name",
            "main_skill", "main_skills", "gender", "age", "experience_years",
            "japanese_level", "available_date", "expected_price", "unit_price",
            "resume_summary",
            "interview_date", "interview_date_1", "interview_date_2", "interview_date_3",
            "interview_format", "interview_duration",
            "interview_datetime", "interview_location", "meeting_url",
            "participant_name", "participant_names",
            "proposal_date", "settlement_min", "settlement_max",
            "invoice_no", "billing_month", "total", "balance", "due_date", "overdue_days");

    private EmailTemplateVariables() {
    }

    public static boolean isKnown(String key) {
        if (key == null) {
            return false;
        }
        return KNOWN_VARIABLES.contains(key) || KNOWN_VARIABLES.contains(camelToSnake(key));
    }

    /**
     * 件名・本文の変数を検証する。未知変数・閉じていない波括弧があれば業務エラー（400）。
     * 既存テンプレート（初期データ含む）は全て既知変数だけで書かれている。
     */
    public static void validate(String subjectTemplate, String bodyTemplate) {
        for (String template : new String[]{subjectTemplate, bodyTemplate}) {
            if (template == null) {
                continue;
            }
            if (TemplateRenderer.hasMalformedBraces(template)) {
                throw com.ses.common.exception.BusinessException.of(
                        400, "error.emailTemplate.malformedVariable");
            }
            Set<String> unknown = new LinkedHashSet<>();
            for (String key : TemplateRenderer.variables(template)) {
                if (!isKnown(key)) {
                    unknown.add("{" + key + "}");
                }
            }
            if (!unknown.isEmpty()) {
                throw com.ses.common.exception.BusinessException.of(
                        400, "error.emailTemplate.unknownVariable", String.join(", ", unknown));
            }
        }
    }

    /** 件名・本文を通して未解決（未定義・空値）の変数キーを出現順で返す。 */
    public static List<String> unresolvedKeys(String subjectTemplate, String bodyTemplate,
                                              java.util.Map<String, String> params) {
        LinkedHashSet<String> unresolved = new LinkedHashSet<>();
        unresolved.addAll(TemplateRenderer.unresolvedKeys(subjectTemplate, params));
        unresolved.addAll(TemplateRenderer.unresolvedKeys(bodyTemplate, params));
        return List.copyOf(unresolved);
    }

    private static String camelToSnake(String s) {
        StringBuilder out = new StringBuilder(s.length() + 4);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isUpperCase(c)) {
                out.append('_').append(Character.toLowerCase(c));
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }
}
