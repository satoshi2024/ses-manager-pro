// SES.tableText: 行の間の改行（空白テキスト）で、全セルを何度も読み直さないこと（PR #962 レビュー）。
const fs = require('fs');
const assert = require('assert');

const source = fs.readFileSync('src/main/resources/static/js/common.js', 'utf8');
const start = source.indexOf('    tableText: {');
const end = source.indexOf('    /** 要員画面の未送信パネル', start);
assert(start >= 0 && end > start, 'tableText を common.js から切り出せること');
const { tableText } = new Function('return {' + source.slice(start, end) + '};')();

function td() {
    const cell = { nodeType: 1, querySelectorAll: () => [] };
    cell.closest = () => cell;
    return cell;
}
const ROWS = 200;
const COLUMNS = 8;
const rows = [];
for (let i = 0; i < ROWS; i++) {
    const cells = Array.from({ length: COLUMNS }, td);
    rows.push({ nodeType: 1, closest: () => null, querySelectorAll: () => cells });
}
const all = rows.flatMap(row => row.querySelectorAll());
const tbody = { nodeType: 1, closest: () => null, querySelectorAll: () => all };
const text = { nodeType: 3 };

let calls = 0;
tableText.wrapMessage = () => {};
tableText.keepTogether = () => { calls++; };

const addedNodes = rows.flatMap(row => [text, row]);
tableText.apply(tableText.cellsOf([{ target: tbody, addedNodes }]));
assert.strictEqual(calls, ROWS * COLUMNS, '各セルは1回だけ処理する');

// セルの中の文字だけが差し替わったときは、そのセルだけを処理する
calls = 0;
const cell = all[0];
tableText.apply(tableText.cellsOf([
    { target: cell, addedNodes: [text] }, { target: cell, addedNodes: [text] }]));
assert.strictEqual(calls, 1, '文字の差し替えは含むセルだけ・1回だけ');
