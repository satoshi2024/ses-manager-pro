package com.ses.config;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #1187 追加指摘: Referrer-Policy が通常画面・API・静的ファイルに無く /activate だけに付いていた。
 * 全応答（内部・metrics・portal の各 chain と、security chain より前の遮断応答）に
 * /activate と同じ no-referrer が付く設定であることを固定する。CSP（img-src）も緩めない。
 */
class SecurityHeadersContractTest {

    @Test
    void 全chainと遮断応答にReferrerPolicyが付く() throws Exception {
        String security = read("src/main/java/com/ses/config/SecurityConfig.java");
        // 内部・metrics chain 共通の applyTransportSecurity に付ける（CSP は従来どおり）
        assertThat(security).contains("referrerPolicy", "ReferrerPolicy.NO_REFERRER",
                "img-src 'self' data: blob:");

        String portal = read("src/main/java/com/ses/config/PortalSecurityConfig.java");
        assertThat(portal).contains("referrerPolicy", "ReferrerPolicy.NO_REFERRER");

        // security chain より前で応答を書く filter の遮断・拒否応答
        assertThat(read("src/main/java/com/ses/config/feature/FeatureSwitchFilter.java"))
                .contains("response.setHeader(\"Referrer-Policy\", \"no-referrer\")");
        assertThat(read("src/main/java/com/ses/backup/quiesce/BackupWriteGateFilter.java"))
                .contains("response.setHeader(\"Referrer-Policy\", \"no-referrer\")");

        // /activate の既存値と整合している
        assertThat(read("src/main/java/com/ses/controller/page/ActivationPageController.java"))
                .contains("response.setHeader(\"Referrer-Policy\", \"no-referrer\")");
    }

    private static String read(String path) throws Exception {
        return Files.readString(Path.of(path), StandardCharsets.UTF_8);
    }
}
