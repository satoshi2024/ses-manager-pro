// #1232 一覧の読み込み失敗表示 / #1238 絞り込み条件とページのURL保持
const fs = require('fs');
const vm = require('vm');
const assert = require('assert');

let fetchResponse = null;
const sandbox = {
  console,
  URL,
  URLSearchParams,
  setTimeout,
  clearTimeout,
  fetch: async () => fetchResponse,
  document: {
    addEventListener() {},
    getElementById: () => null,
    querySelector: () => null,
    createElement: () => ({ style: {}, classList: { add() {} }, setAttribute() {} }),
    body: { appendChild() {} }
  },
  $: () => {},
  location: { search: '', pathname: '/engineer/list', hash: '' },
  history: { replaceState() {} },
  SES_MESSAGES: {
    'common.listLoadFailed': '読み込めませんでした',
    'common.listRetry': 'もう一度',
    'common.loading': '読み込み中...',
    'common.noData': 'データがありません',
    'invoice.empty': '対象の請求書がありません',
    'error.legalEntity.notAssigned': '法人が割り当てられていません'
  }
};
sandbox.window = sandbox;
vm.createContext(sandbox);
vm.runInContext(fs.readFileSync('src/main/resources/static/js/common.js', 'utf8'), sandbox);
const SES = sandbox.SES;
assert(SES.listState, 'SES.listState missing');
assert(SES.listLoadError, 'SES.listLoadError missing');

function input(name, value, extra) {
  return Object.assign({
    tagName: 'INPUT', type: 'text', name, id: '', value,
    defaultValue: '', disabled: false, checked: false, defaultChecked: false
  }, extra || {});
}
function formOf(controls) {
  return { querySelectorAll: () => controls };
}

// --- #1238: collect は条件だけを集め、password/hidden/無効項目を除く
const nameEl = input('name', '青木');
const statusEl = {
  tagName: 'SELECT', type: 'select-one', name: 'status', id: 'searchStatus',
  value: '稼動中', disabled: false,
  options: [{ value: '', defaultSelected: true }, { value: '稼動中' }]
};
const overdueEl = input('overdue', 'on', { type: 'checkbox', checked: true });
const monthEl = input('month', '', { type: 'month', defaultValue: '2026-12' });
const form = formOf([
  nameEl, statusEl, overdueEl, monthEl,
  input('secret', 'x', { type: 'password' }),
  input('token', 'x', { type: 'hidden' }),
  input('resigned', 'true', { disabled: true }),
  input('empty', '')
]);
assert.strictEqual(JSON.stringify(SES.listState.collect(form)), JSON.stringify([
  ['name', '青木'], ['status', '稼動中'], ['overdue', 'true'], ['month', '']
]), 'collect keeps filters, explicit empty for cleared default, drops secret/hidden/disabled');

// --- #1238: URL組み立ては既存パラメータを保持し、旧 f.* と page を差し替える
assert.strictEqual(
  SES.listState.buildUrl('/engineer/list', '?openId=9&f.name=old&page=5', '',
    [['name', '青木']], 3),
  '/engineer/list?openId=9&f.name=%E9%9D%92%E6%9C%A8&page=3');
assert.strictEqual(
  SES.listState.buildUrl('/engineer/list', '?openId=9&page=5', '', [], 1),
  '/engineer/list?openId=9', 'page 1 is omitted');
assert.strictEqual(SES.listState.page('?page=3'), 3);
assert.strictEqual(SES.listState.page('?page=0'), 1);
assert.strictEqual(SES.listState.page('?page=abc'), 1);
assert.strictEqual(SES.listState.page(''), 1);

// --- #1238: 復元（戻るで戻ったURLから条件を戻す）
const restoredName = input('name', '');
const restoredStatus = {
  tagName: 'SELECT', type: 'select-one', name: 'status', id: '',
  value: '', disabled: false,
  options: [{ value: '', defaultSelected: true }, { value: '稼動中' }]
};
const restoredOverdue = input('overdue', 'on', { type: 'checkbox', checked: false });
SES.listState.apply(formOf([restoredName, restoredStatus, restoredOverdue]),
  '?f.name=%E9%9D%92%E6%9C%A8&f.status=%E7%A8%BC%E5%8B%95%E4%B8%AD&f.overdue=true&page=2');
assert.strictEqual(restoredName.value, '青木');
assert.strictEqual(restoredStatus.value, '稼動中');
assert.strictEqual(restoredOverdue.checked, true);

// 選択肢が未読込の select は保留され、後で再適用できる形になる
const pendingSelect = {
  tagName: 'SELECT', type: 'select-one', name: 'skillId', id: '', disabled: false,
  options: [{ value: '', defaultSelected: true }],
  _value: '',
  get value() { return this._value; },
  set value(v) { this._value = this.options.some(o => o.value === v) ? v : ''; }
};
const pendingCount = SES.listState.apply(formOf([pendingSelect]), '?f.skillId=42');
assert.strictEqual(pendingCount, 1, 'unloaded select option is pending restore');
assert.strictEqual(SES.listState._pendingSelects[0].value, '42');

// ページネーションリンクからページ番号を読む（仮リンクは読まない）
assert.strictEqual(SES.listState.pageOfLink({
  getAttribute: n => (n === 'data-page' ? '4' : null)
}), 4);
assert.strictEqual(SES.listState.pageOfLink({
  getAttribute: n => (n === 'onclick' ? 'loadEngineers(2)' : null)
}), 2);
assert.strictEqual(SES.listState.pageOfLink({ getAttribute: () => null }), null);

// --- #1232: 失敗表示は0件表示と区別でき、再試行を持つ
const row = SES.listLoadError.rowHtml(6);
assert(row.includes('読み込めませんでした'), 'failure message');
assert(row.includes('もう一度'), 'retry label');
assert(row.includes('data-ses-list-retry'), 'retry button');
assert(row.includes('colspan="6"'), 'colspan');
assert(!row.includes('データがありません'), 'distinct from empty result');
// td に role="alert" は付けられない。メッセージを包む span に付く
assert(!/<td[^>]*role=/.test(row), 'td must not carry role');
assert(row.includes('<span role="alert">読み込めませんでした</span>'),
  'alert role wraps the message in a span');

let retried = false;
const button = {};
const tbody = {
  tagName: 'TBODY', innerHTML: '',
  querySelector: () => button, setAttribute() {}
};
assert.strictEqual(SES.listLoadError.show(tbody, 4, () => { retried = true; }), true);
assert(tbody.innerHTML.includes('data-ses-list-error'));
button._sesRetry();
assert.strictEqual(retried, true, 'retry callback bound');

// --- #1232: 画面側の静かな失敗・初期ページ復元が共通部品を使っている
function read(p) { return fs.readFileSync(p, 'utf8'); }
assert(read('src/main/resources/static/js/modules/todo.js')
  .includes("SES.listLoadError.show('#task-table-body'"), 'todo tasks');
assert(read('src/main/resources/static/js/modules/todo.js')
  .includes("SES.listLoadError.show('#todo-table-body'"), 'todo notifications');
assert(read('src/main/resources/static/js/modules/quotation.js')
  .includes("SES.listLoadError.show('#quotationTable tbody'"), 'quotation');
assert(read('src/main/resources/static/js/sales-performance.js')
  .includes('SES.listLoadError.show(tableBody, 8, loadPerformance)'), 'sales performance');
assert(read('src/main/resources/static/js/modules/invoice.js')
  .includes("SES.listLoadError.show('#invoiceTable tbody'"), 'invoice');
['engineer', 'project', 'customer', 'contract', 'quotation'].forEach(name => {
  assert(read('src/main/resources/static/js/modules/' + name + '.js')
    .includes('SES.listState.page()'), name + ' initial page restore');
});
// --- #1238: 素パラメータ/画面デフォルトが f.* 復元を上書きしない
assert(read('src/main/resources/static/js/modules/engineer.js')
  .includes("!params.has('f.status')"), 'engineer bare status yields to f.status');
const contractJs = read('src/main/resources/static/js/modules/contract.js');
['customerId', 'salesUserId', 'status', 'endDateFrom', 'endDateTo'].forEach(key => {
  assert(contractJs.includes("!urlParams.has('f." + key + "')"),
    'contract bare ' + key + ' yields to f.' + key);
});
const acceptanceJs = read('src/main/resources/static/js/modules/acceptance.js');
assert(acceptanceJs.includes("!urlParams.has('f.workMonth')"),
  'acceptance bare workMonth yields to f.workMonth');
assert(acceptanceJs.includes('else if (!workMonthEl.value)'),
  'acceptance current-month default only when empty');
const workRecordJs = read('src/main/resources/static/js/modules/work-record.js');
assert(workRecordJs.includes("!query.has('f.workMonth')"),
  'work-record bare month yields to f.workMonth');
assert(workRecordJs.includes("if (!$('#workMonth').val())"),
  'work-record current-month default only when empty');
assert(read('src/main/resources/static/js/modules/management-accounting.js')
  .includes("if (!$('#accountingMonth').val())"),
  'management-accounting previous-month default only when empty');

const common = read('src/main/resources/static/js/common.js');
assert(common.includes('installFetchWatcher'), 'fetch watcher');
// 401はfetch/jQueryとも失敗扱いにせず、code判定はHTTP 200の場合に限る
assert(common.includes('response.status === 401'), 'fetch 401 early exit');
assert(common.includes('response.status === 200 && response.clone'),
  'fetch code check limited to HTTP 200');
assert(common.includes('xhr.status === 401'), 'jquery 401 early exit');
assert(common.includes('xhr.status === 200 && code !== undefined && code !== 200'),
  'jquery code check limited to HTTP 200');
assert(common.includes('ajaxSend'), 'jquery watcher');
assert(common.includes('replaceLoadingPlaceholders'), 'placeholder replacement');

(async () => {
  // GET /api/** の500で失敗表示の差し替えが予約される
  let replaced = 0;
  SES.listLoadError.replaceLoadingPlaceholders = () => { replaced++; return 1; };
  SES.listLoadError.installFetchWatcher();
  fetchResponse = {
    status: 500, headers: { get: () => 'application/json' },
    clone() { return { json: async () => ({ code: 500 }) }; }
  };
  await sandbox.fetch('/api/engineers');
  await new Promise(r => setTimeout(r, 120));
  assert.strictEqual(replaced, 1, '500 schedules placeholder replacement');

  // 成功（code 200）では差し替えない
  fetchResponse = {
    status: 200, headers: { get: () => 'application/json' },
    clone() { return { json: async () => ({ code: 200, data: [] }) }; }
  };
  await sandbox.fetch('/api/engineers');
  await new Promise(r => setTimeout(r, 120));
  assert.strictEqual(replaced, 1, 'success does not replace placeholders');

  // HTTP 200 でも code !== 200 は失敗として扱う
  fetchResponse = {
    status: 200, headers: { get: () => 'application/json' },
    clone() { return { json: async () => ({ code: 500 }) }; }
  };
  await sandbox.fetch('/api/engineers');
  await new Promise(r => setTimeout(r, 120));
  assert.strictEqual(replaced, 2, 'code !== 200 schedules replacement');

  // 401（セッション切れ）は body.code !== 200 でも失敗表示にしない
  fetchResponse = {
    status: 401, headers: { get: () => 'application/json' },
    clone() { return { json: async () => ({ code: 401 }) }; }
  };
  await sandbox.fetch('/api/engineers');
  await new Promise(r => setTimeout(r, 120));
  assert.strictEqual(replaced, 2, '401 does not schedule replacement');

  // 法人の未割当だけが原因なら、差し替え時に理由を渡す。別の失敗が混ざれば汎用文言のまま
  const reasons = [];
  SES.listLoadError.replaceLoadingPlaceholders = reason => { reasons.push(reason); return 1; };
  const failure = (status, errorCode) => ({
    status, headers: { get: n => (n === 'X-SES-Error-Code' ? errorCode : 'application/json') }
  });
  fetchResponse = failure(403, 'LEGAL_ENTITY_NOT_ASSIGNED');
  await Promise.all([sandbox.fetch('/api/a'), sandbox.fetch('/api/b')]);
  await new Promise(r => setTimeout(r, 120));
  fetchResponse = failure(403, 'LEGAL_ENTITY_NOT_ASSIGNED');
  const first = sandbox.fetch('/api/a');
  fetchResponse = failure(500, null);
  await Promise.all([first, sandbox.fetch('/api/b')]);
  await new Promise(r => setTimeout(r, 120));
  fetchResponse = failure(403, null);
  await sandbox.fetch('/api/a');
  await new Promise(r => setTimeout(r, 120));
  assert.deepStrictEqual(reasons, ['法人が割り当てられていません', null, null]);

  // 0件の行は失敗表示と区別できる
  const emptyRow = SES.emptyRowHtml(5);
  assert(emptyRow.includes('データがありません') && emptyRow.includes('colspan="5"'));
  assert(!emptyRow.includes('data-ses-list-error'));

  // 請求書一覧・エイジング: 0件は「ありません」、法人の未割当は理由を出す
  const cells = {};
  const cell = s => (cells[s] = cells[s] || {
    tagName: s.endsWith('tbody') ? 'TBODY' : 'DIV', innerHTML: '', value: '', textContent: '',
    querySelector: () => null, querySelectorAll: () => [], appendChild() {}, setAttribute() {}
  });
  sandbox.document.querySelector = cell;
  sandbox.document.getElementById = id => cell('#' + id);
  sandbox.window.invoicePageSize = 10;
  SES.toast = { error() {} };
  SES.pagination = null;
  sandbox.console = { log() {}, error() {} };
  vm.runInContext(read('src/main/resources/static/js/modules/invoice.js')
    + '\n;globalThis.__inv = { loadInvoices, loadAging };', sandbox);
  const reply = (status, errorCode, data) => Object.assign(failure(status, errorCode), {
    ok: status === 200,
    json: async () => ({ code: status, data }),
    clone() { return { json: async () => ({ code: status, data }) }; }
  });
  const run = async (name, response) => {
    fetchResponse = response;
    sandbox.__inv[name](1);
    await new Promise(r => setTimeout(r, 20));
  };
  const inv = '#invoiceTable tbody';
  const aging = '#agingTable tbody';
  await run('loadInvoices', reply(200, null, { records: [], total: 0 }));
  assert(cells[inv].innerHTML.includes('対象の請求書がありません'), cells[inv].innerHTML);
  await run('loadInvoices', reply(403, 'LEGAL_ENTITY_NOT_ASSIGNED'));
  assert(cells[inv].innerHTML.includes('法人が割り当てられていません'), cells[inv].innerHTML);
  await run('loadInvoices', reply(500, null));
  assert(cells[inv].innerHTML.includes('読み込めませんでした'), cells[inv].innerHTML);
  await run('loadAging', reply(200, null, { rows: [], total: {} }));
  assert(cells[aging].innerHTML.includes('対象の請求書がありません'), cells[aging].innerHTML);
  await run('loadAging', reply(403, 'LEGAL_ENTITY_NOT_ASSIGNED'));
  assert(cells[aging].innerHTML.includes('法人が割り当てられていません'), cells[aging].innerHTML);
  assert.strictEqual(cells['#agingTable tfoot'].innerHTML, '');

  console.log('issue1232-1238 list state ok');
})().catch(e => { console.error(e); process.exit(1); });
