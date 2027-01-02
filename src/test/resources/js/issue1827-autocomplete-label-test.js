/* #1827: 番号・コードの欄を名称でも探せること、複数入力の欄は末尾だけを置き換えること。実行: node <this> */
'use strict';
const fs = require('fs');
const path = require('path');
const assert = require('assert');

const common = fs.readFileSync(path.resolve(__dirname, '../../../..', 'src/main/resources/static/js/common.js'), 'utf8');

/** 画面の要素の代用品。 */
function element(value) {
    const handlers = {};
    const classes = new Set(['d-none']);
    return {
        value: value || '', disabled: false, textContent: '', innerHTML: '', max: '', dataset: {}, revealed: 0,
        classList: { add: c => classes.add(c), remove: c => classes.delete(c), contains: c => classes.has(c),
            toggle: (c, on) => on ? classes.add(c) : classes.delete(c) },
        addEventListener: (type, fn) => { handlers[type] = fn; },
        setAttribute() {}, removeAttribute() {}, appendChild() {}, querySelectorAll: () => [], reset() {},
        querySelector: () => element(), fire: (type, event) => handlers[type](event || { preventDefault() {} })
    };
}

/** SES.autocomplete.attach を、入力欄と候補の枠の代用品で動かす。 */
function autocomplete() {
    const start = common.indexOf('    autocomplete: {');
    const end = common.indexOf('\n    },\n', common.indexOf('input._sesSuggest = {', start));
    const SES = { escapeHtml: v => String(v), i18n: { t: k => k } };
    const events = [];
    const make = () => {
        const node = element();
        const on = {};
        node.addEventListener = (type, fn) => { on[type] = fn; };
        node.emit = (type, event) => on[type] && on[type](event || {});
        node.getBoundingClientRect = () => ({ top: 0, bottom: 10, left: 0, width: 100 });
        node.style = {};
        node.dispatchEvent = e => { events.push(e.type); node.emit(e.type, e); };
        return node;
    };
    const menus = [];
    const document = { createElement: () => { const m = make(); menus.push(m); return m; }, body: { appendChild() {} } };
    const window = { innerWidth: 800, innerHeight: 600, addEventListener() {} };
    class Event { constructor(type) { this.type = type; } }
    const api = new Function('SES', 'document', 'window', 'Event',
        'return {' + common.slice(start, end) + '}}.autocomplete;')(SES, document, window, Event);
    SES.autocomplete = api;
    const pick = index => menus[menus.length - 1].emit('click',
        { target: { closest: () => ({ getAttribute: () => String(index) }) } });

    // 番号の欄を名称で探し、選ぶと番号が入る（#1827）
    const account = make();
    api.attach(account, { matchLabel: true, items: [{ value: '1120', label: '普通預金' }, { value: '6200', label: '地代家賃' }] });
    account.value = '家賃';
    account.emit('input');
    pick(0);
    assert.strictEqual(account.value, '6200');
    assert.deepStrictEqual(api.match(api.prepare([{ value: '東京', label: '東京都' }, { value: '新宿', label: '東京都' }]), '東').map(i => i.value),
        ['東京'], 'matchLabel を渡さない欄は名称で当てない');

    // 複数入力の欄は最後の1件だけを置き換える
    const types = make();
    api.attach(types, { separator: ',', items: ['invoice.send', 'closing.confirm'] });
    types.value = 'invoice.send, clos';
    types.emit('input');
    pick(0);
    assert.strictEqual(types.value, 'invoice.send,closing.confirm');

    // 空欄でも候補を出す
    const flow = make();
    api.attach(flow, { minChars: 0, items: ['エンド直', '元請け'] });
    flow.emit('focus');
    assert.strictEqual(menus[menus.length - 1].hidden, false);
}

autocomplete();
console.log('issue1827-autocomplete-label: OK');
