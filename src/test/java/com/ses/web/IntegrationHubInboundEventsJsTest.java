package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 連携の受信イベント画面（/integration-hub/inbound-events）の回帰テスト。
 * #567: 連携元欄の pattern がブラウザの /v フラグでも有効な正規表現であること、処理結果に内部コードを出さないこと。
 * #568: 検索欄・表見出し・状態・再実行・ページネーションが言語切替に追従すること。
 */
class IntegrationHubInboundEventsJsTest {

    private static final Path TEMPLATE = Path.of("src/main/resources/templates/integration-hub/inbound-events.html");
    private static final Path SCRIPT = Path.of("src/main/resources/static/js/modules/integration-hub-inbound-events.js");

    private static final String HARNESS = """
            const assert = require('assert');
            const appended = [];
            const messages = JSON.parse(require('fs').readFileSync(process.argv[3], 'utf8'));
            function jq(selector) {
                const api = {
                    empty: () => api,
                    append: (html) => { appended.push(typeof html === 'string' ? html : ''); return api; },
                    find: () => ({ on: () => {} }),
                    on: () => api,
                    ready: () => {},
                    val: () => '',
                    html: () => api,
                    attr: () => api
                };
                return api;
            }
            global.$ = jq;
            global.document = {};
            global.Toast = { success: () => {}, error: () => {} };
            global.SES = {
                i18n: { t: (key, ...args) => {
                    let msg = messages[key];
                    if (!msg) {
                        const fallback = args.length && typeof args[args.length - 1] === 'string' ? args.pop() : null;
                        return fallback || key;
                    }
                    const values = Array.isArray(args[0]) ? args[0] : args;
                    values.forEach((v, i) => { msg = msg.replace('{' + i + '}', String(v)); });
                    return msg;
                } },
                escapeHtml: (value) => String(value).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/"/g, '&quot;')
            };
            eval(require('fs').readFileSync(process.argv[2], 'utf8'));
            """;

    @Test
    void 連携元欄のpatternはvフラグでも有効な正規表現である() throws Exception {
        String html = Files.readString(TEMPLATE, StandardCharsets.UTF_8);
        Matcher matcher = Pattern.compile("id=\"providerFilter\"[^>]*pattern=\"([^\"]+)\"").matcher(html);
        assertTrue(matcher.find(), "providerFilter の pattern が見つかりません");
        String pattern = matcher.group(1);
        runNode("""
                const p = require('fs').readFileSync(process.argv[3], 'utf8');
                const re = new RegExp('^(?:' + p + ')$', 'v');
                assert.ok(re.test('freee-api.v1_~'), 'valid provider');
                assert.ok(!re.test('a b'), 'space rejected');
                console.log('OK');
                """, pattern, false);
    }

    @Test
    void 処理結果は表示名だけを出し内部コードを本文に出さない() throws Exception {
        String messages = "{\"integrationHub.inbound.result.ERR_DUPLICATE\":\"重複受信\","
                + "\"integrationHub.inbound.result.ERR_DLQ\":\"処理失敗（要再実行）\","
                + "\"integrationHub.inbound.result.unknown\":\"その他の結果\"}";
        runNode(HARNESS + """
                renderInboundEvents([
                    { status: 'DUPLICATE', resultCode: 'ERR_DUPLICATE', reference: 'r1' },
                    { status: 'DLQ', resultCode: 'ERR_DLQ', reference: 'r2' },
                    { status: 'RECEIVED', resultCode: 'ERR_RECEIVED_UNKNOWN_X', reference: 'r3' }
                ]);
                const rows = appended.join('\\n');
                const text = rows.replace(/<[^>]*>/g, ' ');
                assert.ok(text.includes('重複受信'), rows);
                assert.ok(text.includes('処理失敗（要再実行）'), rows);
                assert.ok(text.includes('その他の結果'), rows);
                assert.ok(!text.includes('ERR_'), 'raw code leaked: ' + text);
                assert.ok(rows.includes('title="ERR_DUPLICATE"'), 'code kept as tooltip');
                console.log('OK');
                """, messages, true);
    }

    @Test
    void 画面の文言はメッセージキーから表示する() throws Exception {
        String html = Files.readString(TEMPLATE, StandardCharsets.UTF_8);
        for (String key : new String[]{"integrationHub.inbound.filter.status", "integrationHub.inbound.filter.provider",
                "integrationHub.inbound.filter.providerPlaceholder", "integrationHub.inbound.status.DLQ",
                "integrationHub.inbound.col.receivedAt", "integrationHub.inbound.col.result",
                "integrationHub.inbound.col.actions", "common.search", "common.label.all"}) {
            assertTrue(html.contains("#{" + key + "}"), key);
        }
        String js = Files.readString(SCRIPT, StandardCharsets.UTF_8);
        for (String literal : new String[]{"label: '受信済'", "confirmButtonText: '再実行'", "cancelButtonText: 'キャンセル'",
                "全 ${total} 件", "Toast.success('再実行を記録しました')", "title=\"Replay\">再実行<"}) {
            assertTrue(!js.contains(literal), "日本語の直書きが残っています: " + literal);
        }

        String messages = "{\"integrationHub.inbound.status.DLQ\":\"Failed (DLQ)\","
                + "\"integrationHub.inbound.replay\":\"Replay\","
                + "\"integrationHub.inbound.pageSummary\":\"{0} total / page {1}\"}";
        runNode(HARNESS + """
                renderInboundEvents([{ status: 'DLQ', resultCode: null, reference: 'r1' }]);
                renderInboundPagination({ total: 15, current: 1, size: 25 });
                const rows = appended.join('\\n');
                assert.ok(rows.includes('>Failed (DLQ)<'), rows);
                assert.ok(rows.includes('>Replay</button>'), rows);
                assert.ok(rows.includes('15 total / page 1'), rows);
                assert.ok(!/[\\u3040-\\u30ff]/.test(rows), 'Japanese left: ' + rows);
                console.log('OK');
                """, messages, true);
    }

    static void runNode(String script, String arg, boolean withModule) throws IOException, InterruptedException {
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
        String body = withModule ? script : "const assert = require('assert');\n" + script;
        Path scriptFile = Files.createTempFile("inbound-events-", ".js");
        // 非ASCIIの引数はOSの文字コードで化けるため、ファイルで渡す
        Path argFile = Files.createTempFile("inbound-events-arg-", ".txt");
        try {
            Files.writeString(scriptFile, body, StandardCharsets.UTF_8);
            Files.writeString(argFile, arg, StandardCharsets.UTF_8);
            Process process = new ProcessBuilder("node", scriptFile.toString(), SCRIPT.toString(), argFile.toString())
                    .redirectErrorStream(true).start();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(process.waitFor(30, TimeUnit.SECONDS), "node timeout: " + output);
            assertEquals(0, process.exitValue(), output);
            assertTrue(output.contains("OK"), output);
        } finally {
            Files.deleteIfExists(scriptFile);
            Files.deleteIfExists(argFile);
        }
    }
}
