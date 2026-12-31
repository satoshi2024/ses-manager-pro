package com.ses.service.impl;

import com.ses.common.exception.BusinessException;
import com.ses.entity.SystemConfig;
import com.ses.service.SystemConfigService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * #1688: システム設定の一括保存で、画面を開いた時の値（expectedValue）と現在のDB値が
 * 違う行があれば409で全体を断り、別の管理者の変更を古い画面の値で戻さないこと。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
@org.springframework.test.context.jdbc.Sql(scripts = "/sql/engineer-schema-h2.sql")
@com.ses.test.EnableDefaultTenantTestContext
class SystemConfigUpdateAllExpectedValueTest {

    @Autowired
    private SystemConfigService systemConfigService;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void seed() {
        jdbcTemplate.update("DELETE FROM m_system_config WHERE config_key IN "
                + "('company.name', 'company.address', 'notification.webhook-url', 'company.phone')");
        jdbcTemplate.update("INSERT INTO m_system_config (config_key, config_value, description) "
                + "VALUES ('company.name', '旧社名', '会社名')");
        jdbcTemplate.update("INSERT INTO m_system_config (config_key, config_value, description) "
                + "VALUES ('company.address', '旧住所', '住所')");
        jdbcTemplate.update("INSERT INTO m_system_config (config_key, config_value, description) "
                + "VALUES ('notification.webhook-url', 'https://hooks.example.com/secret', 'Webhook')");
    }

    private SystemConfig row(String key, String value, String expected) {
        SystemConfig c = new SystemConfig(key, value, "desc");
        c.setExpectedValue(expected);
        return c;
    }

    private SystemConfig maskedRow(String value, String openedValue) {
        SystemConfig c = row("notification.webhook-url", value, "********");
        c.setExpectedValueFingerprint(SystemConfigService.maskedValueFingerprint(openedValue));
        return c;
    }

    private String dbValue(String key) {
        List<String> values = jdbcTemplate.queryForList(
                "SELECT config_value FROM m_system_config WHERE config_key = ?", String.class, key);
        return values.isEmpty() ? null : values.get(0);
    }

    @Test
    void 別々の項目を変えた二人の変更は両方残る() {
        // A が company.name を変えて保存
        systemConfigService.updateAll(List.of(row("company.name", "A社名", "旧社名")));
        // B は開いたままの画面で company.address だけを変えて保存（変更行だけ送る）
        systemConfigService.updateAll(List.of(row("company.address", "B住所", "旧住所")));

        assertEquals("A社名", dbValue("company.name"), "Aの変更が古い値へ戻らない");
        assertEquals("B住所", dbValue("company.address"));
    }

    @Test
    void 同じ項目を変えた後の人は409になり先の値が残る() {
        systemConfigService.updateAll(List.of(row("company.name", "A社名", "旧社名")));

        BusinessException ex = assertThrows(BusinessException.class, () ->
                systemConfigService.updateAll(List.of(row("company.name", "B社名", "旧社名"))));
        assertEquals(409, ex.getCode());
        assertEquals("error.common.optimisticLock", ex.getMessageKey());
        assertEquals("A社名", dbValue("company.name"));
    }

    @Test
    void 一項目でも競合したら同じ送信の他の項目も保存されない() {
        systemConfigService.updateAll(List.of(row("company.name", "A社名", "旧社名")));

        assertThrows(BusinessException.class, () -> systemConfigService.updateAll(List.of(
                row("company.address", "B住所", "旧住所"),
                row("company.name", "B社名", "旧社名"))));
        assertEquals("旧住所", dbValue("company.address"), "競合した送信の他の項目も書かれない");
        assertEquals("A社名", dbValue("company.name"));
    }

    @Test
    void 伏せ字の項目を触らずに保存しても秘密の値は変わらない() {
        systemConfigService.updateAll(List.of(
                row("notification.webhook-url", "********", "********"),
                row("company.name", "新社名", "旧社名")));

        assertEquals("https://hooks.example.com/secret", dbValue("notification.webhook-url"));
        assertEquals("新社名", dbValue("company.name"));
    }

    @Test
    void 行が無いキーは未設定として開いた場合だけ作れる() {
        systemConfigService.updateAll(List.of(row("company.phone", "03-0000-0000", "")));
        assertEquals("03-0000-0000", dbValue("company.phone"));

        // 既に値があるのに「未設定として開いた」画面からの保存は競合
        BusinessException ex = assertThrows(BusinessException.class, () ->
                systemConfigService.updateAll(List.of(row("company.phone", "03-1111-1111", ""))));
        assertEquals(409, ex.getCode());
        assertEquals("03-0000-0000", dbValue("company.phone"));
    }

    @Test
    void expectedValue未送信の内部呼出しは従来どおり書ける() {
        systemConfigService.updateAll(List.of(new SystemConfig("company.name", "内部更新", "会社名")));
        assertEquals("内部更新", dbValue("company.name"));
    }

    @Test
    void 伏せ字項目は開いた時のfingerprintが合えば変更できる() {
        // 空へのクリアはWebhook URL検証を通らないため、DNSに依存せず確かめられる。
        systemConfigService.updateAll(List.of(
                maskedRow("", "https://hooks.example.com/secret")));

        assertEquals("", dbValue("notification.webhook-url"));
    }

    @Test
    void 伏せ字項目を先に変えた人がいれば古いfingerprintは409で他項目も保存されない() {
        // A が先にクリアする。
        systemConfigService.updateAll(List.of(
                maskedRow("", "https://hooks.example.com/secret")));

        // B は開いたままの画面（変更前のfingerprint）で新しいURLへ変えようとする。
        BusinessException ex = assertThrows(BusinessException.class, () ->
                systemConfigService.updateAll(List.of(
                        row("company.name", "B社名", "旧社名"),
                        maskedRow("https://hooks.example.com/b-secret",
                                "https://hooks.example.com/secret"))));
        assertEquals(409, ex.getCode());
        assertEquals("error.common.optimisticLock", ex.getMessageKey());
        assertEquals("", dbValue("notification.webhook-url"), "Aの変更が古い画面で上書きされない");
        assertEquals("旧社名", dbValue("company.name"), "競合した送信の他の項目も書かれない");
    }

    @Test
    void 未設定として開いた画面は先に設定された伏せ字項目を上書きできない() {
        // 開いた時は未設定（空）のfingerprintだが、現在は値が入っている。
        BusinessException ex = assertThrows(BusinessException.class, () ->
                systemConfigService.updateAll(List.of(maskedRow("", ""))));
        assertEquals(409, ex.getCode());
        assertEquals("https://hooks.example.com/secret", dbValue("notification.webhook-url"));
    }
}
