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
 * #500: 存在しない案件詳細を開いたとき「読み込み中...」のまま固まらず、
 * エラー案内と一覧へ戻る導線が出ることを実物の my-lifecycle.js で確かめる。
 */
class MyLifecycleDetailErrorIssue500JsTest {

    @Test
    void 詳細取得失敗時はエラー表示と一覧への導線を出す() throws IOException, InterruptedException {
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
                function el(id) {
                    if (!elements[id]) {
                        elements[id] = { id: id, value: '', textContent: '読み込み中...', innerHTML: '',
                            style: {}, className: '' };
                    }
                    return elements[id];
                }
                global.document = {
                    getElementById: el,
                    querySelector: () => null,
                    querySelectorAll: () => [],
                    addEventListener: () => {}
                };
                global.$ = () => ({ ready: () => {} });
                global.bootstrap = { Modal: function () { return { show: () => {}, hide: () => {} }; } };
                global.SES = {
                    i18n: { t: (key, fallback) => (typeof fallback === 'string' ? fallback : key) },
                    escapeHtml: (value) => String(value),
                    toast: { success: () => {}, error: () => {}, warning: () => {} },
                    api: { get: async () => { throw new Error('404'); } }
                };
                eval(require('fs').readFileSync(process.argv[2], 'utf8'));

                (async () => {
                    await SES.myLifecycle.loadDetail(999999);
                    assert.strictEqual(el('myCaseTitleHeader').textContent, '手続き案件が見つかりません');
                    assert.ok(el('myTasksTableBody').innerHTML.includes('href="/my/lifecycle"'), 'back link');
                    assert.ok(el('myTasksTableBody').innerHTML.includes('マイライフサイクル一覧へ戻る'), 'back label');
                    assert.ok(!el('myTasksTableBody').innerHTML.includes('読み込み中'), 'not stuck loading');
                    console.log('OK');
                })().catch((e) => { console.error(e); process.exit(1); });
                """;
        Path scriptFile = Files.createTempFile("my-lifecycle-500-", ".js");
        try {
            Files.writeString(scriptFile, script, StandardCharsets.UTF_8);
            Process process = new ProcessBuilder("node", scriptFile.toString(),
                    "src/main/resources/static/js/modules/my-lifecycle.js")
                    .redirectErrorStream(true).start();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(process.waitFor(30, TimeUnit.SECONDS), "node timeout: " + output);
            assertEquals(0, process.exitValue(), output);
            assertTrue(output.contains("OK"), output);
        } finally {
            Files.deleteIfExists(scriptFile);
        }
    }
}
