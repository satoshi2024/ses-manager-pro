package com.ses.i18n;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** #264: ポータル管理画面に英語・開発用語・内部コード（R4.2/G3）を出さない。 */
class PortalAdminWordingTest {

    @Test
    void ポータル管理の文言に開発用語と内部コードがない() throws IOException {
        String ja = Files.readString(Path.of("src/main/resources/messages.properties"), StandardCharsets.UTF_8);
        for (String line : ja.lines().filter(l -> l.startsWith("portalAdmin.") || l.startsWith("error.portal.admin.")).toList()) {
            // キー名ではなく表示文言（=の右側）を検査する
            assertThat(line.substring(line.indexOf('=') + 1))
                    .doesNotContain("portal user").doesNotContain("session")
                    .doesNotContain("version").doesNotContain("download")
                    .doesNotContain("R4.2").doesNotContain("G3")
                    .doesNotContain("User-Agent").doesNotContain("MEMBER");
        }
        for (String bundle : List.of("messages_en.properties", "messages_zh_CN.properties", "messages_ko.properties")) {
            String messages = Files.readString(Path.of("src/main/resources", bundle), StandardCharsets.UTF_8);
            for (String line : messages.lines().filter(l -> l.startsWith("portalAdmin.")).toList()) {
                assertThat(line).as(bundle).doesNotContain("R4.2").doesNotContain("G3");
            }
        }
        String template = Files.readString(
                Path.of("src/main/resources/templates/portal-admin/list.html"), StandardCharsets.UTF_8);
        assertThat(template)
                .doesNotContain("portal user").doesNotContain("有効session")
                .doesNotContain("R4.2").doesNotContain("（G3）")
                .doesNotContain("User-Agent").doesNotContain("新しいversion");
        String js = Files.readString(
                Path.of("src/main/resources/static/js/modules/portal-admin.js"), StandardCharsets.UTF_8);
        // 役割は表示名、日時は通常表記（T区切りの生値やADMIN/MEMBERをそのまま出さない）
        assertThat(js)
                .doesNotContain("esc(inv.role)").doesNotContain("esc(inv.expiresAt)")
                .doesNotContain("customer_id / bp_company_id")
                .contains("portalAdmin.invitations.roleAdmin")
                .contains("portalDateTime(inv.expiresAt)");
    }
}
