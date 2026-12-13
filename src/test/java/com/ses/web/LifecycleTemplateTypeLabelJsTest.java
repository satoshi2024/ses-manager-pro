package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * #348: テンプレート管理の一覧の種別は内部コード（TRANSFER等）ではなく表示名（所属異動等）で出す。
 * 実物の {@code lifecycle.js} を Node.js で読み込んで描画結果を確かめる。
 */
class LifecycleTemplateTypeLabelJsTest {

    @Test
    void テンプレート一覧の種別は表示名で描画される() throws IOException, InterruptedException {
        boolean nodeAvailable = false;
        try {
            Process check = new ProcessBuilder("node", "-v").start();
            nodeAvailable = check.waitFor(5, TimeUnit.SECONDS) && check.exitValue() == 0;
        } catch (Exception ignored) {
            // Node.js が無い環境
        }
        if ("true".equals(System.getenv("CI"))) {
            assertTrue(nodeAvailable, "CI環境では Node.js が必須です");
        } else {
            assumeTrue(nodeAvailable, "Node.js が利用できないため skip します");
        }

        String script = """
                const assert = require('assert');
                const elements = {};
                global.window = { location: { search: '' } };
                global.document = {
                    getElementById: (id) => elements[id] || (elements[id] = { id: id, innerHTML: '', textContent: '', style: {} }),
                    querySelector: () => null,
                    querySelectorAll: () => [],
                    addEventListener: () => {}
                };
                global.$ = () => ({ ready: () => {} });
                const MESSAGES = {
                    'lifecycle.templateType.JOIN': '入社',
                    'lifecycle.templateType.TRANSFER': '所属異動',
                    'lifecycle.templateType.RESIGNATION': '退社'
                };
                global.SES = {
                    escapeHtml: (v) => String(v == null ? '' : v),
                    i18n: { t: (key, fallback) => MESSAGES[key] !== undefined ? MESSAGES[key] : (fallback || key) },
                    api: {}, toast: {}, util: {}
                };
                require(process.argv[2]);
                SES.lifecycle.renderTemplates([
                    { id: 1, name: '異動テンプレート', templateType: 'TRANSFER', versionNo: 1, validFrom: '2026-12-01', taskCount: 2, status: 'ACTIVE' },
                    { id: 2, name: '退社テンプレート', templateType: 'RESIGNATION', versionNo: 1, validFrom: '2026-12-01', taskCount: 1, status: 'ACTIVE' },
                    { id: 3, name: '入社テンプレート', templateType: 'JOIN', versionNo: 1, validFrom: '2026-12-01', taskCount: 3, status: 'INACTIVE' }
                ]);
                const html = elements['templatesTableBody'].innerHTML;
                assert.ok(html.includes('所属異動'), 'TRANSFERは所属異動と表示される: ' + html);
                assert.ok(html.includes('退社'), 'RESIGNATIONは退社と表示される: ' + html);
                assert.ok(html.includes('入社'), 'JOINは入社と表示される: ' + html);
                assert.ok(!html.includes('>TRANSFER<'), '内部コードをそのまま出さない: ' + html);
                assert.ok(!html.includes('>RESIGNATION<'), '内部コードをそのまま出さない: ' + html);
                console.log('ok');
                """;
        Path scriptFile = Files.createTempFile("lifecycle-template-type-label", ".js");
        try {
            Files.writeString(scriptFile, script, StandardCharsets.UTF_8);
            Process process = new ProcessBuilder("node", scriptFile.toString(),
                    Path.of("src/main/resources/static/js/modules/lifecycle.js").toAbsolutePath().toString())
                    .redirectErrorStream(true)
                    .start();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(process.waitFor(30, TimeUnit.SECONDS), "nodeが時間内に終わること");
            assertEquals(0, process.exitValue(), output);
        } finally {
            Files.deleteIfExists(scriptFile);
        }
    }
}
