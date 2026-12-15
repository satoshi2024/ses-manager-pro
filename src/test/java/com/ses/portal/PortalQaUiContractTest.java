package com.ses.portal;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ブラウザQAの画面契約（#652・#654・#655）。
 * 社内請求一覧にポータル登録が出ること、復旧コードが自動遷移で消えないこと、
 * MFA設定がURI文字列ではなくQRのSVGを描くことを固定する。
 */
class PortalQaUiContractTest {

    @Test
    void 社内請求一覧は受領確認と支払予定日と問い合わせを表示する() throws Exception {
        String html = Files.readString(Path.of("src/main/resources/templates/invoice/list.html"));
        assertTrue(html.contains("invoice.table.portalRegistration"));
        String js = Files.readString(Path.of("src/main/resources/static/js/modules/invoice.js"));
        assertTrue(js.contains("invoicePortalRegistrationCell(inv)"));
        assertTrue(js.contains("inv.receivedConfirmedAt"));
        assertTrue(js.contains("inv.paymentExpectedDate"));
        // 顧客の入力はそのままHTMLへ入れない
        assertTrue(js.contains("SES.escapeHtml(inv.portalInquiry)"));
    }

    @Test
    void 復旧コードは控えた確認の後だけ次へ進み自動遷移しない() throws Exception {
        String js = Files.readString(Path.of("src/main/resources/static/portal/js/portal.js"));
        assertFalse(js.contains("setTimeout"), "時間経過で復旧コードの画面から遷移しない");
        assertTrue(js.contains("$('#mfaRecoverySaved').is(':checked')"));
        assertTrue(js.contains("$('#mfaRecoveryContinue').prop('disabled', !$(this).is(':checked'))"));
        String html = Files.readString(Path.of("src/main/resources/templates/portal/login.html"));
        assertTrue(html.contains("id=\"mfaRecoverySaved\""));
        assertTrue(html.contains("id=\"mfaRecoveryContinue\" disabled"));
    }

    @Test
    void mfa設定はserver生成のQRのSVGを描きURI文字列を返さない() throws Exception {
        var fields = Arrays.stream(com.ses.dto.portal.PortalMfaSetupDto.class.getDeclaredFields())
                .map(java.lang.reflect.Field::getName).toList();
        assertTrue(fields.contains("qrSvg"));
        assertFalse(fields.contains("otpauthUri"));
        String js = Files.readString(Path.of("src/main/resources/static/portal/js/portal.js"));
        assertTrue(js.contains("renderQr(setup.qrSvg)"));
        assertTrue(js.contains("parseFromString(qrSvg || '', 'image/svg+xml')"));
        assertFalse(js.contains("setup.otpauthUri"));
        // 社内MFAと同じ自前encoderの出力は図形だけで、secretの文字列を含まない
        String svg = com.ses.common.qr.QrCode.encodeUtf8(
                "otpauth://totp/SES:user@example.com?secret=JBSWY3DPEHPK3PXP&issuer=SES").toSvg();
        assertTrue(svg.startsWith("<svg "));
        assertFalse(svg.contains("JBSWY3DPEHPK3PXP"));
    }
}
