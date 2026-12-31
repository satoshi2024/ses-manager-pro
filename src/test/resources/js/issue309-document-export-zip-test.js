/*
 * #309 法定文書台帳「税務用ZIP一括エクスポート」が現在の検索条件で
 * /api/documents/export/zip を呼び、失敗時に toast を出すことの実行級回帰テスト（Node）。
 * 実行: node src/test/resources/js/issue309-document-export-zip-test.js
 */
const fs = require('fs');
const path = require('path');
const vm = require('vm');
const assert = require('assert');

const ROOT = path.resolve(__dirname, '../../../..');
const source = fs.readFileSync(
    path.join(ROOT, 'src/main/resources/static/js/modules/document.js'), 'utf8');

let formItems = [];
const fetchCalls = [];
const toasts = [];
const downloads = [];
let fetchImpl = () => Promise.resolve({
    ok: true,
    blob: () => Promise.resolve({ size: 3 })
});

const anchorEl = {
    href: '', download: '',
    click() { downloads.push({ href: this.href, download: this.download }); },
    remove() {}
};
const sandbox = {
    console,
    URLSearchParams,
    URL: {
        createObjectURL: () => 'blob:stub',
        revokeObjectURL: () => {}
    },
    document: {
        createElement: () => anchorEl,
        body: { appendChild: () => {} }
    },
    SES: {
        i18n: { t: (key, fallback) => fallback || key },
        // #1673: common.js の SES.errorText と同じ作法（サーバーの理由はそのまま出す）。
        errorText: (e, fb, net) => typeof e === 'string' && e ? e : (e && (e.networkError || e.name === 'TypeError' || e.name === 'SyntaxError') ? (net || 'error.networkCheck') : ((e && e.message) || fb || 'error.processFailed')),
        toast: { error: (msg) => toasts.push(msg), success: () => {} }
    },
    fetch: (url, opts) => { fetchCalls.push(url); return fetchImpl(url, opts); },
    $: function (selector) {
        if (selector === sandbox.document) {
            return { ready: (fn) => fn() };
        }
        return {
            length: 0,
            val: () => '',
            serializeArray: () => formItems
        };
    }
};
sandbox.$.each = (arr, fn) => arr.forEach((item, i) => fn(i, item));
sandbox.$.ajax = () => {};
vm.createContext(sandbox);
vm.runInContext(source, sandbox);

async function main() {
    assert.strictEqual(typeof sandbox.exportZip, 'function', 'exportZip が定義されていること');

    // 検索条件（空値は除く）がクエリに反映される
    formItems = [
        { name: 'documentType', value: 'ORDER_ACKNOWLEDGEMENT' },
        { name: 'counterpartyName', value: '架空青葉' },
        { name: 'startDate', value: '' },
        { name: 'legalHoldFlag', value: '1' }
    ];
    sandbox.exportZip();
    await new Promise((r) => setImmediate(r));
    await new Promise((r) => setImmediate(r));
    assert.strictEqual(fetchCalls.length, 1);
    const url = new URL(fetchCalls[0], 'http://localhost');
    assert.strictEqual(url.pathname, '/api/documents/export/zip');
    assert.strictEqual(url.searchParams.get('documentType'), 'ORDER_ACKNOWLEDGEMENT');
    assert.strictEqual(url.searchParams.get('counterpartyName'), '架空青葉');
    assert.strictEqual(url.searchParams.get('legalHoldFlag'), '1');
    assert.strictEqual(url.searchParams.has('startDate'), false);
    assert.deepStrictEqual(downloads, [{ href: 'blob:stub', download: 'tax_documents_export.zip' }]);
    assert.deepStrictEqual(toasts, []);

    // 条件なしでは素のURL
    formItems = [];
    sandbox.exportZip();
    await new Promise((r) => setImmediate(r));
    assert.strictEqual(fetchCalls[1], '/api/documents/export/zip');

    // サーバエラー（件数上限等）はメッセージを toast 表示し、ダウンロードしない
    fetchImpl = () => Promise.resolve({
        ok: false,
        json: () => Promise.resolve({ message: '出力件数が上限を超えています' })
    });
    const before = downloads.length;
    sandbox.exportZip();
    await new Promise((r) => setImmediate(r));
    await new Promise((r) => setImmediate(r));
    assert.deepStrictEqual(toasts, ['出力件数が上限を超えています']);
    assert.strictEqual(downloads.length, before);

    console.log('issue309 document export zip: OK');
}

main().catch((e) => { console.error(e); process.exit(1); });
