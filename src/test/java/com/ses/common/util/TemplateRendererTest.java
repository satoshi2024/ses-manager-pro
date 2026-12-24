package com.ses.common.util;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * テンプレート置換の単体テスト（P8 Task5）。
 */
class TemplateRendererTest {

    @Test
    void render_複数の変数を置換する() {
        String result = TemplateRenderer.render(
                "{{engineerName}}さんを{{projectName}}にご提案します（単価{{unitPrice}}万円）",
                Map.of("engineerName", "山田", "projectName", "金融PJ", "unitPrice", "70"));
        assertEquals("山田さんを金融PJにご提案します（単価70万円）", result);
    }

    @Test
    void render_未定義の変数は空文字になる() {
        String result = TemplateRenderer.render("{{a}}/{{missing}}", Map.of("a", "X"));
        assertEquals("X/", result);
    }

    @Test
    void render_nullテンプレートは空文字() {
        assertEquals("", TemplateRenderer.render(null, Map.of()));
    }

    @Test
    void render_置換値に含まれるドル記号や円マークが誤解釈されない() {
        String result = TemplateRenderer.render("金額: {{amount}}", Map.of("amount", "$100 \\ ¥200"));
        assertEquals("金額: $100 \\ ¥200", result);
    }

    @Test
    void unresolvedKeys_未定義と空値を未解決として返す_1172() {
        assertEquals(java.util.List.of("sender_name", "age"),
                TemplateRenderer.unresolvedKeys("{customer_name} {sender_name} {age}歳",
                        Map.of("customerName", "顧客", "age", " ")));
    }

    @Test
    void hasMalformedBraces_閉じていない波括弧を検出する_1172() {
        org.junit.jupiter.api.Assertions.assertTrue(TemplateRenderer.hasMalformedBraces("本文 {sender_name"));
        org.junit.jupiter.api.Assertions.assertTrue(TemplateRenderer.hasMalformedBraces("本文 }"));
        org.junit.jupiter.api.Assertions.assertFalse(TemplateRenderer.hasMalformedBraces("{sender_name}様"));
    }

    @Test
    void render_株式会社が会社名にも入っていれば二重化しない_1172() {
        // 面接日程・合意・紹介等のひな形が「株式会社{customer_name}」でも二重にならない
        assertEquals("IT31 東都システム株式会社\n担当者様",
                TemplateRenderer.render("株式会社{customer_name}\n{contact_person}様",
                        Map.of("customer_name", "IT31 東都システム株式会社", "contact_person", "担当者")));
        assertEquals("株式会社ABC",
                TemplateRenderer.render("株式会社{customer_name}", Map.of("customer_name", "株式会社ABC")));
        assertEquals("ABC株式会社",
                TemplateRenderer.render("{customer_name}株式会社", Map.of("customer_name", "ABC株式会社")));
        // 会社名に法人格が無ければ、ひな形側の「株式会社」は従来どおり付ける
        assertEquals("株式会社ABC",
                TemplateRenderer.render("株式会社{customer_name}", Map.of("customer_name", "ABC")));
        // camelCase のパラメータでも同じ
        assertEquals("ABC株式会社",
                TemplateRenderer.render("株式会社{customer_name}", Map.of("customerName", "ABC株式会社")));
        // 会社名側が略称（（株）/(株)）でも、ひな形側の法人格を落として二重化しない
        assertEquals("（株）ABC",
                TemplateRenderer.render("株式会社{customer_name}", Map.of("customer_name", "（株）ABC")));
        assertEquals("ABC（株）",
                TemplateRenderer.render("{customer_name}株式会社", Map.of("customer_name", "ABC（株）")));
        assertEquals("(株)ABC",
                TemplateRenderer.render("（株）{customer_name}", Map.of("customer_name", "(株)ABC")));
        assertEquals("ABC(株)",
                TemplateRenderer.render("{customer_name}（株）", Map.of("customer_name", "ABC(株)")));
        assertEquals("株式会社ABC",
                TemplateRenderer.render("(株){customer_name}", Map.of("customer_name", "株式会社ABC")));
    }

    @Test
    void emailTemplateVariables_未知変数は保存時に弾く_1172() {
        com.ses.common.exception.BusinessException e = org.junit.jupiter.api.Assertions.assertThrows(
                com.ses.common.exception.BusinessException.class,
                () -> EmailTemplateVariables.validate("件名", "{foo_bar}様"));
        assertEquals("error.emailTemplate.unknownVariable", e.getMessageKey());
        // 既知変数は snake/camel どちらでも可
        EmailTemplateVariables.validate("{engineer_initial}様", "{senderName} / {interview_date_1}");
    }
}
