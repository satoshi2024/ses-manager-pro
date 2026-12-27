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

// ---- メニューを外したときに403になるリンク ----
// 描画関数を動かし、必要なメニューがあればリンク、無ければ文字だけになることを確かめる。
const jqueryStub = html => {
  const node = { length: 1, append(h) { html.push(h); return node; }, html(h) { html.push(h); return node; } };
  ['empty', 'val', 'on', 'text', 'attr', 'toggleClass', 'addClass', 'removeClass', 'data', 'find', 'each'].forEach(k => { node[k] = () => node; });
  node.val = () => '';
  return node;
};
function draw(module, allowed, action, response) {
  const html = [];
  const node = jqueryStub(html);
  const $ = a => { if (typeof a === 'function') { try { a(); } catch (e) { /* 描画後の配線は対象外 */ } } return node; };
  $.ajax = o => { if (response && o.success) o.success({ code: 200, data: response }); };
  $.get = () => ({ done() {} });
  node.ready = f => $(f);
  const page = load(module, allowed, { $, jQuery: $, bootstrap: { Tooltip: function () {} }, Toast: { success() {}, error() {} } });
  html.length = action ? 0 : html.length;
  if (action) action(page.box);
  return html.join('\n');
}
const cases = [
  ['dashboard.js', { engineer: '/engineer/detail?id=5', contract: '/contract/renewal-calendar' },
    b => b.renderRolloffList([{ engineerId: 5, engineerName: '残る名前' }]), null, '残る名前'],
  ['engineer-detail.js', { lifecycle: '/lifecycle/7' },
    b => b.loadEngineerLifecycleCases(5), [{ id: 7, caseNo: '残る番号', lifecycleType: 'JOIN' }], '残る番号'],
  ['analytics.js', { engineer: '/engineer/detail?id=5', ai: '/ai/matching?engineerId=5' },
    b => b.renderBenchTable([{ engineerId: 5, fullName: '残る名前', skills: [] }]), null, '残る名前'],
  ['compliance.js', { contract: '/contract/detail/9' },
    b => b.renderCompliance([{ contractId: 9, contractNo: '残る番号', findings: [] }]), null, '残る番号'],
  ['proposal-kanban.js', { interview: '/interview/list?subjectType=PROPOSAL&subjectId=1' },
    b => b.$('x').append(b.createKanbanCard(Object.assign({}, card, { engineerName: '残る名前' }))), null, '残る名前'],
  ['resume-ingestion.js', { engineer: '/engineer/detail?id=5' }, null,
    { records: [{ id: 1, originalFileName: '残る名前', status: '確定済', convertedEngineerId: 5 }] }, '残る名前'],
  ['project-ingestion.js', { project: '/project/detail?id=6' }, null,
    { records: [{ id: 1, subject: '残る名前', originalFileName: '残る名前', status: '確定済', convertedProjectId: 6 }] }, null],
  ['bp-availability.js', { engineer: '/engineer/detail?id=5' }, null,
    { records: [{ id: 1, initialName: '残る名前', status: '要員化済', promotedEngineerId: 5 }] }, '残る名前']
];
for (const [module, links, action, response, kept] of cases) {
  const all = draw(module, Object.keys(links).join(','), action, response);
  const none = draw(module, 'dashboard', action, response);
  for (const url of Object.values(links)) {
    assert(all.includes(`href="${url}`), `${module}: ${url} が出る\n${all}`);
    assert(!none.includes(`href="${url}`), `${module}: ${url} を出さない`);
  }
  if (kept) assert(none.includes(kept), `${module}: 名前・番号は残る\n${none}`);
}

// 成約後の案内：契約を開けない人には移動を勧めない
const won = allowed => {
  let options;
  load('proposal-kanban.js', allowed, { Swal: { fire(o) { options = o; return { then() {} }; } } }).box.showWonDialog();
  return options;
};
assert.strictEqual(won('contract').showCancelButton, true);
assert.strictEqual(won('proposal').showCancelButton, undefined);
assert.strictEqual(won('proposal').text, 'js.kanban.won.created');

// 画面JSにある行き先は、どれも同じメニューの判定と組になっている（操作しないと出ない移動も含む）
const guarded = [
  ['project-detail.js', "'/customer/'", 'customer'], ['project.js', '/engineer/detail?id=', 'engineer'],
  ['quotation.js', '/sales-order?quotationId=', 'sales-order'], ['sales-order.js', '/contract/list?openId=', 'contract'],
  ['candidate.js', '/engineer/detail?id=', 'engineer'], ['candidate.js', '/engineer/list?', 'engineer'],
  ['dashboard.js', '/engineer/detail?id=', 'engineer'], ['availability-calendar.js', '/engineer/detail?id=', 'engineer'],
  ['resume-ingestion.js', '/engineer/detail?id=', 'engineer'], ['project-ingestion.js', '/project/detail?id=', 'project'],
  ['project-ingestion.js', '/proposal/kanban', 'proposal'], ['bp-availability.js', '/engineer/detail?id=', 'engineer'],
  ['bp-availability-ingestion.js', '/bp-availability/list', 'bp-availability'], ['crm-opportunities.js', '/proposal/kanban', 'proposal'],
  ['proposal-kanban.js', '/contract/list', 'contract'], ['contract.js', '/quotation?openId=', 'quotation']
];
for (const [module, url, menu] of guarded) {
  const source = read('modules/' + module);
  assert(source.includes(url), `${module}: ${url}`);
  assert(source.includes(`SES.menu.can('${menu}')`), `${module}: ${url} の前に ${menu} を確かめる`);
}

// #1516: 営業成績の「未帰属」行にある契約一覧リンクは contract メニューを持つ時だけ出す。
const salesPerfSource = read('sales-performance.js');
assert(salesPerfSource.includes("SES.menu.can('contract')"),
  'sales-performance.js: 契約一覧リンクの前に contract を確かめる');
function renderSalesPerfUnattributed(allowed) {
  let ready;
  const body = { innerHTML: '', appendChild(el) { this.innerHTML += el.innerHTML; } };
  const month = { value: '2026-12', addEventListener() {} };
  const jq = { ajax: o => {
    if (o.url === '/api/sales-performance' && o.success) {
      o.success({ code: 200, data: [{ unattributed: true, activeContractCount: 2, totalSalesAmount: 1000, totalProfitAmount: 200, totalCommissionAmount: 0 }] });
    }
  } };
  const box = {
    console, $: jq, jQuery: jq, msgRuleNote: '', msgNoData: 'no', msgUnattributed: '未帰属', msgUnattributedLink: '契約一覧で設定',
    SES: { menu: menuFor(allowed), i18n: { t: k => k }, listState: { page: () => 1 }, pagination: { render() {} } },
    document: {
      addEventListener(ev, fn) { if (ev === 'DOMContentLoaded') ready = fn; },
      getElementById: id => id === 'monthFilter' ? month : id === 'performanceTableBody' ? body : { textContent: '', innerHTML: '' },
      createElement: () => ({ className: '', innerHTML: '' })
    }
  };
  vm.runInNewContext(salesPerfSource, box);
  ready();
  return body.innerHTML;
}
assert(renderSalesPerfUnattributed('sales-performance,contract').includes('href="/contract/list?salesUserId=none"'));
const salesPerfNoContract = renderSalesPerfUnattributed('sales-performance');
assert(!salesPerfNoContract.includes('href="/contract/list?salesUserId=none"'), salesPerfNoContract);
assert(salesPerfNoContract.includes('未帰属') && salesPerfNoContract.includes('¥1,000'), salesPerfNoContract);

console.log('issue1508 ok');
