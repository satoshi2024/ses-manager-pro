package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * #564: ライフサイクル管理・案件詳細・テンプレート画面の文言を、言語を切り替えても日本語のまま残さないことを確かめる。
 * テンプレートは日本語の文言を th:text 等（メッセージキー）経由でだけ出し、lifecycle.js は英語の辞書で描画すると
 * 日本語を含まない。
 */
class LifecycleI18nIssue564Test {

    private static final Pattern JAPANESE = Pattern.compile("[\\u3040-\\u30ff\\u4e00-\\u9fff]");

    @Test
    void 画面テンプレートの日本語はメッセージキー経由でだけ出す() throws IOException {
        List<String> violations = new ArrayList<>();
        for (String name : List.of("list.html", "detail.html", "templates.html")) {
            Path file = Path.of("src/main/resources/templates/lifecycle", name);
            List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
            for (int i = 0; i < lines.size(); i++) {
                String line = lines.get(i);
                // sec:authorize のロール名（管理者）は表示文言ではないため属性ごと除いて判定する
                String stripped = line.replaceAll("sec:authorize=\"[^\"]*\"", "");
                if (JAPANESE.matcher(stripped).find() && !line.contains("th:") && !line.contains("<!--")) {
                    violations.add(name + ":" + (i + 1) + " " + line.trim());
                }
            }
        }
        assertTrue(violations.isEmpty(), "メッセージキーを通さない日本語の文言: " + violations);
    }

    @Test
    void 英語の辞書で描画すると日本語の文言が残らない() throws IOException, InterruptedException {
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
        elements[id] = { id: id, value: '', textContent: '', innerHTML: '', style: {}, className: '',
            classList: { add: () => {}, remove: () => {}, toggle: () => {} },
            setAttribute: () => {}, removeAttribute: () => {}, appendChild: () => {}, querySelector: () => null,
            querySelectorAll: () => [] };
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
        if (Array.isArray(arg)) arg.forEach((v, i) => { msg = msg.split('{' + i + '}').join(String(v)); });
        return msg;
    } },
    escapeHtml: (value) => String(value),
    toast: { success: () => {}, error: () => {}, warning: () => {} }
};
eval(fs.readFileSync(process.argv[2], 'utf8'));
const CJK = /[぀-ヿ一-鿿]/;
function noJa(name, html) { assert.ok(!CJK.test(html), name + ': ' + html); }

SES.lifecycle.renderCases([]);
noJa('emptyCases', el('casesTableBody').innerHTML);
SES.lifecycle.renderCases([{ id: 1, caseNo: 'LC-1', engineerName: 'Taro', lifecycleType: 'ONBOARDING', status: 'ON_HOLD', totalTasks: 2, completedTasks: 1 }]);
noJa('cases', el('casesTableBody').innerHTML);
assert.ok(el('casesTableBody').innerHTML.includes(MESSAGES['lifecycle.caseStatus.ON_HOLD']));

SES.lifecycle.renderMyTasks([]);
noJa('emptyMyTasks', el('myTasksTableBody').innerHTML);
SES.lifecycle.renderMyTasks([{ id: 2, caseId: 1, caseNo: 'LC-1', taskName: 't', status: 'IN_PROGRESS', isBlocking: 1, evidenceType: 'NONE' },
    { id: 3, caseId: 1, caseNo: 'LC-1', taskName: 'u', status: 'PENDING', isBlocking: 0, evidenceType: 'COMMENT' }]);
noJa('myTasks', el('myTasksTableBody').innerHTML);

SES.lifecycle.renderTasks([], 'ACTIVE');
noJa('noTasks', el('tasksTableBody').innerHTML);
SES.lifecycle.renderTasks([
    { id: 11, status: 'IN_PROGRESS', evidenceType: 'COMMENT', taskName: 'a', taskCode: 'S1', stepOrder: 1, isBlocking: 1, assigneeRole: 'HR' },
    { id: 12, status: 'PENDING', evidenceType: 'NONE', taskName: 'b', taskCode: 'S2', stepOrder: 2, isBlocking: 0, assigneeName: 'Hanako' }], 'ACTIVE');
noJa('tasks', el('tasksTableBody').innerHTML);

SES.lifecycle.renderEvents([]);
noJa('noEvents', el('eventsTableBody').innerHTML);

SES.lifecycle.renderTemplates([]);
noJa('emptyTemplates', el('templatesTableBody').innerHTML);
SES.lifecycle.renderTemplates([{ id: 3, name: 'tpl', templateType: 'ONBOARDING', versionNo: 1, taskCount: 4, status: 'ACTIVE' },
    { id: 4, name: 'tpl2', templateType: 'OFFBOARDING', versionNo: 2, taskCount: 0, status: 'INACTIVE' }]);
noJa('templates', el('templatesTableBody').innerHTML);
console.log('OK');
                """;
        Path scriptFile = Files.createTempFile("lifecycle-564-", ".js");
        try {
            Files.writeString(scriptFile, script, StandardCharsets.UTF_8);
            Process process = new ProcessBuilder("node", scriptFile.toString(),
                    "src/main/resources/static/js/modules/lifecycle.js", "src/main/resources/messages_en.properties")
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
