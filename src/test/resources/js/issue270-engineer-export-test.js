/*
 * #270 Excel/CSV出力に「ログインアカウント」の絞り込みが反映されない不具合の
 * 実行級回帰テスト（Node）。実 engineer.js を vm で読み込む。
 */
const fs = require('fs');
const path = require('path');
const vm = require('vm');
const assert = require('assert');

const ROOT = path.resolve(__dirname, '../../../..');
const code = fs.readFileSync(
    path.join(ROOT, 'src/main/resources/static/js/modules/engineer.js'), 'utf8');

async function main() {
    const values = {
        '#searchName': '', '#searchStatus': '', '#searchEmpType': '',
        '#searchSalesUser': '', '#searchRiskLevel': '',
        '#searchIncludeResigned': 'true', '#searchAccountLink': 'true', '#searchSkill': ''
    };
    const downloads = [];
    const chain = (sel) => ({
        ready() { return this; },
        on() { return this; },
        val() { return values[sel] || ''; },
        html() { return this; },
        text() { return this; },
        empty() { return this; },
        append() { return this; }
    });
    const $ = (sel) => chain(sel);
    $.ajax = () => {};
    $.get = () => ({ done() { return this; } });
    // jQuery $.param(obj, true) 相当（空文字も key= で残る）
    $.param = (obj) => Object.entries(obj)
        .map(([k, v]) => encodeURIComponent(k) + '=' + encodeURIComponent(v == null ? '' : v))
        .join('&');

    const sandbox = {
        console, setTimeout, URLSearchParams,
        window: { location: { search: '' } },
        document: {},
        $,
        SES: {
            i18n: { t: (key) => key, e: (g, v) => v },
            escapeHtml: (s) => String(s),
            download: async (url, name) => { downloads.push([url, name]); },
            util: { consumeNewActionParam: () => false }
        },
        Toast: { success() {}, error() {} },
        Swal: { fire: () => Promise.resolve({ isConfirmed: false }) },
        bootstrap: { Modal: { getOrCreateInstance: () => ({ show() {}, hide() {} }) } }
    };
    sandbox.globalThis = sandbox;
    vm.createContext(sandbox);
    vm.runInContext(code + '\n;globalThis.__api = { exportEngineers, exportEngineersCsv };',
        sandbox, { filename: 'engineer.js' });

    await sandbox.__api.exportEngineers();
    await sandbox.__api.exportEngineersCsv();
    assert.strictEqual(downloads.length, 2);
    assert.ok(downloads[0][0].startsWith('/api/engineers/export?'), downloads[0][0]);
    assert.ok(downloads[0][0].includes('accountLinked=true'),
        'Excel出力に accountLinked が無い: ' + downloads[0][0]);
    assert.ok(downloads[1][0].startsWith('/api/engineers/export-csv?'), downloads[1][0]);
    assert.ok(downloads[1][0].includes('accountLinked=true'),
        'CSV出力に accountLinked が無い: ' + downloads[1][0]);

    // 「退社済み」の条件は送らない（含めるかはサーバーがロールで決める。#1018）
    assert.ok(downloads.every(([url]) => !url.includes('includeResigned')), JSON.stringify(downloads));

    // 未紐付け（false）もそのまま渡る
    values['#searchAccountLink'] = 'false';
    await sandbox.__api.exportEngineersCsv();
    assert.ok(downloads[2][0].includes('accountLinked=false'), downloads[2][0]);

    console.log('issue270 engineer export: ok');
}

main().catch((e) => { console.error(e); process.exit(1); });
