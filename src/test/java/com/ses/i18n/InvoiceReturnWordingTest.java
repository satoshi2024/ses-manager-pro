package com.ses.i18n;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #1252: 返還請求書の確認文は実際の挙動に合わせる。
 * 累計全額返還で原請求書は「返還済」になり入金・督促の対象から外れ、
 * 一部返還では「一部返還」（残額まで入金済みなら「入金済」）になるため、
 * 「元の請求書は変更されません」という旧案内を残さない。
 * 確認キーと、画面に実際に表示される返還モーダルの説明文の双方を固定する。
 */
class InvoiceReturnWordingTest {

    /** bundle -> [全額返還時の状態表記, 一部返還時の状態表記, 入金済みの状態表記] */
    private static final Map<String, List<String>> STATUS_LABELS = Map.of(
            "messages.properties", List.of("返還済", "一部返還", "入金済"),
            "messages_en.properties", List.of("Returned", "Partially returned", "Paid"),
            "messages_zh_CN.properties", List.of("已返还", "部分返还", "已收款"),
            "messages_ko.properties", List.of("반환 완료", "부분 반환", "수금완료"));

    private static final List<String> STALE_PHRASES = List.of(
            "元の請求書は変更されません",
            "The original invoice will not be changed",
            "原发票不会被修改",
            "원본 청구서는 변경되지 않습니다");

    @Test
    void 返還の確認文と説明文が実際の状態遷移を案内する() throws IOException {
        for (Map.Entry<String, List<String>> entry : STATUS_LABELS.entrySet()) {
            Properties props = new Properties();
            try (Reader reader = Files.newBufferedReader(
                    Path.of("src/main/resources", entry.getKey()), StandardCharsets.UTF_8)) {
                props.load(reader);
            }
            String confirm = props.getProperty("invoice.confirm.return");
            assertThat(confirm).as(entry.getKey() + " invoice.confirm.return")
                    .isNotBlank()
                    .contains("{invoiceNo}")
                    .contains(entry.getValue().toArray(new String[0]));
            String description = props.getProperty("invoice.return.description");
            assertThat(description).as(entry.getKey() + " invoice.return.description")
                    .isNotBlank()
                    .contains(entry.getValue().toArray(new String[0]));
            for (String stale : STALE_PHRASES) {
                assertThat(confirm).as(entry.getKey()).doesNotContain(stale);
                assertThat(description).as(entry.getKey()).doesNotContain(stale);
            }
        }
    }
}
