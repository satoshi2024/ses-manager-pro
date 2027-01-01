// PR #1785 再レビュー中2: 休暇管理画面を実際に動かし、自分が代行した
// 差戻し中の一覧から開いて直し、再提出できることを確認する。
// 要員を選び直した状態では修正も再提出もしない。「新しく作る」で離れられる。
const fs = require('fs');
const vm = require('vm');
const assert = require('assert');

class El {
  constructor(id) {
    this.id = id || ''; this.value = ''; this.textContent = '';
    this.children = []; this.disabled = false; this.listeners = {};
    this._innerHTML = '';
    const classes = new Set();
    this.classList = {
      toggle: (c, force) => { if (force) classes.add(c); else classes.delete(c); },
      add: c => classes.add(c), remove: c => classes.delete(c),
      contains: c => classes.has(c)
    };
  }
  set innerHTML(v) { this._innerHTML = v; if (v === '') this.children = []; }
  get innerHTML() { return this._innerHTML; }
  appendChild(c) { this.children.push(c); return c; }
  addEventListener(type, fn) { this.listeners[type] = fn; }
  click() { if (this.listeners.click) this.listeners.click(); }
  querySelector() { return null; }
}

const elements = {};
function el(id) {
  if (!elements[id]) elements[id] = new El(id);
  return elements[id];
}
el('leaveProxyNew').classList.add('d-none');
el('leaveProxyType').value = '有給';
el('leaveError').classList.add('d-none');

const calls = [];
const toasts = [];
function response(data) {
  return Promise.resolve({ ok: true, json: () => Promise.resolve({ code: 200, data }) });
}
// 低1: 修正保存（PUT）を待たせて、その間に別申請を開こうとする手順用。
let deferredPut = null;
function deferPut() {
  let resolve, reject;
  const promise = new Promise((res, rej) => { resolve = res; reject = rej; });
  deferredPut = { promise, resolve, reject };
  return deferredPut;
}
let returnedRows = [{
  id: 5, engineerId: 20, engineerName: 'B', leaveType: '有給',
  startDate: '2027-01-12', endDate: '2027-01-12', startTime: null, endTime: null,
  reason: '私用', status: '申請中', approvalStatus: 'returned',
  approvalComment: '日付を直してください'
}];
const sandbox = {
  console, Promise, URLSearchParams,
  window: { location: { search: '' } },
  document: {
    getElementById(id) { return id === 'leaveGrantSubmit' || id === 'leaveGrantEngineer' ? null : el(id); },
    createElement() { return new El(''); },
    querySelector() { return null; }
  },
  fetch(url, options) {
    const method = (options && options.method) || 'GET';
    calls.push([method, url, options && options.body ? JSON.parse(options.body) : null]);
    if (url.startsWith('/api/engineers/options')) return response([{ id: 10, name: 'A' }, { id: 20, name: 'B' }]);
    if (url === '/api/leave/proxy/returned') return response(returnedRows);
    if (method === 'PUT' && deferredPut) {
      const d = deferredPut; deferredPut = null; return d.promise;
    }
    if (url.startsWith('/api/leave?month=')) return response([]);
    return response({});
  },
  SES: {
    escapeHtml: s => String(s),
    i18n: { t: (k, fb) => (Array.isArray(fb) ? k : (fb || k)) },
    toast: {
      success: m => toasts.push(['success', m]),
      error: m => toasts.push(['error', m])
    },
    errorText: (e, fb) => (e && e.message) || fb,
    csrf: { header: () => ({}) }
  }
};
vm.createContext(sandbox);
vm.runInContext(fs.readFileSync('src/main/resources/static/js/modules/leave-management.js', 'utf8'), sandbox);

const tick = async () => { for (let i = 0; i < 15; i++) await Promise.resolve(); };
const find = (method, url) => calls.filter(c => c[0] === method && c[1] === url);

(async () => {
  await tick();
  // 差戻し一覧が出る
  const box = el('leaveProxyReturned');
  assert.strictEqual(box.children.length, 1);
  assert(box.children[0].children[0].textContent.includes('日付を直してください'));

  // 開くと要員が固定され、内容が入る
  box.children[0].children[1].click();
  await tick();
  assert.strictEqual(el('leaveProxyEngineer').value, '20');
  assert.strictEqual(el('leaveProxyEngineer').disabled, true);
  assert.strictEqual(el('leaveProxyStart').value, '2027-01-12');
  assert.strictEqual(el('leaveProxySubmit').textContent, '直して再提出');
  assert.strictEqual(el('leaveProxyNew').classList.contains('d-none'), false);

  // 要員を選び直した状態では修正も再提出もしない
  el('leaveProxyEngineer').value = '10';
  el('leaveProxySubmit').click();
  await tick();
  assert.strictEqual(find('PUT', '/api/leave/5/proxy').length, 0);
  assert(toasts.some(t => t[0] === 'error' && t[1].includes('一致しません')), JSON.stringify(toasts));

  // 日付を直して再提出する
  el('leaveProxyEngineer').value = '20';
  el('leaveProxyStart').value = '2027-01-13';
  el('leaveProxyEnd').value = '2027-01-13';
  el('leaveProxySubmit').click();
  await tick();
  const updated = find('PUT', '/api/leave/5/proxy');
  assert.strictEqual(updated.length, 1);
  assert.strictEqual(updated[0][2].engineerId, 20);
  assert.strictEqual(updated[0][2].startDate, '2027-01-13');
  assert.strictEqual(find('POST', '/api/leave/5/proxy-resubmit').length, 1);
  assert.strictEqual(el('leaveProxyEngineer').disabled, false);

  // 再度開いて「新しく作る」で離れ、新規の代行申請ができる
  await tick();
  el('leaveProxyReturned').children[0].children[1].click();
  await tick();
  assert.strictEqual(el('leaveProxyEngineer').disabled, true);
  el('leaveProxyNew').click();
  await tick();
  assert.strictEqual(el('leaveProxyEngineer').disabled, false);
  assert.strictEqual(el('leaveProxyEngineer').value, '');
  el('leaveProxyEngineer').value = '10';
  el('leaveProxyStart').value = '2027-01-14';
  el('leaveProxySubmit').click();
  await tick();
  const created = find('POST', '/api/leave/proxy');
  assert.strictEqual(created.length, 1);
  assert.strictEqual(created[0][2].engineerId, 10);

  // 低1: 5の修正保存（PUT）待機中に6を開こうとしても開けず、
  // 保存後は5だけが再提出され、6は直さないまま再提出されない
  returnedRows = [returnedRows[0], {
    id: 6, engineerId: 10, engineerName: 'A', leaveType: '有給',
    startDate: '2027-01-15', endDate: '2027-01-15', startTime: null, endTime: null,
    reason: '通院', status: '申請中', approvalStatus: 'returned',
    approvalComment: '理由を直してください'
  }];
  el('leaveProxyNew').click(); // 一覧を読み直す
  await tick();
  assert.strictEqual(el('leaveProxyReturned').children.length, 2);
  el('leaveProxyReturned').children[0].children[1].click(); // 5を開く
  await tick();
  assert.strictEqual(el('leaveProxyEngineer').value, '20');
  el('leaveProxyStart').value = '2027-01-13';
  el('leaveProxyEnd').value = '2027-01-13';
  const put5 = deferPut();
  el('leaveProxySubmit').click();
  await tick();
  assert.strictEqual(find('PUT', '/api/leave/5/proxy').length, 2);
  // 処理中は再開・再提出・「新しく作る」がすべて無効
  assert.strictEqual(el('leaveProxyReturned').children[1].children[1].disabled, true, '6の再開ボタンが無効');
  assert.strictEqual(el('leaveProxySubmit').disabled, true);
  assert.strictEqual(el('leaveProxyNew').disabled, true);
  // 無効ボタンを押しても6は開かれず、5の入力のまま
  el('leaveProxyReturned').children[1].children[1].click();
  el('leaveProxyNew').click();
  await tick();
  assert.strictEqual(el('leaveProxyEngineer').value, '20');
  assert.strictEqual(el('leaveProxyStart').value, '2027-01-13');
  put5.resolve({ ok: true, json: () => Promise.resolve({ code: 200, data: {} }) });
  await tick(); await tick();
  assert.strictEqual(find('POST', '/api/leave/5/proxy-resubmit').length, 2);
  assert.strictEqual(find('PUT', '/api/leave/6/proxy').length, 0);
  assert.strictEqual(find('POST', '/api/leave/6/proxy-resubmit').length, 0);
  // 完了後はボタンが戻る
  assert.strictEqual(el('leaveProxySubmit').disabled, false);
  assert.strictEqual(el('leaveProxyNew').disabled, false);
  assert.strictEqual(el('leaveProxyReturned').children[1].children[1].disabled, false);

  // 低1: 保存が失敗してもボタンが戻り、開いている申請はそのまま続けられる
  el('leaveProxyReturned').children[1].children[1].click(); // 6を開く
  await tick();
  assert.strictEqual(el('leaveProxyEngineer').value, '10');
  const put6 = deferPut();
  el('leaveProxySubmit').click();
  await tick();
  assert.strictEqual(find('PUT', '/api/leave/6/proxy').length, 1);
  assert.strictEqual(el('leaveProxyReturned').children[0].children[1].disabled, true);
  assert.strictEqual(el('leaveProxyNew').disabled, true);
  put6.reject(new Error('保存失敗'));
  await tick(); await tick();
  assert.strictEqual(find('POST', '/api/leave/6/proxy-resubmit').length, 0);
  assert.strictEqual(el('leaveProxySubmit').disabled, false);
  assert.strictEqual(el('leaveProxyNew').disabled, false);
  assert.strictEqual(el('leaveProxyReturned').children[0].children[1].disabled, false);
  assert.strictEqual(el('leaveProxyEngineer').value, '10');
  assert.strictEqual(el('leaveProxyEngineer').disabled, true);

  console.log('ok');
})().catch(e => { console.error(e); process.exit(1); });
