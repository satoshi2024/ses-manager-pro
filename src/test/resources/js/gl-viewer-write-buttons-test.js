// #1656 会計閲覧専用の利用者に登録・変更・確定のボタンが出ないことを確認する。
// body の data-gl-can-write=false で [data-gl-write] を隠す CSS と、
// 代表的な書き込みボタンへの data-gl-write の付け忘れを静的に確かめる。
const fs = require('fs');
const vm = require('vm');
const assert = require('assert');

const css = fs.readFileSync('src/main/resources/static/css/common.css', 'utf8');
assert.ok(/body\[data-gl-can-write="false"\]\s*\[data-gl-write\]\s*\{[^}]*display:\s*none/.test(css),
    '閲覧専用で data-gl-write を隠す CSS があること');

const base = fs.readFileSync('src/main/resources/templates/layout/base.html', 'utf8');
assert.ok(base.indexOf('data-gl-can-write') >= 0, 'body に data-gl-can-write が出ること');

// 画面ごとの代表的な書き込みボタン（issue の代表例を含む）
const templateIds = [
    'btnNewEntry', 'btnSaveBankSetting', 'btnAddBankRule', 'cmpAgree', 'btnNewFixedAsset',
    'btnOpenTaxSettleModal', 'btnOpenIncomeTaxModal', 'btnProvisionalCf', 'btnFinalizeYe',
    'btnReopenPeriod', 'btnRecordTaxFiled', 'btnSaveSetting', 'btnSwitchExecute', 'btnEtaxCopy'
];
const templates = fs.readdirSync('src/main/resources/templates/general-ledger')
    .filter(function (f) { return f.endsWith('.html'); })
    .map(function (f) { return fs.readFileSync('src/main/resources/templates/general-ledger/' + f, 'utf8'); })
    .join('\n');
templateIds.forEach(function (id) {
    const tag = new RegExp('<[^>]*id="' + id + '"[^>]*>').exec(templates);
    assert.ok(tag, id + ' がテンプレートにあること');
    assert.ok(tag[0].indexOf('data-gl-write') >= 0, id + ' に data-gl-write が付いていること: ' + tag[0]);
});

// 行の中で JS が作る書き込みボタン
const jsClasses = [
    'btn-edit-draft', 'btn-post-draft', 'btn-del-draft', 'btn-close-month', 'cmp-record-empty',
    'cmp-delete-mapping', 'btn-archive-period', 'btn-etax-edit', 'btn-edit-fa', 'btn-del-fa',
    'btn-edit-period', 'btn-del-acct', 'btn-edit-setting', 'btn-edit-acct', 'btn-save-rule', 'btn-switch-save', 'btn-delete-rule',
    'btn-eltax-csv'
];
const js = fs.readdirSync('src/main/resources/static/js/modules')
    .filter(function (f) { return f.startsWith('gl-') && f.endsWith('.js'); })
    .map(function (f) { return fs.readFileSync('src/main/resources/static/js/modules/' + f, 'utf8'); })
    .join('\n');
jsClasses.forEach(function (cls) {
    const idx = js.indexOf(cls);
    assert.ok(idx >= 0, cls + ' が JS にあること');
    const around = js.slice(Math.max(0, idx - 200), idx);
    assert.ok(around.indexOf('data-gl-write') >= 0, cls + ' のボタンに data-gl-write が付いていること');
});

// GL.canWrite() が body の属性に従うこと
function loadGl(glCanWrite) {
    const sandbox = {
        console: console,
        alert: function () {},
        document: {
            addEventListener: function () {},
            body: { dataset: glCanWrite === undefined ? {} : { glCanWrite: glCanWrite } }
        },
        $: function () { return { length: 0 }; },
        SES: { i18n: { t: function (key, fallback) { return fallback; } } }
    };
    sandbox.window = sandbox;
    sandbox.window.sessionStorage = { getItem: function () { return null; }, setItem: function () {} };
    vm.createContext(sandbox);
    vm.runInContext(fs.readFileSync('src/main/resources/static/js/modules/gl-common.js', 'utf8'), sandbox);
    return sandbox.window.GL;
}
assert.strictEqual(loadGl('false').canWrite(), false);
assert.strictEqual(loadGl('true').canWrite(), true);
assert.strictEqual(loadGl(undefined).canWrite(), true);

console.log('gl-viewer-write-buttons-test OK');
