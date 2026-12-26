// #1505: 編集できない案件に編集・削除・ポジション・配置のボタンを出さず、範囲外の要員は期間だけのカードにする。
const fs = require('fs');
const vm = require('vm');
const assert = require('assert');

const read = name => fs.readFileSync('src/main/resources/static/js/modules/' + name, 'utf8');
const SES = {
  escapeHtml: s => String(s == null ? '' : s).replace(/</g, '&lt;'),
  menu: { can: () => true },
  i18n: { t: k => k, e: (_, v) => v }
};

// ---- 案件一覧の行 ----
let rows = '';
const tbody = { ready() {}, on() {}, empty() { rows = ''; }, append(html) { rows += html; } };
const list = { console, window: {}, document: { addEventListener() {} }, SES, $: a => (typeof a === 'function' ? undefined : tbody) };
vm.createContext(list);
vm.runInContext(read('project.js'), list);
const render = "renderProjects";
list[render]([{ id: 1, projectName: 'a', skills: [], operable: false }]);
assert(rows.includes('findMatchingEngineers(1)') && rows.includes('/project/detail?id=1'), rows);
assert(!rows.includes('editProject(') && !rows.includes('deleteProject('), rows);
list[render]([{ id: 2, projectName: 'b', skills: [], operable: true }]);
assert(rows.includes('editProject(2)') && rows.includes('deleteProject(2)'), rows);

// ---- ポジションボード ----
function board(data) {
  const texts = [];
  const added = {};
  const make = selector => {
    const node = {
      attrs: {}, html: '',
      toggleClass(name, on) { if (selector === '#position-board-add') added.hidden = on; return node; },
      attr(k, v) { if (v === undefined) return node.attrs[k]; node.attrs[k] = v; texts.push(`${k}=${v}`); return node; },
      append(part) { if (typeof part === 'string') texts.push(part); return node; }
    };
    ['addClass', 'css', 'empty', 'on', 'off', 'html', 'text', 'removeClass', 'data', 'val'].forEach(m => { node[m] = () => node; });
    return node;
  };
  const box = { console, window: { SES }, SES, document: {}, $: make };
  box.$.ajax = options => options.success({ code: 200, data });
  vm.createContext(box);
  vm.runInContext(read('staffing.js'), box);
  box.window.SES_staffing.initProjectBoard(9);
  return { html: texts.join('\n'), addHidden: added.hidden };
}
const plan = { id: 5, engineerId: 6, engineerName: '範囲内', status: '下書き', startDate: '2026-09-01' };
const other = { outOfScope: true, startDate: '2026-10-01', endDate: '2026-10-31' };
const data = (operable, allocatable) => ({
  operable, allocatable, benchAllocations: [],
  columns: [{ position: { id: 3, positionNo: 'P1' }, filledCount: 1, allocations: [plan, other] }]
});
const buttons = /data-action=|staff-alloc-(edit|confirm|discard|request)/;

const readOnly = board(data(false, false));
assert.strictEqual(readOnly.addHidden, true);
assert(!buttons.test(readOnly.html), readOnly.html);
assert(!readOnly.html.includes('draggable=true'), readOnly.html);
assert(readOnly.html.includes('staffing.board.outOfScopeEngineer') && readOnly.html.includes('2026-10-01'), readOnly.html);
assert(!/undefined|null/.test(readOnly.html), readOnly.html);

const full = board(data(true, true));
assert.strictEqual(full.addHidden, false);
['add-allocation', 'edit-position', 'delete-position', 'staff-alloc-edit', 'draggable=true'].forEach(s =>
  assert(full.html.includes(s), s));

// 自分が登録しただけの案件は、ポジションは変えられるが配置はできない（配置のAPIは範囲で404になるため）
const creator = board(data(true, false));
assert(creator.html.includes('edit-position') && !creator.html.includes('add-allocation'), creator.html);
assert(!/staff-alloc-(edit|confirm|discard)/.test(creator.html), creator.html);

// ---- 案件詳細の顧客名 ----
function customerCell(project) {
  const cell = { children: [], textContent: '', appendChild(c) { this.children.push(c); } };
  const chain = new Proxy({}, { get: (_, k) => (k === 'then' ? undefined : () => chain) });
  const box = {
    console, SES, URLSearchParams, window: { location: { search: '?id=1' } },
    document: { getElementById: id => (id === 'pd-customerId' ? cell : { appendChild() {} }), createElement: () => ({}) },
    $: a => (typeof a === 'function' ? a() : chain)
  };
  box.$.ajax = options => options.success({ code: 200, data: project });
  vm.createContext(box);
  vm.runInContext(read('project-detail.js'), box);
  return cell;
}
const hidden = customerCell({ id: 1, customerId: 8, customerName: '顧客', customerViewable: false });
assert(hidden.children.length === 0 && hidden.textContent === '顧客');
const link = customerCell({ id: 1, customerId: 8, customerName: '顧客', customerViewable: true });
assert.strictEqual(link.children[0].href, '/customer/8');
console.log('ok');
