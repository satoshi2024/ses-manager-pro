// #1508: 開けない画面へのリンクを出さない。判定は <body data-allowed-menus>（サーバーが左ナビと同じ判定で作る）で行う。
const fs = require('fs');
const vm = require('vm');
const assert = require('assert');

const read = name => fs.readFileSync('src/main/resources/static/js/' + name, 'utf8');
const escapeHtml = s => String(s == null ? '' : s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/"/g, '&quot;');

// ---- SES.menu.can ----
const menuSource = read('common.js').match(/SES\.menu = \{[\s\S]*?\n\};/)[0];
function menuFor(allowed) {
  const box = { SES: {}, document: { body: { dataset: allowed === undefined ? {} : { allowedMenus: allowed } } } };
  vm.runInNewContext(menuSource, box);
  return box.SES.menu;
}
assert.strictEqual(menuFor('contract,quotation').can('quotation'), true);
assert.strictEqual(menuFor('contract,quotation').can('quot'), false, '部分一致で許可しない');
assert.strictEqual(menuFor('contract').can('quotation'), false);
assert.strictEqual(menuFor('').can('quotation'), false);
assert.strictEqual(menuFor(undefined).can('quotation'), false, '属性が無ければ出さない');
assert.strictEqual(menuFor('contract').can(undefined), false);

// ---- 画面JSを、開けるメニューだけ渡して動かす ----
function load(module, allowed, extra = {}) {
  const nodes = {};
  const node = id => nodes[id] || (nodes[id] = { id, innerHTML: '', textContent: '', dataset: {}, style: {}, addEventListener() {}, querySelectorAll: () => [] });
  const chain = new Proxy(function () {}, { get: (_, k) => (k === 'length' ? 0 : k === Symbol.toPrimitive ? () => '' : () => chain), apply: () => chain });
  const SES = {
    escapeHtml, menu: menuFor(allowed),
    i18n: { t: k => k, e: (_, v) => v, statusLabel: v => v },
    date: { today: () => '2026-10-01' }
  };
  const $ = Object.assign(arg => (typeof arg === 'function' ? undefined : chain), { ajax() {}, get() {} });
  const box = Object.assign({
    console, SES, $, jQuery: $, URLSearchParams, setTimeout, encodeURIComponent, bootstrap: {},
    document: { body: { dataset: { allowedMenus: allowed } }, addEventListener() {}, getElementById: node, querySelectorAll: () => [], querySelector: () => null },
    location: { search: '', href: '' }
  }, extra);
  box.window = box;
  vm.createContext(box);
  vm.runInContext(read('modules/' + module), box);
  return { box, nodes, run: code => vm.runInContext(code, box) };
}

// 提案カードの見積作成
const card = { id: 1, engineerName: 'e', projectName: 'p', status: '結果待ち' };
assert(load('proposal-kanban.js', 'proposal,quotation').box.createKanbanCard(card).includes('bi-file-earmark-ruled'));
assert(!load('proposal-kanban.js', 'proposal').box.createKanbanCard(card).includes('bi-file-earmark-ruled'));

// 月次締めの明細ボタン
for (const menu of ['invoice', 'acceptance', 'compliance', 'work-record']) {
  assert(load('monthly-closing.js', menu).box.closingAction(menu, '/x', 'k').includes('href="/x"'), menu);
  assert.strictEqual(load('monthly-closing.js', 'monthly-closing').box.closingAction(menu, '/x', 'k'), '-', menu);
}
assert(!/<a href="\/(invoice|acceptance|compliance|work-record)/.test(read('modules/monthly-closing.js')),
  '月次締めのリンクはすべて closingAction を通す');

// 雇用契約の期限：開けない人には氏名だけ
const people = [{ candidateId: 3, candidateName: '候補<b>' }, { engineerId: 4, engineerName: '要員' }];
const deadlines = allowed => {
  let ready;
  const jq = Object.assign(a => { if (typeof a === 'function') ready = a; return { ready(f) { ready = f; }, on() {} }; },
    { ajax: o => o.success({ code: 200, data: people }) });
  const page = load('labor-contract-deadlines.js', allowed, {
    $: jq, jQuery: jq
  });
  page.box.document.getElementById('labor-deadline-can-record');
  if (ready) ready();
  if (!page.nodes['labor-deadline-body'] && page.box.LaborDeadlines) page.box.LaborDeadlines.load();
  return page.nodes['labor-deadline-body'].innerHTML;
};
const linked = deadlines('candidate,engineer');
assert(linked.includes('/candidate/detail?id=3') && linked.includes('/engineer/detail?id=4'), linked);
const plain = deadlines('labor-contract-deadlines');
assert(!plain.includes('href=') && plain.includes('候補&lt;b>') && plain.includes('要員'), plain);

// 契約の見積リンク・候補者の書類取込
assert(read('modules/contract.js').includes("c.quotationId && SES.menu.can('quotation')"));
assert(read('modules/candidate.js').includes("SES.menu.can('resume-ingestion')"));

console.log('issue1508 ok');
