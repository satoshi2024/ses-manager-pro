// #1655 法人未割当のとき、案内を出して legalEntityId=null の依頼を送らないことを確認する。
const fs = require('fs');
const vm = require('vm');
const assert = require('assert');

const NOTICE = '組織に法人が割り当てられていません。管理者は組織管理の「全ての組織に法人を割り当てる」を行ってから、もう一度操作してください';
const ajaxCalls = [];
let bannerHtml = '';
let optionHtml = '';

function deferred() {
    let resolve; let reject;
    const promise = new Promise(function (res, rej) { resolve = res; reject = rej; });
    promise.fail = function (fn) { return promise.catch(fn); };
    promise.always = function (fn) { return promise.then(fn, fn); };
    return {
        resolve: function (v) { resolve(v); return this; },
        reject: function (e) { reject(e); return this; },
        promise: function () { return promise; }
    };
}

function $(selector) {
    const el = {
        length: 1,
        empty: function () { return el; },
        append: function (html) { optionHtml += html; return el; },
        prop: function () { return el; },
        remove: function () { return el; },
        val: function () { return ''; },
        off: function () { return el; },
        on: function () { return el; },
        parent: function () {
            return { parent: function () { return { length: 1, after: function (html) { bannerHtml = html; } }; } };
        },
        after: function (html) { bannerHtml = html; return el; }
    };
    return el;
}
$.ajax = function (req) {
    ajaxCalls.push(req.url);
    const d = deferred();
    d.resolve(req.url.indexOf('/legal-entities') >= 0 ? { code: 200, data: [] } : { code: 200, data: 'ok' });
    return d.promise();
};
$.Deferred = deferred;

const sandbox = {
    console: console,
    alert: function () {},
    document: { addEventListener: function () {} },
    FormData: FormData,
    $: $,
    SES: { i18n: { t: function (key, fallback) {
        if (key === 'error.legalEntity.notAssigned') return NOTICE;
        return fallback;
    } } }
};
sandbox.window = sandbox;
sandbox.window.sessionStorage = { getItem: function () { return null; }, setItem: function () {} };
vm.createContext(sandbox);
vm.runInContext(fs.readFileSync('src/main/resources/static/js/modules/gl-common.js', 'utf8'), sandbox);
const GL = sandbox.window.GL;

(async function () {
    const id = await GL.loadLegalEntities('#glLegalEntitySelect', function () {});
    assert.strictEqual(id, null);
    assert.ok(bannerHtml.indexOf(NOTICE) >= 0, '案内の帯が出ること: ' + bannerHtml);
    assert.ok(optionHtml.indexOf('法人未割当') >= 0, '選択肢にも未割当と出ること');

    const before = ajaxCalls.length;
    await assert.rejects(GL.api('/api/general-ledger/accounts?legalEntityId=null&includeDisabled=true'),
        function (e) { return e.legalEntityNotAssigned && e.message === NOTICE; });
    await assert.rejects(GL.api('/api/general-ledger/settings', { method: 'POST', json: { legalEntityId: null } }),
        function (e) { return e.legalEntityNotAssigned; });
    const form = new FormData();
    form.append('legalEntityId', 'null');
    await assert.rejects(GL.api('/api/general-ledger/comparison/import', { method: 'POST', data: form }),
        function (e) { return e.legalEntityNotAssigned; });
    assert.strictEqual(ajaxCalls.length, before, '不正な依頼は送らないこと');

    assert.strictEqual(await GL.api('/api/general-ledger/accounts?legalEntityId=1'), 'ok');
    assert.strictEqual(GL.requireEntityId(null), false);
    assert.strictEqual(GL.requireEntityId(1), true);
    console.log('gl-legal-entity-unassigned-test OK');
})().catch(function (e) { console.error(e); process.exit(1); });
