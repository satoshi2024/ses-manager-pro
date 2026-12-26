package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #767: 退社済み要員の詳細画面に退社の印が出て、ログインアカウントの
 * 紐付け選択肢が出ないことの画面契約。サーバー側の拒否は
 * EngineerAccountLinkServiceImplTest / EngineerAccountLinkApiControllerTest が固定する。
 */
class Issue767ResignedEngineerDetailUiContractTest {

    private static String read(String relative) throws Exception {
        return Files.readString(Path.of("src/main/resources").resolve(relative), StandardCharsets.UTF_8)
                .replace("\r\n", "\n");
    }

    @Test
    void 詳細画面は状態の横に退社済みバッジを出す() throws Exception {
        String js = read("static/js/modules/engineer-detail.js");

        assertThat(js).contains("eng.resignedAt");
        assertThat(js).contains("SES.i18n.t('engineer.resigned.badge', [eng.resignedAt])");
        assertThat(js).contains("resignedBadge");
    }

    @Test
    void ライフサイクル起票の要員候補は退社済みに退社日付きの表示を付ける() throws Exception {
        String js = read("static/js/modules/lifecycle.js");

        // 候補には退社済みも含める（includeResigned）ため、名前だけでは区別できない。
        // 退社済みの選択肢には既存の退社済み表示（退社日付き）を付ける。
        assertThat(js).contains("includeResigned: true");
        assertThat(js).contains("e.resignedAt");
        assertThat(js).contains("SES.i18n.t('engineer.resigned.badge', [e.resignedAt])");
    }

    @Test
    void 紐付け候補が空なら選択肢とボタンを隠して理由を出す() throws Exception {
        String js = read("static/js/modules/engineer-account-link.js");

        // 退社者は候補APIが emptyReason=RESIGNED を返す。空のときは
        // セレクトと紐付けボタンを隠し、理由の案内文だけを出す。
        assertThat(js).contains("data.data.emptyReason");
        assertThat(js).contains("sel.classList.toggle('d-none', empty)");
        assertThat(js).contains("linkBtn.classList.toggle('d-none', empty)");
        assertThat(js).contains("SES.i18n.t('engineer.accountLink.empty.' + reason)");
    }
}
