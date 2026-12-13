/*
 * #263 要員削除が楽観ロックの version を送らず毎回400になる不具合の実行級回帰テスト（Node）。
 * 実 engineer.js を vm で読み込み、一覧行の削除ボタンと削除リクエストを確認する。
 */
const fs = require('fs');
const path = require('path');
const vm = require('vm');
const assert = require('assert');

const ROOT = path.resolve(__dirname, '../../../..');
const code = fs.readFileSync(
    path.join(ROOT, 'src/main/resources/static/js/modules/engineer.js'), 'utf8');

async function main() {
    const appended = [];
    const ajaxCalls = [];
    const toastCalls = [];
    let ajaxBehavior = 'success';

    const chain = () => ({
        ready() { return this; },
        on() { return this; },
        empty() { return this; },
        append(html) { appended.push(html); return this; },
        val() { return ''; },
        text() { return this; },
        html() { return this; }
    });
    const $ = () => chain();
    $.ajax = (opts) => {
        ajaxCalls.push(opts);
        if (opts.method === 'DELETE') {
            if (ajaxBehavior === 'success') opts.success({ code: 200 });
            else opts.error({ responseJSON: { message: '他の操作と競合しました' } });
        }
    };
    $.get = () => ({ done() { return this; } });
    $.param = (obj) => new URLSearchParams(obj).toString();

    const sandbox = {
        console, setTimeout, URLSearchParams,
        window: { location: { search: '' } },
        document: {},
        $,
        SES: {
            i18n: { t: (key) => key, e: (group, value) => value },
            escapeHtml: (s) => String(s == null ? '' : s),
            util: { consumeNewActionParam: () => false }
        },
        Toast: {
            success: (m) => toastCalls.push(['success', m]),
            error: (m) => toastCalls.push(['error', m])
        },
        Swal: { fire: () => Promise.resolve({ isConfirmed: true }) },
        bootstrap: { Modal: { getOrCreateInstance: () => ({ show() {}, hide() {} }) } }
    };
    sandbox.globalThis = sandbox;
    vm.createContext(sandbox);
    vm.runInContext(code + '\n;globalThis.__api = { renderEngineers, deleteEngineer };',
        sandbox, { filename: 'engineer.js' });

    // 一覧行の削除ボタンは、その行の version を引き継ぐ（#204 顧客削除と同じ形）
    sandbox.__api.renderEngineers([
        { id: 308, version: 3, fullName: '削除用 花子', status: 'Bench' }
    ]);
    const rowHtml = appended.join('');
    assert.ok(rowHtml.includes('deleteEngineer(308, 3)'),
        '削除ボタンが version を渡していない: ' + rowHtml);

    // 削除リクエストは version をパラメータで送る
    sandbox.__api.deleteEngineer(308, 3);
    await new Promise((resolve) => setImmediate(resolve));
    const del = ajaxCalls.find((c) => c.method === 'DELETE');
    assert.ok(del, 'DELETE が送られていない');
    assert.strictEqual(del.url, '/api/engineers/308');
    assert.strictEqual(del.data && del.data.version, 3);

    // 失敗時はサーバーの文言（競合など）を表示する
    ajaxBehavior = 'error';
    sandbox.__api.deleteEngineer(308, 3);
    await new Promise((resolve) => setImmediate(resolve));
    assert.ok(toastCalls.some(([kind, m]) => kind === 'error' && m === '他の操作と競合しました'),
        'サーバー文言が表示されていない: ' + JSON.stringify(toastCalls));

    console.log('issue263 engineer delete: ok');
}

main().catch((e) => { console.error(e); process.exit(1); });
