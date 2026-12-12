package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** #261: 監査ログのメソッド絞り込みで、実際に記録される種類を選べること。 */
class AuditLogMethodOptionsTest {

    @Test
    void メソッド選択肢にAUTHとSECURITYとACTIVATIONがある() throws IOException {
        String template = Files.readString(
                Path.of("src/main/resources/templates/audit-log/list.html"), StandardCharsets.UTF_8);
        for (String method : List.of("GET", "POST", "PUT", "PATCH", "DELETE",
                "AUTH", "SECURITY", "ACTIVATION")) {
            assertThat(template).as(method).contains("<option value=\"" + method + "\"");
        }
        for (String bundle : List.of("messages.properties", "messages_en.properties",
                "messages_zh_CN.properties", "messages_ko.properties")) {
            String messages = Files.readString(
                    Path.of("src/main/resources", bundle), StandardCharsets.UTF_8);
            assertThat(messages).as(bundle)
                    .contains("auditLog.method.auth=")
                    .contains("auditLog.method.security=")
                    .contains("auditLog.method.activation=");
        }
    }
}
