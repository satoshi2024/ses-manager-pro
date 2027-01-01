// PR #1785 再レビュー高3・中1・中2: 経費代行画面を実際に動かして確認する。
// 手順: 要員Aで下書き作成 → 要員Bへ選び直して提出を押してもA名義で上書き・
// 提出されないこと。「新しく作る」で離れられること。差戻し一覧から直して
// 再申請できること。「自動」は ledgerOnlyReason=null、明示NONEはNONEを送ること。
// 3回目中1: Aの領収書を選んで添付に失敗した後、Bの差戻しを再開して提出しても
// Aの領収書ファイルがBの申請に添付されないこと。
const fs = require('fs');
const vm = require('vm');
const assert = require('assert');

class El {
  constructor(id) {
    this.id = id || ''; this.textContent = '';
    this.children = []; this.disabled = false; this.files = [];
    // 実ブラウザのファイル入力と同じく、valueを空にすると選択ファイルも消える。
    let value = '';
    Object.defineProperty(this, 'value', {
      get: () => value,
      set: v => { value = v; if (v === '') this.files = []; }
    });
    this.listeners = {}; this._innerHTML = '';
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
  querySelectorAll() { return []; }
}

const elements = {};
function el(id) {
  if (!elements[id]) elements[id] = new El(id);
  return elements[id];
}
el('expenseProxySubmitDraft').classList.add('d-none');
el('expenseProxyNewDraft').classList.add('d-none');
el('expenseProxyCategory').value = '交通費';
el('expenseProxyLedgerOnlyReason').value = '';

const calls = [];
const fetchCalls = [];
const toasts = [];
let applicationRows = [];
// 低1: 修正保存（PUT）を待たせて、その間に別申請を開こうとする手順用。
let deferredPut = null;
function deferPut() {
  let resolve, reject;
  const promise = new Promise((res, rej) => { resolve = res; reject = rej; });
  deferredPut = { promise, resolve, reject };
  return deferredPut;
}
const sandbox = {
  console, Promise, URLSearchParams,
  FormData: class {
    constructor() { this.entries = []; }
    append(k, v) { this.entries.push([k, v]); }
  },
  window: { location: { search: '' } },
  document: {
    _handlers: {},
    addEventListener(type, fn) { (this._handlers[type] = this._handlers[type] || []).push(fn); },
    getElementById(id) { return id === 'searchForm' ? null : el(id); },
    createElement() { return new El(''); }
  },
  bootstrap: { Modal: { getOrCreateInstance() { return { show() {} }; } } },
  // 領収書添付は常に失敗させる（3回目中1の手順）。呼ばれた先と中身を記録する。
  fetch(url, opts) {
    fetchCalls.push([url, opts && opts.body ? opts.body.entries : []]);
    return Promise.resolve({
      json: () => Promise.resolve({ code: 500, message: '領収書の添付に失敗しました' })
    });
  },
  SES: {
    escapeHtml: s => String(s),
    i18n: { t: (k, fb) => fb || k },
    toast: {
      success: m => toasts.push(['success', m]),
      error: m => toasts.push(['error', m])
    },
    errorText: (e, fb) => (e && e.message) || fb,
    csrf: { header: () => ({}) },
    util: { formatCurrency: v => '¥' + v },
    api: {
      get(url) {
        calls.push(['GET', url]);
        if (url.startsWith('/api/engineers/options')) {
          return Promise.resolve([{ id: 10, name: 'A' }, { id: 20, name: 'B' }]);
        }
        if (url === '/api/expense-requests/proxy/applications') {
          return Promise.resolve(applicationRows);
        }
        return Promise.resolve([]);
      },
      post(url, body) {
        calls.push(['POST', url, body]);
        if (url === '/api/expense-requests/proxy') return Promise.resolve({ id: 101, approvalStatus: null });
        return Promise.resolve({});
      },
      put(url, body) {
        calls.push(['PUT', url, body]);
        if (deferredPut) { const d = deferredPut; deferredPut = null; return d.promise; }
        return Promise.resolve({});
      }
    }
  }
};
vm.createContext(sandbox);
vm.runInContext(fs.readFileSync('src/main/resources/static/js/modules/expense-management.js', 'utf8'), sandbox);

const tick = async () => { for (let i = 0; i < 10; i++) await Promise.resolve(); };
const find = (method, url) => calls.filter(c => c[0] === method && c[1] === url);

(async () => {
  sandbox.document._handlers.DOMContentLoaded.forEach(fn => fn());
  await tick();

  // 1. 要員A・領収書なし・「自動」で代行申請 → 下書き101、ledgerOnlyReason=null
  el('expenseProxyEngineer').value = '10';
  el('expenseProxyDate').value = '2027-01-04';
  el('expenseProxyAmount').value = '1000';
  el('expenseProxyLedgerOnlyReason').value = '';
  el('expenseProxyCreate').click();
  await tick();
  const created = find('POST', '/api/expense-requests/proxy');
  assert.strictEqual(created.length, 1);
  assert.strictEqual(created[0][2].engineerId, 10);
  assert.strictEqual(created[0][2].ledgerOnlyReason, null, '自動はnullを送る（中1）');
  // 下書きを開いている間は要員選択が固定され、「新しく作る」が出る（高3）
  assert.strictEqual(el('expenseProxyEngineer').disabled, true);
  assert.strictEqual(el('expenseProxyNewDraft').classList.contains('d-none'), false);

  // 2. 要員Bへ選び直してBの金額で押しても、Aの下書きは更新・提出されない
  el('expenseProxyEngineer').value = '20';
  el('expenseProxyAmount').value = '9999';
  el('expenseProxyCreate').click();
  await tick();
  assert.strictEqual(find('PUT', '/api/expense-requests/101/proxy').length, 0);
  assert.strictEqual(find('POST', '/api/expense-requests/101/proxy-submit').length, 0);
  assert(toasts.some(t => t[0] === 'error' && t[1].includes('一致しません')), JSON.stringify(toasts));

  // 3. 「新しく作る」で下書きから離れ、要員を選び直せる。差戻しも一覧に出る（中2）
  applicationRows = [{
    id: 202, engineerId: 20, engineerName: 'B', status: '申請中', approvalStatus: 'returned',
    expenseDate: '2027-01-03', category: '交通費', amount: 500, description: '電車',
    ledgerOnlyReason: 'NONE', approvalComment: '金額を直してください'
  }];
  el('expenseProxyNewDraft').click();
  await tick();
  assert.strictEqual(el('expenseProxyEngineer').disabled, false);
  assert.strictEqual(el('expenseProxyEngineer').value, '');
  const box = el('expenseProxyDrafts');
  assert.strictEqual(box.children.length, 1);
  assert(box.children[0].children[0].textContent.includes('差戻し'));
  assert(box.children[0].children[0].textContent.includes('金額を直してください'));

  // 4. 差戻しを開いて直し、「自動」に戻して再申請する
  box.children[0].children[1].click();
  await tick();
  assert.strictEqual(el('expenseProxyEngineer').value, '20');
  assert.strictEqual(el('expenseProxyEngineer').disabled, true);
  assert.strictEqual(el('expenseProxySubmitDraft').textContent, '再申請');
  el('expenseProxyAmount').value = '600';
  el('expenseProxyLedgerOnlyReason').value = '';
  el('expenseProxySubmitDraft').click();
  await tick();
  const updated = find('PUT', '/api/expense-requests/202/proxy');
  assert.strictEqual(updated.length, 1);
  assert.strictEqual(updated[0][2].engineerId, 20);
  assert.strictEqual(updated[0][2].amount, 600);
  assert.strictEqual(updated[0][2].ledgerOnlyReason, null);
  assert.strictEqual(find('POST', '/api/expense-requests/202/proxy-resubmit').length, 1);
  assert.strictEqual(el('expenseProxyEngineer').disabled, false);

  // 5. 明示したNONEはNONEのまま送る（自動と区別する）
  el('expenseProxyEngineer').value = '10';
  el('expenseProxyDate').value = '2027-01-04';
  el('expenseProxyAmount').value = '15000';
  el('expenseProxyLedgerOnlyReason').value = 'NONE';
  el('expenseProxyCreate').click();
  await tick();
  const created2 = find('POST', '/api/expense-requests/proxy');
  assert.strictEqual(created2.length, 2);
  assert.strictEqual(created2[1][2].ledgerOnlyReason, 'NONE');

  // 6. 低1: 301の修正保存（PUT）待機中に302を開こうとしても開けず、
  // 保存後は301だけが再申請され、302は直さないまま再申請されない
  applicationRows = [
    { id: 301, engineerId: 10, engineerName: 'A', status: '申請中', approvalStatus: 'returned',
      expenseDate: '3027-01-03', category: '交通費', amount: 500, description: '電車' },
    { id: 302, engineerId: 20, engineerName: 'B', status: '申請中', approvalStatus: 'returned',
      expenseDate: '3027-01-03', category: '交通費', amount: 700, description: 'バス' }
  ];
  el('expenseProxyNewDraft').click();
  await tick();
  assert.strictEqual(box.children.length, 2);
  box.children[0].children[1].click(); // 301を開く
  await tick();
  assert.strictEqual(el('expenseProxyEngineer').value, '10');
  el('expenseProxyAmount').value = '550';
  const put301 = deferPut();
  el('expenseProxySubmitDraft').click();
  await tick();
  assert.strictEqual(find('PUT', '/api/expense-requests/301/proxy').length, 1);
  // 処理中は再開・再申請・「新しく作る」・代行申請がすべて無効
  assert.strictEqual(box.children[1].children[1].disabled, true, '302の再開ボタンが無効');
  assert.strictEqual(el('expenseProxySubmitDraft').disabled, true);
  assert.strictEqual(el('expenseProxyNewDraft').disabled, true);
  assert.strictEqual(el('expenseProxyCreate').disabled, true);
  // 無効ボタンを押しても302は開かれず、301の入力のまま
  box.children[1].children[1].click();
  el('expenseProxyNewDraft').click();
  await tick();
  assert.strictEqual(el('expenseProxyEngineer').value, '10');
  assert.strictEqual(el('expenseProxyAmount').value, '550');
  put301.resolve({});
  await tick(); await tick();
  assert.strictEqual(find('POST', '/api/expense-requests/301/proxy-resubmit').length, 1);
  assert.strictEqual(find('PUT', '/api/expense-requests/302/proxy').length, 0);
  assert.strictEqual(find('POST', '/api/expense-requests/302/proxy-resubmit').length, 0);
  // 完了後はボタンが戻る
  assert.strictEqual(el('expenseProxyCreate').disabled, false);
  assert.strictEqual(el('expenseProxySubmitDraft').disabled, false);
  assert.strictEqual(el('expenseProxyNewDraft').disabled, false);
  assert.strictEqual(box.children[1].children[1].disabled, false);

  // 7. 低1: 保存が失敗してもボタンが戻り、開いている申請はそのまま続けられる
  box.children[1].children[1].click(); // 302を開く
  await tick();
  assert.strictEqual(el('expenseProxyEngineer').value, '20');
  const put302 = deferPut();
  el('expenseProxySubmitDraft').click();
  await tick();
  assert.strictEqual(find('PUT', '/api/expense-requests/302/proxy').length, 1);
  assert.strictEqual(box.children[0].children[1].disabled, true);
  assert.strictEqual(el('expenseProxyNewDraft').disabled, true);
  put302.reject(new Error('保存失敗'));
  await tick(); await tick();
  assert.strictEqual(find('POST', '/api/expense-requests/302/proxy-resubmit').length, 0);
  assert.strictEqual(el('expenseProxyCreate').disabled, false);
  assert.strictEqual(el('expenseProxySubmitDraft').disabled, false);
  assert.strictEqual(el('expenseProxyNewDraft').disabled, false);
  assert.strictEqual(box.children[0].children[1].disabled, false);
  assert.strictEqual(el('expenseProxyEngineer').value, '20');
  assert.strictEqual(el('expenseProxyEngineer').disabled, true);
  // 6. 3回目中1: Aの領収書を選んで添付に失敗 → Bの差戻しを再開 → そのまま
  //    提出しても、Aの領収書がBの申請に添付されないこと
  applicationRows = [{
    id: 202, engineerId: 20, engineerName: 'B', status: '申請中', approvalStatus: 'returned',
    expenseDate: '2027-01-03', category: '交通費', amount: 500, description: '電車',
    ledgerOnlyReason: 'NONE', approvalComment: '金額を直してください'
  }];
  el('expenseProxyNewDraft').click();
  await tick();
  el('expenseProxyEngineer').value = '10';
  el('expenseProxyDate').value = '2027-01-04';
  el('expenseProxyAmount').value = '1000';
  el('expenseProxyLedgerOnlyReason').value = '';
  el('expenseProxyReceipt').value = 'C:\\fakepath\\A-receipt.pdf';
  el('expenseProxyReceipt').files = [{ name: 'A-receipt.pdf' }];
  const resubmitsBefore = find('POST', '/api/expense-requests/202/proxy-resubmit').length;
  el('expenseProxyCreate').click();
  await tick(); await tick();
  // Aの下書き101への添付だけが試みられ、失敗してファイルは入力欄に残る
  assert.strictEqual(fetchCalls.length, 1, JSON.stringify(fetchCalls));
  assert.strictEqual(fetchCalls[0][0], '/api/expense-requests/101/proxy-receipt');
  assert.strictEqual(fetchCalls[0][1][0][1].name, 'A-receipt.pdf');
  assert.strictEqual(el('expenseProxyReceipt').files.length, 1);
  assert(toasts.some(t => t[0] === 'error' && t[1].includes('領収書の添付に失敗')),
    JSON.stringify(toasts));
  // 一覧からBの差戻しを再開すると、領収書の入力欄は空になる
  assert.strictEqual(box.children.length, 1);
  box.children[0].children[1].click();
  await tick();
  assert.strictEqual(el('expenseProxyEngineer').value, '20');
  assert.strictEqual(el('expenseProxyReceipt').value, '',
    '再開時に前の領収書ファイルが残っている（3回目中1）');
  assert.strictEqual(el('expenseProxyReceipt').files.length, 0);
  // そのまま提出しても、AのファイルはB（202）に添付されず再申請だけされる
  el('expenseProxySubmitDraft').click();
  await tick(); await tick();
  assert.strictEqual(fetchCalls.length, 1,
    'Bの提出で領収書添付が呼ばれた: ' + JSON.stringify(fetchCalls));
  assert.strictEqual(find('POST', '/api/expense-requests/202/proxy-resubmit').length,
    resubmitsBefore + 1);

  console.log('ok');
})().catch(e => { console.error(e); process.exit(1); });
