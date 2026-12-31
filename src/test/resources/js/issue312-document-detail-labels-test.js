/*
 * #312 文書詳細の業務リンク・取得経路が業務表示名で表示されることの実行級回帰テスト（Node）。
 * 実行: node src/test/resources/js/issue312-document-detail-labels-test.js
 */
const fs = require('fs');
const path = require('path');
const vm = require('vm');
const assert = require('assert');

const ROOT = path.resolve(__dirname, '../../../..');
const source = fs.readFileSync(
    path.join(ROOT, 'src/main/resources/static/js/modules/document.js'), 'utf8');

const appended = {};
const attributes = {};
function element(selector) {
    return {
        length: 0,
        text() { return this; },
        html() { return this; },
        val() { return ''; },
        empty() { return this; },
        append(html) { (appended[selector] = appended[selector] || []).push(html); return this; },
        removeClass() { return this; },
        addClass() { return this; },
        toggleClass() { return this; },
        prop() { return this; },
        find(child) { return element(selector + ' ' + child); },
        on() { return this; },
        // #678: 法的Holdの状態はボタン文言でなく data 属性で持つ。jQuery と同じく
        // 値があれば設定して連鎖し、無ければ保持した値を返す。
        attr(name, value) {
            const attrs = (attributes[selector] = attributes[selector] || {});
            if (value === undefined) return attrs[name];
            attrs[name] = value;
            return this;
        }
    };
}
const sandbox = {
    console,
    document: {},
    SES: {
        util: {
            // common.js の SES.util.getLocalDateString と同じ作法（#791 で document.js が使用）
            getLocalDateString: (d = new Date()) =>
                `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`
        },
        i18n: { t: (key, fallback) => fallback || key },
        toast: { error: () => {}, success: () => {} },
        // #1673: common.js の SES.errorText と同じ作法。
        errorText: (e, fb, net) => typeof e === 'string' && e ? e : (e && (e.networkError || e.name === 'TypeError' || e.name === 'SyntaxError') ? (net || 'error.networkCheck') : ((e && e.message) || fb || 'error.processFailed'))
    },
    $: function (selector) {
        if (selector === sandbox.document) {
            return { ready: (fn) => fn() };
        }
        return element(selector);
    }
};
sandbox.$.each = (arr, fn) => arr.forEach((item, i) => fn(i, item));
sandbox.$.ajax = () => {};
vm.createContext(sandbox);
vm.runInContext(source, sandbox);

sandbox.renderDetail({
    id: 1,
    title: '契約書 PDF: C-202701-0106',
    documentType: 'CONTRACT',
    documentTypeName: '契約書',
    status: 'CONFIRMED',
    legalHoldFlag: 0,
    versions: [{
        versionNo: 1, originalName: 'contract.pdf', sizeBytes: 100,
        sha256: 'abcdef0123456789', sourceType: 'GENERATED', scanStatus: 'CLEAN'
    }],
    links: [
        { targetType: 'CONTRACT', targetId: 302, targetName: 'C-202701-0106', targetUrl: '/contract/detail/302', createdAt: '2026-12-12' },
        { targetType: 'SALES_ORDER', targetId: 251, targetName: 'O-202612-0248', targetUrl: '/sales-order?openId=251', createdAt: '2026-12-12' },
        { targetType: 'WORK_RECORD', targetId: 7, targetName: null, targetUrl: null, createdAt: '2026-12-12' },
        { targetType: 'EXPENSE_REQUEST', targetId: 9, targetName: 'EXP-9', targetUrl: null, createdAt: '2026-12-12' }
    ]
});

const linkHtml = (appended['#linkList'] || []).join('\n');
assert.ok(linkHtml.includes('契約 C-202701-0106'), linkHtml);
assert.ok(linkHtml.includes('href="/contract/detail/302"'), linkHtml);
assert.ok(linkHtml.includes('注文 O-202612-0248'), linkHtml);
assert.ok(linkHtml.includes('稼働実績'), linkHtml);
assert.ok(!linkHtml.includes('(ID:'), '内部ID表示が残っていないこと: ' + linkHtml);
assert.ok(!linkHtml.includes('CONTRACT'), linkHtml);
assert.ok(!linkHtml.includes('SALES_ORDER'), linkHtml);
assert.ok(linkHtml.includes('経費申請 EXP-9'), linkHtml);
assert.ok(!linkHtml.includes('EXPENSE_REQUEST'), '経費申請の内部コードが残っていないこと: ' + linkHtml);

const versionHtml = (appended['#versionTableBody'] || []).join('\n');
assert.ok(versionHtml.includes('システム発行'), versionHtml);
assert.ok(!versionHtml.includes('GENERATED'), versionHtml);

assert.strictEqual((attributes['#toggleHoldBtn'] || {})['data-legal-hold'], '0',
    '法的Holdでない文書は data-legal-hold=0 で描画されること');

console.log('issue312 document detail labels: OK');
