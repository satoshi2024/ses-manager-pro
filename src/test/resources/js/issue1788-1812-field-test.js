/* #1788〜#1812: 二重送信・文字数の上限・選択の共通部品。実行: node <this> */
const fs = require('fs');
const path = require('path');
const assert = require('assert');

const root = path.resolve(__dirname, '../../../..', 'src/main/resources/static/js');
const common = fs.readFileSync(path.join(root, 'common.js'), 'utf8');

function load(name, globals) {
    const start = common.indexOf('SES.' + name + ' = {');
    const end = common.indexOf('SES.' + name + '.init();', start);
    assert(start > 0 && end > start, name + ' を取り出せること');
    const SES = Object.assign({ i18n: { t: (key, args) => key + ':' + (args || []).join(',') } }, globals.SES);
    new Function('SES', 'window', 'document', common.slice(start, end))(SES, globals.window || {}, globals.document || {});
    return SES[name];
}

const tick = () => new Promise(resolve => setImmediate(resolve));

(async () => {
    // --- 二重送信（#1800） ---
    const guard = load('doubleSubmit', {});
    let stopped = 0;
    const button = { closest: () => button };
    const click = (target, detail) => guard.onClick({ target, detail,
        preventDefault: () => {}, stopImmediatePropagation: () => { stopped++; } });

    click(button, 1);
    guard.markWrite();
    click(button, 2);
    assert.strictEqual(stopped, 1, '更新の要求を出した後のダブルクリックの2回目は止める');
    click(button, 1);
    assert.strictEqual(stopped, 1, '改めて押した操作は止めない');
    click(button, 2);
    assert.strictEqual(stopped, 1, '更新を出していないボタンのダブルクリックは止めない');
    const other = { closest: () => other };
    click(button, 1); guard.markWrite(); click(other, 2);
    assert.strictEqual(stopped, 1, '別のボタンは止めない');

    let calls = 0;
    let finish;
    const run = () => { calls++; return new Promise(resolve => { finish = resolve; }); };
    const body = '{"name":"架空"}';
    const first = guard.shareFetch('POST', '/api/x', body, run);
    const second = guard.shareFetch('POST', '/api/x', body, run);
    assert.strictEqual(calls, 1, '通信中の同じ登録は1回だけ送る');
    guard.shareFetch('POST', '/api/x', '{"name":"別"}', () => { calls++; return Promise.resolve({}); });
    assert.strictEqual(calls, 2, '内容が違えば送る');
    let clones = 0;
    finish({ clone: () => ({ copy: ++clones }) });
    assert.deepStrictEqual([await first, await second], [{ copy: 1 }, { copy: 2 }], '両方へ同じ結果の写しを返す');
    await tick();
    const third = guard.shareFetch('POST', '/api/x', body, run);
    assert.strictEqual(calls, 3, '終わった後の同じ登録は送る');
    finish({}); await third;
    guard.shareFetch('GET', '/api/x', undefined, run); guard.shareFetch('GET', '/api/x', undefined, run);
    assert.strictEqual(calls, 5, '読み取りはまとめない');
    guard.shareFetch('POST', '/f', { file: 1 }, run); guard.shareFetch('POST', '/f', { file: 1 }, run);
    assert.strictEqual(calls, 7, '比べられない本文はまとめない');

    const always = [];
    const jqXHR = { status: 200, statusText: 'OK', responseText: '{"code":200}',
        getAllResponseHeaders: () => 'X: 1', always: fn => always.push(fn) };
    const options = { type: 'POST', url: '/api/y', data: body };
    assert.strictEqual(guard.ajaxTransport(options, {}, jqXHR), undefined, '1回目は通常の送信');
    const transport = guard.ajaxTransport(options, {}, {});
    const delivered = [];
    transport.send({}, (...args) => delivered.push(args));
    assert.strictEqual(delivered.length, 0, '1回目が終わるまで待つ');
    always.forEach(fn => fn());
    assert.deepStrictEqual(delivered, [[200, 'OK', { text: '{"code":200}' }, 'X: 1']]);
    assert.strictEqual(guard.ajaxTransport(options, {}, jqXHR), undefined, '終わった後は送る');

    // --- 文字数の上限（#1804） ---
    const notes = [];
    const note = load('maxLengthNote', { document: { createElement: () => ({
        setAttribute: () => {}, remove() { this.isConnected = false; } }) } });
    const field = (max, value) => ({ tagName: 'INPUT', type: 'text', maxLength: max, value, readOnly: false,
        selectionStart: value.length, selectionEnd: value.length, closest: () => null,
        insertAdjacentElement: (_, el) => { el.isConnected = true; notes.push(el.textContent); } });
    const name = field(100, 'あ'.repeat(99));
    note.beforeInput({ target: name, data: 'い' });
    name.value += 'い'; note.input({ target: name });
    assert.deepStrictEqual(notes, ['common.maxLength.reached:100'], '長い欄は上限で知らせる');
    name.value = 'あ'; note.input({ target: name });
    assert.strictEqual(name._sesMaxNote, null, '短くしたら消す');
    const code = field(6, '12345');
    note.beforeInput({ target: code, data: '6' });
    code.value += '6'; note.input({ target: code });
    assert.strictEqual(notes.length, 1, '短い欄はちょうど埋まっただけでは出さない');
    const phone = field(20, '');
    note.beforeInput({ target: phone, dataTransfer: { getData: () => '0'.repeat(40) } });
    assert.strictEqual(notes.length, 2, '貼り付けで切れる時は短い欄でも出す');

    // --- 画面側の約束 ---
    const module = file => fs.readFileSync(path.join(root, 'modules', file), 'utf8');
    const project = module('project.js');
    const opened = project.slice(project.indexOf('function findMatchingEngineers'), project.indexOf('function runProjectMatching'));
    assert(!opened.includes('$.ajax'), '候補の窓を開いただけでは実行しない（#1801）');
    assert(module('proposal-kanban.js').includes("p.proposedUnitPrice ?? ''"), '0を空欄にしない（#1809）');
    assert(module('candidate.js').includes("c.desiredRate ?? ''"));
    console.log('ok - 実機テストの不具合');
})().catch(error => { console.error(error); process.exit(1); });
