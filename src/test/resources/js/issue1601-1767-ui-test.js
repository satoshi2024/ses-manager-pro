/*
 * #1601・#1602・#1767: 利用者一覧の所属、初期設定のチェックリスト、通知から画面を開く動きを、実物の JS で確かめる。
 * 実行: node src/test/resources/js/issue1601-1767-ui-test.js
 */
'use strict';
const fs = require('fs');
const path = require('path');
const assert = require('assert');

const MODULES = path.resolve(__dirname, '../../../..', 'src/main/resources/static/js/modules');
const read = name => fs.readFileSync(path.join(MODULES, name), 'utf8');
const esc = value => String(value).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/"/g, '&quot;');

function extractFunction(source, name) {
    const match = new RegExp('(async )?function ' + name + '\\(').exec(source);
    assert.ok(match, name + ' が存在する');
    let depth = 0;
    for (let i = source.indexOf('{', match.index); i < source.length; i++) {
        if (source[i] === '{') depth++;
        else if (source[i] === '}' && --depth === 0) return source.slice(match.index, i + 1);
    }
    return assert.fail(name + ' の終端が見つからない');
}

// --- #1601: 所属・紐付けの列
{
    const SES = { escapeHtml: esc, i18n: { t: key => key } };
    const text = new Function('SES', extractFunction(read('user.js'), 'affiliationText') + 'return affiliationText;')(SES);
    assert.ok(text({ engineerLinked: false }).includes('user.engineerLink.unlinked'));
    assert.ok(text({ organizationMissing: true, organizationNames: [] }).includes('user.organization.missing'));
    assert.strictEqual(text({ organizationNames: ['営業部', '<b>'] }), '営業部、&lt;b>');
    assert.strictEqual(text({ engineerLinked: true, engineerName: '試験 花子', organizationNames: ['営業部'] }), '試験 花子');
    assert.strictEqual(text({ organizationNames: [] }), '-');
}

// --- #1602: 設定の画面では、済んだ時も任意の残りも出す
async function checklist(always, items) {
    const nodes = {};
    const node = id => nodes[id] || (nodes[id] = { dataset: {}, hidden: false, classList: { toggle(name, on) { nodes[id].hidden = on; } } });
    node('setup-checklist').dataset.always = String(always);
    const SES = { escapeHtml: esc, i18n: { t: (key, args) => key + (args ? ':' + args[0] : '') },
        api: { get: () => Promise.resolve(items) } };
    let ready;
    const document = { getElementById: node, addEventListener: (name, fn) => { ready = fn; } };
    new Function('SES', 'document', 'console', read('setup-checklist.js'))(SES, document, { error(e) { throw e; } });
    ready();
    await new Promise(resolve => setImmediate(resolve));
    return nodes;
}

// --- #1767: 既読にしてから対象の画面を開く
async function notification(event, readFails) {
    const calls = [];
    const window = { location: { href: 'start' } };
    const SES = { api: { put: url => { calls.push(url); return readFails ? Promise.reject(new Error('x')) : Promise.resolve(); } },
        notification: { load() {} } };
    const js = read('todo.js');
    const run = new Function('SES', 'window', 'loadTodos', 'console',
        extractFunction(js, 'openNotification') + extractFunction(js, 'handleRowClick') + 'return { openNotification, handleRowClick };')(
        SES, window, () => calls.push('reload'), { error() {} });
    return { run, calls, window, event };
}

(async () => {
    const optional = { key: 'portalDomain', done: false, missingCount: 0, link: '/system-config', optional: true };
    const required = { key: 'issuerProfile', done: false, missingCount: 2, link: '/system-config/issuer-profile', optional: false };
    let nodes = await checklist(false, [optional]);
    assert.strictEqual(nodes['setup-checklist'].hidden, true, 'ダッシュボードは任意の残りだけなら出さない');
    nodes = await checklist(true, [optional]);
    assert.strictEqual(nodes['setup-checklist'].hidden, false);
    assert.strictEqual(nodes['setup-checklist-count'].textContent, 'dashboard.setup.allDone');
    assert.ok(nodes['setup-checklist-items'].innerHTML.includes('href="/system-config"'));
    nodes = await checklist(false, [optional, required]);
    assert.strictEqual(nodes['setup-checklist-count'].textContent, 'dashboard.setup.remaining:1');
    assert.ok(nodes['setup-checklist-items'].innerHTML.includes('/system-config/issuer-profile'));

    const click = () => ({ prevented: false, preventDefault() { this.prevented = true; }, target: { closest: () => null } });
    for (const fails of [false, true]) {
        const n = await notification(click(), fails);
        await n.run.openNotification(n.event, 7, '/quotation?openId=3');
        assert.deepStrictEqual(n.calls, ['/api/notifications/7/read']);
        assert.strictEqual(n.window.location.href, '/quotation?openId=3', '既読にできなくても開く');
    }
    let n = await notification(Object.assign(click(), { ctrlKey: true }), false);
    await n.run.openNotification(n.event, 7, '/x');
    assert.ok(!n.event.prevented && n.calls.length === 0 && n.window.location.href === 'start', '別のタブで開く操作は browser に任せる');
    n = await notification(click(), false);
    await n.run.handleRowClick(n.event, 8, '#');
    assert.deepStrictEqual(n.calls, ['/api/notifications/8/read', 'reload']);
    assert.ok(/item\.linkUrl \? `<a class="btn[^`]*href="\$\{safeUrl\}"/.test(read('todo.js')), '画面がある通知だけに「開く」を出す');
    console.log('OK');
})().catch(error => { console.error(error); process.exit(1); });
