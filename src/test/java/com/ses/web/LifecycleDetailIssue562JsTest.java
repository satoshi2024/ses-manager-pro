package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * #562: 管理画面のライフサイクル詳細（/lifecycle/{id}）で、
 * (1) 証跡書類を数値の文書ID手入力ではなく、要員に紐付いた書類の名称から選ばせること、
 * (2) 存在しない案件で「読み込み中...」のまま固まらず、案内と一覧への導線を出すこと、を確かめる。
 */
class LifecycleDetailIssue562JsTest {

    private static final Path TEMPLATE = Path.of("src/main/resources/templates/lifecycle/detail.html");

    @Test
    void 証跡欄は内部コードと数値の文書ID入力を出さず書類選択にする() throws IOException {
        String html = Files.readString(TEMPLATE, StandardCharsets.UTF_8);
        assertFalse(html.contains("(DOCUMENT_LINK)"), "証跡欄のラベルに内部コードを出さない");
        assertFalse(html.contains("type=\"number\" class=\"form-control bg-dark border-secondary text-light\" id=\"completeDocumentId\""),
                "文書IDの数値入力を残さない");
        assertTrue(html.contains("<select class=\"form-select bg-dark border-secondary text-light\" id=\"completeDocumentId\""),
                "書類は選択欄で選ぶ");
        assertTrue(html.contains("#{lifecycle.detail.evidenceDocument}"));
    }

    @Test
    void 詳細取得失敗時の案内と証跡書類の候補描画() throws IOException, InterruptedException {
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
                            style: {}, className: '', disabled: false };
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
                const requested = [];
                global.SES = {
                    i18n: { t: (key, fallback) => (typeof fallback === 'string' ? fallback : key) },
                    escapeHtml: (value) => String(value).replace(/</g, '&lt;'),
                    toast: { success: () => {}, error: () => {}, warning: () => {} },
                    api: { get: async (url) => {
                        requested.push(url);
                        if (url.endsWith('/evidence-documents')) {
                            return [{ id: 7, title: '雇用契約書', documentNo: 'DOC-1' }];
                        }
                        throw new Error('404');
                    } }
                };
                eval(require('fs').readFileSync(process.argv[2], 'utf8'));

                (async () => {
                    el('btnHoldCase').style.display = 'inline-block';
                    await SES.lifecycle.loadDetail(999999999);
                    assert.strictEqual(el('caseTitleHeader').textContent, '案件が見つかりません');
                    assert.strictEqual(el('engineerNameHeader').textContent, '-');
                    assert.strictEqual(el('btnHoldCase').style.display, 'none');
                    assert.ok(el('tasksTableBody').innerHTML.includes('href="/lifecycle"'), 'back link');
                    assert.ok(!el('tasksTableBody').innerHTML.includes('読み込み中'), 'not stuck loading');

                    await SES.lifecycle.loadEvidenceDocuments(55);
                    assert.ok(requested.includes('/api/lifecycle/tasks/55/evidence-documents'), requested.join(','));
                    const select = el('completeDocumentId');
                    assert.strictEqual(select.disabled, false);
                    assert.ok(select.innerHTML.includes('value="7"'), select.innerHTML);
                    assert.ok(select.innerHTML.includes('雇用契約書（DOC-1）'), select.innerHTML);

                    SES.lifecycle.renderEvidenceDocuments(select, []);
                    assert.strictEqual(select.disabled, true);
                    console.log('OK');
                })().catch((e) => { console.error(e); process.exit(1); });
                """;
        Path scriptFile = Files.createTempFile("lifecycle-562-", ".js");
        try {
            Files.writeString(scriptFile, script, StandardCharsets.UTF_8);
            Process process = new ProcessBuilder("node", scriptFile.toString(),
                    "src/main/resources/static/js/modules/lifecycle.js")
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
