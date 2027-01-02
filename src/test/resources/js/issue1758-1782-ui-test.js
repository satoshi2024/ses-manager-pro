/*
 * #1769・#1771・#1772・#1782: 画面の表示条件を、実物のJSから関数を取り出して確かめる。
 * 実行: node src/test/resources/js/issue1758-1782-ui-test.js
 */
'use strict';
const fs = require('fs');
const path = require('path');
const assert = require('assert');

const MODULES = path.resolve(__dirname, '../../../..', 'src/main/resources/static/js/modules');
const read = name => fs.readFileSync(path.join(MODULES, name), 'utf8');

function extractFunction(source, name) {
    const start = source.indexOf('function ' + name + '(');
    assert.ok(start >= 0, name + ' が存在する');
    let depth = 0;
    for (let i = source.indexOf('{', start); i < source.length; i++) {
        if (source[i] === '{') depth++;
        else if (source[i] === '}' && --depth === 0) return source.slice(start, i + 1);
    }
    assert.fail(name + ' の終端が見つからない');
}

// --- #1772: 面談の状態ごとに送れる案内メールだけを出す
{
    const js = read('interview.js');
    const nodes = {};
    const byId = id => nodes[id] || (nodes[id] = {
        value: '', innerHTML: '', textContent: '', hidden: new Set(),
        classList: { toggle(name, on) { nodes[id].off = on; }, add() { nodes[id].off = true; } }
    });
    const esc = value => String(value);
    const t = key => key;
    const kinds = js.match(/const MAIL_KINDS_BY_STATUS = [^;]+;/)[0];
    const keys = js.match(/const MAIL_KIND_KEYS = \{[^}]+\};/)[0];
    const show = new Function('byId', 'esc', 't',
        kinds + keys + extractFunction(js, 'showMailKinds') + 'return showMailKinds;')(byId, esc, t);

    show({ status: 'CONFIRMED' });
    assert.ok(/INVITE/.test(nodes['iv-mail-kind'].innerHTML) && !/CANCEL/.test(nodes['iv-mail-kind'].innerHTML));
    assert.strictEqual(nodes['btn-mail-send'].textContent, 'interview.mailSend');
    assert.strictEqual(nodes['iv-mail-compose'].off, false);

    show({ status: 'CANCELLED' });
    assert.ok(!/INVITE|CHANGE/.test(nodes['iv-mail-kind'].innerHTML), '取消後は通常の案内を選べない');
    assert.strictEqual(nodes['btn-mail-send'].textContent, 'interview.mailSendCancel');

    for (const status of ['DONE', 'NO_SHOW']) {
        show({ status });
        assert.strictEqual(nodes['iv-mail-compose'].off, true, status + ' では送信欄を出さない');
        assert.strictEqual(nodes['iv-mail-unavailable'].off, false);
    }
}

// --- #1782: 権限の無い操作のボタンを出さない
{
    let attribute;
    const $ = () => ({ length: 1, attr: () => attribute });
    const can = new Function('$', extractFunction(read('contract.js'), 'canWriteContract') + 'return canWriteContract;')($);
    attribute = '';
    assert.ok(!can('create') && !can('update') && !can('delete'));
    // 許可が無い時は属性ごと出ない（#1822）
    attribute = undefined;
    assert.ok(!can('create') && !can('update') && !can('delete'));
    attribute = 'create,update';
    assert.ok(can('create') && can('update') && !can('delete'));
    const js = read('contract.js');
    assert.ok(js.includes("canWriteContract('update') ? `<button") && js.includes("canWriteContract('delete') ? `<button"));
}

// --- #1771: 候補に無い担当者を「未割当」に見せない
{
    const options = [''];
    let value = '';
    const select = {
        find: () => ({ filter: fn => ({ length: options.filter(o => fn.call({ value: o })).length }) }),
        append: option => options.push(option.value),
        val: v => { value = v; }
    };
    const $ = arg => {
        if (arg === '#opportunity-owner') return select;
        const option = { value: '', val(v) { this.value = String(v); return this; }, text() { return this; } };
        return option;
    };
    const set = new Function('$', extractFunction(read('crm-opportunities.js'), 'setOpportunityOwner') + 'return setOpportunityOwner;')($);
    set(7);
    assert.strictEqual(value, '7');
    assert.deepStrictEqual(options, ['', '7']);
    set(7);
    assert.strictEqual(options.length, 2, '同じ担当者を二重に足さない');
    set(null);
    assert.strictEqual(value, '');
}

console.log('issue1758-1782-ui-test: OK');
