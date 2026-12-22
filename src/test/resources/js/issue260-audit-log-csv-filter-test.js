/*
 * #260 監査ログCSV出力に絞り込み条件が反映されることの実行級回帰テスト（Node）。
 * 実行: node src/test/resources/js/issue260-audit-log-csv-filter-test.js
 */
const fs = require('fs');
const path = require('path');
const vm = require('vm');
const assert = require('assert');

const ROOT = path.resolve(__dirname, '../../../..');
const source = fs.readFileSync(
    path.join(ROOT, 'src/main/resources/static/js/modules/audit-log.js'), 'utf8');

const elements = {};
function element(selector) {
    if (!elements[selector]) {
        elements[selector] = {
            value: '',
            attrs: {},
            val() { return this.value; },
            attr(name, value) { this.attrs[name] = value; return this; },
            on() { return this; },
            empty() { return this; },
            append() { return this; },
            html() { return this; }
        };
    }
    return elements[selector];
}
const ajaxCalls = [];
const sandbox = {
    console,
    URLSearchParams,
    document: {},
    window: { location: { search: '' } },
    SES: { i18n: { t: (key) => key }, escapeHtml: (v) => String(v == null ? '' : v) },
    Toast: { error: () => {} },
    $: function (selector) {
        if (selector === sandbox.document) {
            return { ready: (fn) => fn() };
        }
        return element(selector);
    }
};
sandbox.$.ajax = (opts) => { ajaxCalls.push(opts); };
vm.createContext(sandbox);
vm.runInContext(source, sandbox);

// 初期表示（条件なし）では素のURL
assert.strictEqual(element('#auditLogExportLink').attrs.href, '/api/audit-logs/export.csv');

// 実行者・メソッドで絞り込むとCSVリンクにも条件が付く
element('#searchUsername').value = 'daily-admin1';
element('#searchMethod').value = 'DELETE';
sandbox.updateAuditLogExportLink();
assert.strictEqual(element('#auditLogExportLink').attrs.href,
    '/api/audit-logs/export.csv?username=daily-admin1&method=DELETE');

// 検索（loadAuditLogs）でも条件が反映され、一覧取得と同じ条件になる
element('#searchUsername').value = 'a b';
element('#searchMethod').value = 'AUTH';
sandbox.loadAuditLogs(1);
assert.strictEqual(element('#auditLogExportLink').attrs.href,
    '/api/audit-logs/export.csv?username=a+b&method=AUTH');
assert.strictEqual(ajaxCalls[ajaxCalls.length - 1].data.method, 'AUTH');

// 条件を消すと素のURLへ戻る
element('#searchUsername').value = '  ';
element('#searchMethod').value = '';
sandbox.updateAuditLogExportLink();
assert.strictEqual(element('#auditLogExportLink').attrs.href, '/api/audit-logs/export.csv');

console.log('issue260 audit-log csv filter: ok');
