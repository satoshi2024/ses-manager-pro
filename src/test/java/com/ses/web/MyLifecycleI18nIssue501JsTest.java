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
 * #501: マイライフサイクルの種別・ステータス・空表示が i18n キー経由で描画され、
 * 英語ロケールでは日本語ハードコードが残らないことを実物の my-lifecycle.js で確かめる。
 */
class MyLifecycleI18nIssue501JsTest {

    @Test
    void 英語ロケールでは種別とステータスと空表示が英語になる() throws IOException, InterruptedException {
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
                        elements[id] = { id: id, value: '', textContent: '', innerHTML: '', style: {}, className: '' };
                    }
                    return elements[id];
                }
                const EN = {
                    'lifecycle.my.type.JOIN': 'Joining procedure',
                    'lifecycle.my.status.ACTIVE': 'In progress',
                    'lifecycle.my.detailSubmit': 'Details / submit',
                    'lifecycle.my.emptyCases': 'No procedure cases',
                    'lifecycle.my.emptyPending': 'No tasks currently require submission',
                    'lifecycle.my.taskStatus.IN_PROGRESS': 'Ready',
                    'lifecycle.my.completeSubmit': 'Complete / submit',
                    'lifecycle.my.completeTask': 'Complete task',
                    'common.label.other': 'Other'
                };
                global.document = {
                    getElementById: el,
                    querySelector: () => null,
                    querySelectorAll: () => [],
                    addEventListener: () => {}
                };
                global.$ = () => ({ ready: () => {} });
                global.bootstrap = { Modal: function () { return { show: () => {}, hide: () => {} }; } };
                global.SES = {
                    i18n: { t: (key, fallback) => EN[key] || (typeof fallback === 'string' ? fallback : key) },
                    escapeHtml: (value) => String(value),
                    toast: { success: () => {}, error: () => {}, warning: () => {} },
                    api: { get: async () => [] }
                };
                eval(require('fs').readFileSync(process.argv[2], 'utf8'));

                SES.myLifecycle.renderCases([{ id: 1, lifecycleType: 'JOIN', status: 'ACTIVE',
                    anchorDate: '2026-12-01', totalTasks: 2, completedTasks: 1 }]);
                const cases = el('myCasesTableBody').innerHTML;
                assert.ok(cases.includes('Joining procedure'), cases);
                assert.ok(cases.includes('In progress'), cases);
                assert.ok(cases.includes('Details / submit'), cases);
                assert.ok(!cases.includes('入社手続き'), cases);

                SES.myLifecycle.renderCases([]);
                assert.ok(el('myCasesTableBody').innerHTML.includes('No procedure cases'));
                SES.myLifecycle.renderPendingTasks([]);
                assert.ok(el('myPendingTasksList').innerHTML.includes('No tasks currently require submission'));

                SES.myLifecycle.renderDetailTasks(
                    [{ id: 2, status: 'IN_PROGRESS', evidenceType: 'NONE', taskName: 'task', stepOrder: 1 }], 'ACTIVE');
                const tasks = el('myTasksTableBody').innerHTML;
                assert.ok(tasks.includes('Ready'), tasks);
                assert.ok(tasks.includes('Complete / submit'), tasks);
                console.log('OK');
                """;
        Path scriptFile = Files.createTempFile("my-lifecycle-501-", ".js");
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
