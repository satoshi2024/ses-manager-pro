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
 * #563: 既存データ由来の種別（ONBOARDING・PROJECT_ASSIGN）・証跡種別（ASSET・ACCOUNT・DOCUMENT）・
 * イベント種別（TASK_UPDATED）・詳細キー（taskCode）を内部コードのまま出さず、並び順を引けない既存案件の順序列を
 * 「-」にしないことを、実物の lifecycle.js と実際の messages.properties で確かめる。
 */
class LifecycleCodeLabelsIssue563JsTest {

    @Test
    void 既存データの種別と証跡とイベントを表示名で描画する() throws IOException, InterruptedException {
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
                const fs = require('fs');
                const MESSAGES = {};
                fs.readFileSync(process.argv[3], 'utf8').split(/\\r?\\n/).forEach(line => {
                    const i = line.indexOf('=');
                    if (i > 0 && !line.startsWith('#')) MESSAGES[line.substring(0, i).trim()] = line.substring(i + 1);
                });
                const elements = {};
                function el(id) {
                    if (!elements[id]) {
                        elements[id] = { id: id, value: '', textContent: '', innerHTML: '', style: {}, className: '' };
                    }
                    return elements[id];
                }
                global.document = { getElementById: el, querySelector: () => null, querySelectorAll: () => [],
                    addEventListener: () => {} };
                global.$ = () => ({ ready: () => {} });
                global.bootstrap = { Modal: function () { return { show: () => {}, hide: () => {} }; } };
                global.SES = {
                    i18n: { t: (key, arg) => {
                        let msg = MESSAGES[key];
                        if (msg === undefined) return typeof arg === 'string' ? arg : key;
                        if (Array.isArray(arg)) arg.forEach((v, i) => { msg = msg.replace('{' + i + '}', String(v)); });
                        return msg;
                    } },
                    escapeHtml: (value) => String(value),
                    toast: { success: () => {}, error: () => {}, warning: () => {} }
                };
                eval(fs.readFileSync(process.argv[2], 'utf8'));

                SES.lifecycle.renderCases([
                    { id: 1, caseNo: 'LC-202612-0007', lifecycleType: 'ONBOARDING', status: 'ACTIVE', totalTasks: 0, completedTasks: 0 },
                    { id: 2, caseNo: 'LC-202612-0009', lifecycleType: 'PROJECT_ASSIGN', status: 'ACTIVE', totalTasks: 0, completedTasks: 0 }]);
                const cases = el('casesTableBody').innerHTML;
                assert.ok(!cases.includes('>ONBOARDING<') && !cases.includes('>PROJECT_ASSIGN<'), cases);
                assert.ok(cases.includes('>' + MESSAGES['lifecycle.templateType.ONBOARDING'] + '<'), cases);

                SES.lifecycle.renderTemplates([{ id: 3, name: 't', templateType: 'PROJECT_ASSIGN', versionNo: 1, taskCount: 1, status: 'ACTIVE' }]);
                assert.ok(!el('templatesTableBody').innerHTML.includes('>PROJECT_ASSIGN<'), el('templatesTableBody').innerHTML);

                SES.lifecycle.renderTasks([
                    { id: 11, status: 'PENDING', evidenceType: 'ASSET', taskName: 'a', taskCode: 'STEP_1', stepOrder: null },
                    { id: 12, status: 'PENDING', evidenceType: 'ACCOUNT', taskName: 'b', taskCode: 'STEP_2', stepOrder: null },
                    { id: 13, status: 'PENDING', evidenceType: 'DOCUMENT', taskName: 'c', taskCode: 'STEP_3', stepOrder: null }], 'ACTIVE');
                const tasks = el('tasksTableBody').innerHTML;
                ['ASSET', 'ACCOUNT', 'DOCUMENT'].forEach(code =>
                    assert.ok(!tasks.includes('>' + code + '</span>'), code + ': ' + tasks));
                assert.ok(tasks.includes('<td class="ps-4 text-muted">1</td>') && tasks.includes('<td class="ps-4 text-muted">3</td>'),
                    'step order fallback: ' + tasks);

                SES.lifecycle.renderEvents([{ occurredAt: '2026-12-13T10:00:00', eventType: 'TASK_UPDATED',
                    actorType: 'HUMAN', confirmationSource: 'MANUAL_API', detailsJson: '{"taskCode":"STEP_1"}' }]);
                const events = el('eventsTableBody').innerHTML;
                assert.ok(!events.includes('TASK_UPDATED'), events);
                assert.ok(!events.includes('taskCode:'), events);
                assert.ok(events.includes(MESSAGES['lifecycle.event.detail.taskCode'] + ': STEP_1'), events);
                console.log('OK');
                """;
        Path scriptFile = Files.createTempFile("lifecycle-563-", ".js");
        try {
            Files.writeString(scriptFile, script, StandardCharsets.UTF_8);
            Process process = new ProcessBuilder("node", scriptFile.toString(),
                    "src/main/resources/static/js/modules/lifecycle.js", "src/main/resources/messages.properties")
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
