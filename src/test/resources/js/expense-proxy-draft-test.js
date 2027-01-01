// PR #1785 再レビュー高3・中1・中2: 経費代行画面を実際に動かして確認する。
// 手順: 要員Aで下書き作成 → 要員Bへ選び直して提出を押してもA名義で上書き・
// 提出されないこと。「新しく作る」で離れられること。差戻し一覧から直して
// 再申請できること。「自動」は ledgerOnlyReason=null、明示NONEはNONEを送ること。
const fs = require('fs');
const vm = require('vm');
const assert = require('assert');

class El {
  constructor(id) {
    this.id = id || ''; this.value = ''; this.textContent = '';
    this.children = []; this.disabled = false; this.files = [];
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
const toasts = [];
let applicationRows = [];
const sandbox = {
  console, Promise, URLSearchParams, FormData: class {},
  window: { location: { search: '' } },
  document: {
    _handlers: {},
    addEventListener(type, fn) { (this._handlers[type] = this._handlers[type] || []).push(fn); },
    getElementById(id) { return id === 'searchForm' ? null : el(id); },
    createElement() { return new El(''); }
  },
  bootstrap: { Modal: { getOrCreateInstance() { return { show() {} }; } } },
  fetch() { return Promise.reject(new Error('receipt fetch must not be called')); },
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
      put(url, body) { calls.push(['PUT', url, body]); return Promise.resolve({}); }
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

  console.log('ok');
})().catch(e => { console.error(e); process.exit(1); });
