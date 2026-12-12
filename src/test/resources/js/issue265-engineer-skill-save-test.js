/*
 * #265 要員詳細のスキル保存が SkillReplaceRequest の形と合わず毎回400になる
 * 不具合の実行級回帰テスト（Node）。実 engineer-detail.js を vm で読み込む。
 */
const fs = require('fs');
const path = require('path');
const vm = require('vm');
const assert = require('assert');

const ROOT = path.resolve(__dirname, '../../../..');
const code = fs.readFileSync(
    path.join(ROOT, 'src/main/resources/static/js/modules/engineer-detail.js'), 'utf8');

function main() {
    const ajaxCalls = [];
    const toastCalls = [];
    const rows = [
        { '.skill-id-select': '11', '.skill-prof-select': '上級', '.skill-exp-input': '6' },
        { '.skill-id-select': '', '.skill-prof-select': '初級', '.skill-exp-input': '' }
    ];

    const chain = (sel) => ({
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
        each(cb) {
            if (sel === '#skill-edit-tbody tr') rows.forEach((r) => cb.call(r));
            return this;
        },
        find(cls) {
            const row = sel && typeof sel === 'object' ? sel : {};
            return { val: () => row[cls] || '' };
        }
    });
    const $ = (sel) => chain(sel);
    $.ajax = (opts) => {
        ajaxCalls.push(opts);
        if (opts.method === 'PUT') opts.success({ code: 200 });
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
            i18n: { t: (key) => key, e: (group, value) => value },
            escapeHtml: (s) => String(s == null ? '' : s)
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
    vm.runInContext(code
        + '\n;globalThis.__api = { saveSkills,'
        + ' setDetail: (v) => { detailEngineer = v; },'
        + ' getDetail: () => detailEngineer };',
        sandbox, { filename: 'engineer-detail.js' });

    sandbox.__api.setDetail({ id: 307, version: 5 });
    sandbox.__api.saveSkills();

    const put = ajaxCalls.find((c) => c.method === 'PUT');
    assert.ok(put, 'PUT が送られていない');
    assert.strictEqual(put.url, '/api/engineers/307/skills');
    const body = JSON.parse(put.data);
    assert.strictEqual(body.expectedVersion, 5, 'expectedVersion が要員のversionでない: ' + put.data);
    assert.ok(typeof body.reason === 'string' && body.reason.length > 0,
        'reason が空: ' + put.data);
    assert.strictEqual(body.skills.length, 1, '空行を除いた1件のはず: ' + put.data);
    assert.strictEqual(body.skills[0].skillId, 11);
    assert.strictEqual(body.skills[0].proficiency, '上級');
    assert.strictEqual(body.skills[0].experienceYears, 6);

    // 保存でversionが進むため、続けて保存しても競合しないよう画面側も進める
    assert.strictEqual(sandbox.__api.getDetail().version, 6);
    sandbox.__api.saveSkills();
    const puts = ajaxCalls.filter((c) => c.method === 'PUT');
    assert.strictEqual(JSON.parse(puts[1].data).expectedVersion, 6);

    console.log('issue265 engineer skill save: ok');
}

main();
