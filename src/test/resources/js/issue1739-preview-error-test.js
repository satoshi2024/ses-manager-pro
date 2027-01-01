'use strict';
// #1739: 透かし付きプレビューの400の理由を出し、待遇情報は空のまま送らない。
const assert = require('assert');
const fs = require('fs');
const vm = require('vm');
const MODULES = 'src/main/resources/static/js/modules/';

function load(file, expose, values) {
    const sent = [], toasts = [];
    const $ = key => {
        const el = { length: 0, val: () => (values || {})[key] || '' };
        return new Proxy(el, { get: (t, k) => k in t ? t[k] : () => $(key) });
    };
    $.ajax = o => { sent.push(o); return $('x'); };
    $.ajaxSettings = { xhr: () => ({ response: { text: () => Promise.resolve('{"code":400,"message":"不足: 就業場所"}') } }) };
    $.get = () => $('x');
    const t = (key, a, b) => b || (typeof a === 'string' ? a : key);
    const sandbox = { console, $, jQuery: $, setTimeout, Promise, URL, FormData, Toast: { error: m => toasts.push(m), warning: m => toasts.push('W:' + m), success() {} },
        document: { getElementById: () => null, querySelectorAll: () => [], addEventListener() {} } };
    sandbox.window = sandbox;
    sandbox.SES = { i18n: { t, e: (g, v) => v }, escapeHtml: v => v };
    vm.createContext(sandbox);
    vm.runInContext(fs.readFileSync(MODULES + file, 'utf8') + '\nthis.__module = ' + expose + ';', sandbox);
    return { module: sandbox.__module, sent, toasts };
}
const tick = () => new Promise(r => setTimeout(r, 5));

(async function () {
    for (const [file, name, call] of [['contract-compliance.js', 'ContractCompliance', m => m.previewDocument()], ['dispatch-ledger.js', 'DispatchLedger', m => m.current(5)]]) {
        const page = load(file, name, { '#cd-doc-type': 'DISPATCH_NOTICE' });
        page.sent.length = 0;
        call(page.module);
        const request = page.sent.find(o => /\/preview$/.test(o.url));
        assert.ok(request, file + ': プレビューを送る');
        assert.strictEqual(request.sesErrorHandledByScreen, true, '共通の失敗表示を重ねない');
        request.xhr();
        request.error({ status: 400 });
        await tick();
        assert.deepStrictEqual(page.toasts, ['不足: 就業場所'], file);
    }
    const count = values => { const page = load('contract-compliance.js', 'ContractCompliance', values); page.sent.length = 0; page.module.addClientTreatmentInfo(); return [page.sent.length, page.toasts]; };
    assert.deepStrictEqual(count({}), [0, ['W:待遇方式を選択してください']]);
    assert.deepStrictEqual(count({ '#cd-cti-scheme': 'A' }), [0, ['W:受け取った日を入力してください']]);
    assert.strictEqual(count({ '#cd-cti-scheme': 'A', '#cd-cti-received-date': '2027-01-01' })[0], 1);
    console.log('issue1739 OK');
})().catch(e => { console.error(e); process.exit(1); });
