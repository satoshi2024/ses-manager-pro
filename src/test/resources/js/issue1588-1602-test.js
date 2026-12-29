/*
 * #1588〜#1602 の共通JSの動きを、実物のソースから部品を切り出して確かめる。
 * 実行: node src/test/resources/js/issue1588-1602-test.js
 */
const fs = require('fs');
const path = require('path');
const vm = require('vm');
const assert = require('assert');

const ROOT = path.resolve(__dirname, '../../../..');
const read = file => fs.readFileSync(path.join(ROOT, 'src/main/resources/static/js', file), 'utf8');
const common = read('common.js');

function slice(source, from, to) {
    const start = source.indexOf(from);
    assert.ok(start >= 0, from + ' がある');
    const end = source.indexOf(to, start);
    assert.ok(end > start, to + ' がある');
    return source.slice(start, end + to.length);
}

// ---- Enter の扱い（#1588 D-3）
{
    const handlers = {};
    const clicks = [];
    const buttons = { '#save': { disabled: false, click() { clicks.push('save'); } }, '#off': { disabled: true, click() { clicks.push('off'); } } };
    const context = vm.createContext({
        SES: {}, document: {
            addEventListener(name, fn) { handlers[name] = fn; },
            querySelector(selector) { return buttons[selector] || null; }
        }
    });
    vm.runInContext(slice(common, 'SES.enterAction = {', '\n};'), context);
    context.SES.enterAction.init();
    const submit = action => {
        let prevented = false;
        handlers.submit({ target: { getAttribute: () => action }, preventDefault() { prevented = true; } });
        return prevented;
    };
    assert.strictEqual(submit(null), false, '指定の無いフォームには触らない');
    assert.strictEqual(submit('none'), true);
    assert.deepStrictEqual(clicks, [], 'none は何も実行しない');
    assert.strictEqual(submit('#save'), true);
    assert.strictEqual(submit('#off'), true);
    assert.deepStrictEqual(clicks, ['save'], '押せないボタンは実行しない');
}

// ---- モーダルの上の確認の窓（#1588 C-1）
{
    const fired = [];
    const listeners = {};
    let modals = [];
    const document = {
        querySelectorAll: () => modals,
        querySelector: () => (modals.length ? { parentNode: modals[modals.length - 1] } : null),
        addEventListener(name, fn) { listeners['document:' + name] = fn; }
    };
    const window = {
        Swal: { fire(options) { fired.push(options); } },
        addEventListener(name, fn) { listeners['window:' + name] = fn; }
    };
    const timers = [];
    const context = vm.createContext({
        window, document, SES: { i18n: { t: key => key } }, Object, setTimeout: fn => timers.push(fn)
    });
    vm.runInContext(slice(common, "if (typeof window !== 'undefined' && window.Swal", '\n}\n'), context);
    window.Swal.fire({ title: 'a' });
    assert.strictEqual(fired[0].target, undefined, 'モーダルが無い時は既定のまま');
    modals = ['back', 'front'];
    window.Swal.fire({ title: 'a' });
    assert.strictEqual(fired[1].target, 'front', '一番手前のモーダルの中へ出す');
    window.Swal.fire({ title: 'a', toast: true });
    assert.strictEqual(fired[2].target, undefined, 'toast は対象外');
    window.Swal.fire({ title: 'a', target: 'mine' });
    assert.strictEqual(fired[3].target, 'mine', '画面側の指定を優先する');
    window.Swal.fire('題', '文', 'info');
    assert.strictEqual(fired[4].target, 'front');

    // 確認の窓を残したままモーダルが閉じる時は、窓を body へ移す（残骸で画面が動かなくなるのを防ぐ）
    const moved = [];
    document.body = { appendChild: el => moved.push(el) };
    listeners['document:hide.bs.modal']({ target: { querySelector: () => 'swal' }, preventDefault() { assert.fail(); } });
    assert.deepStrictEqual(moved, ['swal']);

    // Esc は手前の窓だけを閉じる
    const hide = target => {
        let prevented = false;
        listeners['document:hide.bs.modal']({ target, preventDefault() { prevented = true; } });
        return prevented;
    };
    assert.strictEqual(hide('front'), false);
    listeners['window:keydown']({ key: 'Escape' });
    assert.strictEqual(hide('front'), true);
    assert.strictEqual(hide('back'), false);
    timers.forEach(fn => fn());
    assert.strictEqual(hide('front'), false, 'その Esc の1回だけ止める');
}

// ---- 契約の状態変更の申請の状況（#1595）
{
    const context = vm.createContext({
        SES: { i18n: { t: (key, args) => key + (args ? '[' + args.join() + ']' : ''), e: (group, value) => value || '' } }
    });
    vm.runInContext(slice(common, 'SES.contractStatusRequest = {', '\n};'), context);
    const text = context.SES.contractStatusRequest.text;
    assert.strictEqual(text(null), null);
    assert.strictEqual(text({ approvalStatus: 'approved', requestedStatus: '稼動中' }), null);
    assert.strictEqual(text({ approvalStatus: 'in_review', requestedStatus: '稼動中' }), 'contract.statusRequest.pending[稼動中]');
    assert.strictEqual(text({ approvalStatus: 'rejected', requestedStatus: '稼動中', comment: '単価' }),
        'contract.statusRequest.rejected[稼動中] contract.statusRequest.reason[単価]');
    assert.strictEqual(text({ approvalStatus: 'returned', requestedStatus: null }),
        'contract.statusRequest.returned[contract.statusRequest.unknownStatus]');
}

// ---- 確認コードの欄（#1588 B）
{
    const window = {};
    const context = vm.createContext({ window, document: { cookie: '' }, String, Promise });
    vm.runInContext(read('modules/security-common.js'), context);
    const api = window.SesSecurity;
    assert.strictEqual(api.normalizeCode('１２３　４５６ '), '123456');
    assert.strictEqual(api.normalizeCode(null), '');
    const events = {};
    const input = { value: '', dataset: {}, addEventListener(name, fn) { events[name] = fn; } };
    api.prepareCodeInput(input);
    input.value = '１２３';
    events.input({ isComposing: true });
    assert.strictEqual(input.value, '１２３', '変換中は触らない');
    events.compositionend({});
    assert.strictEqual(input.value, '123');
    input.value = '４';
    events.input({ isComposing: false });
    assert.strictEqual(input.value, '4');
}

// ---- 商機の段階（#1594）: 編集の窓の選択肢がサーバーの遷移表と一致する
{
    const java = fs.readFileSync(path.join(ROOT, 'src/main/java/com/ses/service/impl/OpportunityServiceImpl.java'), 'utf8');
    const expected = {};
    const allowed = slice(java, 'ALLOWED_TRANSITIONS = Map.of(', ');\n');
    for (const m of allowed.matchAll(/"([^"]+)", Set\.of\(([^)]*)\)/g)) {
        expected[m[1]] = [...m[2].matchAll(/"([^"]+)"/g)].map(x => x[1]);
    }
    for (const m of slice(java, 'ROLLBACK_STAGES = Map.of(', ');').matchAll(/"([^"]+)", "([^"]+)"/g)) {
        expected[m[1]].push(m[2]);
    }
    const context = vm.createContext({});
    vm.runInContext(slice(read('modules/crm-opportunities.js'), 'const OPPORTUNITY_NEXT_STAGES = {', '\n};')
        .replace('const ', 'var '), context);
    const actual = JSON.parse(JSON.stringify(context.OPPORTUNITY_NEXT_STAGES));
    const sorted = map => Object.fromEntries(Object.keys(map).sort().map(key => [key, [...map[key]].sort()]));
    assert.deepStrictEqual(sorted(actual), sorted(expected));
}

console.log('ok - #1588〜#1602 の共通JS');
