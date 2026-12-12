/*
 * #272 担当営業の「担当解除」成功トーストが「削除しました」と表示される不具合の
 * 実行級回帰テスト（Node）。実 engineer-detail.js を vm で読み込む。
 */
const fs = require('fs');
const path = require('path');
const vm = require('vm');
const assert = require('assert');

const ROOT = path.resolve(__dirname, '../../../..');
const code = fs.readFileSync(
    path.join(ROOT, 'src/main/resources/static/js/modules/engineer-detail.js'), 'utf8');

async function main() {
    const ajaxCalls = [];
    const toastCalls = [];
    const swalCalls = [];

    const chain = () => ({
        ready() { return this; },
        on() { return this; },
        empty() { return this; },
        append() { return this; },
        val() { return ''; },
        text() { return this; },
        html() { return this; },
        attr() { return this; },
        addClass() { return this; },
        removeClass() { return this; },
        prop() { return this; },
        is() { return false; },
        each() { return this; },
        find() { return { val: () => '' }; }
    });
    const $ = () => chain();
    $.ajax = (opts) => {
        ajaxCalls.push(opts);
        if (opts.method === 'DELETE') opts.success({ code: 200 });
    };
    $.get = () => ({ done() { return this; } });

    const sandbox = {
        console, setTimeout, URLSearchParams,
        window: { location: { search: '?id=307' } },
        document: { getElementById: () => ({}) },
        currentEngineerId: 307,
        currentEngineerName: 'テスト 太郎',
        currentEngineerExpectedPrice: null,
        currentEngineerSkills: [],
        $,
        SES: {
            i18n: { t: (key) => key, e: (g, v) => v },
            escapeHtml: (s) => String(s == null ? '' : s)
        },
        Toast: {
            success: (m) => toastCalls.push(['success', m]),
            error: (m) => toastCalls.push(['error', m])
        },
        Swal: {
            fire: (opts) => { swalCalls.push(opts); return Promise.resolve({ isConfirmed: true }); }
        },
        bootstrap: { Modal: { getOrCreateInstance: () => ({ show() {}, hide() {} }) } }
    };
    sandbox.globalThis = sandbox;
    vm.createContext(sandbox);
    vm.runInContext(code + '\n;globalThis.__api = { releaseSalesRep };',
        sandbox, { filename: 'engineer-detail.js' });

    sandbox.__api.releaseSalesRep(42);
    await new Promise((resolve) => setImmediate(resolve));

    // 確認ダイアログも解除の文言（i18nキー）であること
    assert.strictEqual(swalCalls.length, 1);
    assert.strictEqual(swalCalls[0].text, 'engineerSales.confirmRelease');
    assert.strictEqual(swalCalls[0].confirmButtonText, 'engineerSales.release');

    const del = ajaxCalls.find((c) => c.method === 'DELETE');
    assert.ok(del, 'DELETE が送られていない');
    assert.strictEqual(del.url, '/api/engineers/307/sales-reps/42');

    // 成功トーストは「削除しました」ではなく解除の文言
    assert.deepStrictEqual(toastCalls, [['success', 'success.releaseSalesRep']]);

    console.log('issue272 sales rep release toast: ok');
}

main().catch((e) => { console.error(e); process.exit(1); });
