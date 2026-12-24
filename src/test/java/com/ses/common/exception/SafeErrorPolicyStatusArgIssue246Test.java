package com.ses.common.exception;

import org.junit.jupiter.api.Test;
import org.springframework.context.MessageSource;
import org.springframework.context.support.ResourceBundleMessageSource;

import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** #246 業務エラーの状態名差し込みが「入力値」に置き換わる問題の回帰テスト。 */
class SafeErrorPolicyStatusArgIssue246Test {

    private static MessageSource bundledMessageSource() {
        ResourceBundleMessageSource source = new ResourceBundleMessageSource();
        source.setBasename("messages");
        source.setDefaultEncoding("UTF-8");
        source.setFallbackToSystemLocale(false);
        source.setUseCodeAsDefaultMessage(true);
        return source;
    }

    private static String resolve(BusinessException exception) {
        return SafeErrorPolicy.resolveBusinessMessage(exception, bundledMessageSource(), Locale.JAPANESE);
    }

    @Test
    void 状態遷移エラーの状態名はそのまま表示される() {
        assertEquals("この状態（取消）では編集できません",
                resolve(BusinessException.of(409, "error.order.notEditable", "取消")));
        assertEquals("許可されていない状態遷移です（下書き→完了）",
                resolve(BusinessException.of(409, "error.order.statusTransitionInvalid", "下書き", "完了")));
        assertEquals("「発行済」から「取消」へは変更できません",
                resolve(BusinessException.of(409, "error.quotation.statusTransitionInvalid", "発行済", "取消")));
    }

    @Test
    void 条件差分承認の案内と操作ラベルは入力値にならない() {
        // #1245: 下書き注文の条件差分申請は「下書き→入力値」ではなく受領確認を案内する。
        assertEquals("条件差分の承認申請は受領確認の後に行ってください（現在の状態: 下書き）",
                resolve(BusinessException.of(409, "error.order.conditionDiffApprovalNotReady", "下書き")));
        // #1246: 配置の承認申請もサーバ固定の操作ラベルとして表示される。
        String message = resolve(BusinessException.of(400, "error.staffing.invalidTransition",
                "確定", "承認申請"));
        assertFalse(message.contains("入力値"), message);
    }

    @Test
    void 状態名の形でない値は従来どおり入力値に置き換わる() {
        String message = resolve(BusinessException.of(409, "error.order.notEditable", "user@example.com"));
        assertEquals("この状態（入力値）では編集できません", message);
        assertFalse(message.contains("user@example.com"));

        String withDigits = resolve(BusinessException.of(409, "error.order.statusTransitionInvalid",
                "下書き", "完了123"));
        assertEquals("許可されていない状態遷移です（下書き→入力値）", withDigits);
    }

    @Test
    void 状態名の形をした任意の文字列は通さない() {
        // 漢字・かな16文字以内でも、既知の状態語彙でなければ通さない
        // （利用者が送ったnewStatusに氏名等を入れても表示されない）。
        String message = resolve(BusinessException.of(409, "error.order.statusTransitionInvalid",
                "下書き", "山田太郎"));
        assertEquals("許可されていない状態遷移です（下書き→入力値）", message);
        assertFalse(message.contains("山田太郎"));
    }

    @Test
    void 英語コードの状態値も既知語彙なら表示される() {
        String message = resolve(BusinessException.of(400, "error.survey.invalidTransition",
                "DRAFT", "ACTIVE"));
        assertFalse(message.contains("入力値"), message);
    }

    @Test
    void 状態遷移以外のkeyの文字列引数は通さない() {
        // 状態遷移以外のkeyでは、状態名の形をした文字列でも通さない。
        String message = resolve(BusinessException.of(400, "error.invoice.statusInvalid", "山田太郎"));
        assertEquals("不正なステータスです: 入力値", message);
    }
}
