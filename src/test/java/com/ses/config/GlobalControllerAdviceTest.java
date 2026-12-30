package com.ses.config;

import com.ses.entity.SysUser;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.ModelAttribute;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class GlobalControllerAdviceTest {

    private final GlobalControllerAdvice advice = new GlobalControllerAdvice(null, null, null);

    @Test
    void 複数階層のパスからナビゲーションキーを解決する() {
        MockHttpServletRequest request = new MockHttpServletRequest();

        request.setRequestURI("/my/timesheet/123");
        assertEquals("/my/timesheet", advice.currentNavKey(request));

        request.setRequestURI("/candidate/list");
        assertEquals("/candidate", advice.currentNavKey(request));

        request.setRequestURI("/project-ingestion");
        assertEquals("/project-ingestion", advice.currentNavKey(request));

        request.setRequestURI("/accounting/integration");
        assertEquals("/accounting/integration", advice.currentNavKey(request));
    }

    /** #1458: 登録が漏れた画面は、サイドバーで選択中にならない。 */
    @Test
    void 面談と雇用契約の期限と待遇の説明書の画面も解決する() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        for (String path : List.of("/interview", "/labor-contract-deadlines", "/my/treatment-statements")) {
            request.setRequestURI(path);
            assertEquals(path, advice.currentNavKey(request));
        }
    }

    @Test
    void 競合する接頭辞は境界と最長一致で一意に解決する() {
        MockHttpServletRequest request = new MockHttpServletRequest();

        request.setRequestURI("/my/attendance");
        assertEquals("/my/attendance", advice.currentNavKey(request));
        request.setRequestURI("/my/leave");
        assertEquals("/my/leave", advice.currentNavKey(request));
        request.setRequestURI("/work-record/attendance");
        assertEquals("/work-record/attendance", advice.currentNavKey(request));
        request.setRequestURI("/leave");
        assertEquals("/leave", advice.currentNavKey(request));
        request.setRequestURI("/approval/routes");
        assertEquals("/approval/routes", advice.currentNavKey(request));

        request.setRequestURI("/engineer-change-requests/42");
        assertEquals("/engineer-change-requests", advice.currentNavKey(request));
        request.setRequestURI("/engineer/detail");
        assertEquals("/engineer", advice.currentNavKey(request));
        request.setRequestURI("/contract-document");
        assertEquals("/contract-document", advice.currentNavKey(request));
        request.setRequestURI("/contract/42");
        assertEquals("/contract", advice.currentNavKey(request));
        request.setRequestURI("/compliance-gate");
        assertEquals("/compliance-gate", advice.currentNavKey(request));
        request.setRequestURI("/compliance");
        assertEquals("/compliance", advice.currentNavKey(request));

        // #1573 / #1574: 銀行明細・freeeとの比較は仕訳・下書きではなくそれぞれの項目を選択中にする
        request.setRequestURI("/general-ledger/bank-statements");
        assertEquals("/general-ledger/bank-statements", advice.currentNavKey(request));
        request.setRequestURI("/general-ledger/comparison");
        assertEquals("/general-ledger/comparison", advice.currentNavKey(request));
        request.setRequestURI("/general-ledger");
        assertEquals("/general-ledger/entries", advice.currentNavKey(request));
        request.setRequestURI("/general-ledger/entries");
        assertEquals("/general-ledger/entries", advice.currentNavKey(request));
        request.setRequestURI("/general-ledger/etax");
        assertEquals("/general-ledger/etax", advice.currentNavKey(request));
        request.setRequestURI("/general-ledger/eltax");
        assertEquals("/general-ledger/eltax", advice.currentNavKey(request));

        // #1536 P0-1: 発行法人プロフィールはシステム設定とは別の選択キーにする
        request.setRequestURI("/system-config/issuer-profile");
        assertEquals("/system-config/issuer-profile", advice.currentNavKey(request));
        request.setRequestURI("/system-config/issuer-profile/edit");
        assertEquals("/system-config/issuer-profile", advice.currentNavKey(request));
        request.setRequestURI("/system-config");
        assertEquals("/system-config", advice.currentNavKey(request));
    }

    // #1280: ヘッダー表示名。CustomErrorController も同じメソッドを呼ぶため、
    // 消えるとコンパイルが落ち、@ModelAttribute が外れると名前の代わりにログインIDが出る。
    @Test
    void ヘッダー表示名は氏名を優先し前後の空白を除く() throws Exception {
        assertEquals("currentDisplayName", GlobalControllerAdvice.class
                .getMethod("currentDisplayName", Authentication.class)
                .getAnnotation(ModelAttribute.class).value());
        assertEquals("山田 太郎", advice.currentDisplayName(authentication("yamada", " 山田 太郎 ")));
    }

    @Test
    void ヘッダー表示名は氏名が空ならログインIDを出す() {
        assertEquals("yamada", advice.currentDisplayName(authentication("yamada", "  ")));
        assertEquals("yamada", advice.currentDisplayName(authentication("yamada", null)));
    }

    @Test
    void ヘッダー表示名は認証が無ければ空文字を出す() {
        assertEquals("", advice.currentDisplayName(null));
    }

    private Authentication authentication(String username, String realName) {
        SysUser sysUser = new SysUser();
        sysUser.setUsername(username);
        sysUser.setRealName(realName);
        return new UsernamePasswordAuthenticationToken(new LoginUser(sysUser, List.of()), null, List.of());
    }
}
