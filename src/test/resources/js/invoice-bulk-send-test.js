// #1867 請求書の一括送付: 送る前の確認に宛先・金額・送れない理由が出ること、送れる請求書だけを申請すること、
// 通信が切れた時に押し直しを勧めず確かめ方を伝えることを、実物の invoice.js を最小の DOM で動かして確認する。
const fs = require('fs');
const vm = require('vm');
const assert = require('assert');

const source = fs.readFileSync('src/main/resources/static/js/modules/invoice.js', 'utf8');
const escapeHtml = s => String(s == null ? '' : s)
  .replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');

const elements = {};
function el(id) {
  if (!elements[id]) {
    const classes = new Set();
    elements[id] = {
      textContent: '', innerHTML: '', disabled: false, value: '', addEventListener() {},
      classList: { add: c => classes.add(c), remove: c => classes.delete(c), contains: c => classes.has(c), toggle() {} }
    };
  }
  return elements[id];
}

let checked = [];
let previewRows = [];
let putHandler = null;
const gets = [];
const puts = [];
const toasts = [];
let shown = 0;
const context = {
  console: { log() {}, error() {} }, setTimeout, URLSearchParams, Intl,
  document: {
    addEventListener() {}, getElementById: el,
    querySelector: selector => el(selector),
    querySelectorAll: selector => selector === '.invoice-select:checked' ? checked.map(value => ({ value: String(value) })) : []
  },
  bootstrap: { Modal: class { show() { shown++; } } },
  fetch: () => new Promise(() => {}),
  SES: {
    escapeHtml,
    i18n: { t: (key, args) => Array.isArray(args) ? key + '|' + args.join('|') : key },
    toast: { error: m => toasts.push(m), success() {} },
    errorText: (error, fallback, network) => error.networkError ? network : error.message,
    once: (key, send) => send(),
    api: {
      get: url => { gets.push(url); return Promise.resolve(previewRows); },
      put: (url, body) => { puts.push({ url, body: JSON.parse(JSON.stringify(body)) }); return putHandler(); }
    }
  }
};
context.window = context;
context.location = { search: '' };
vm.createContext(context);
vm.runInContext(source, context);
context.loadInvoices = () => { context.reloaded = (context.reloaded || 0) + 1; };

const tick = () => new Promise(resolve => setTimeout(resolve, 0));

(async () => {
  // 何も選ばなければ、問い合わせずに知らせる。
  context.openBulkSendModal();
  assert.deepStrictEqual(toasts, ['invoice.alert.selectRequired']);
  assert.strictEqual(gets.length, 0);

  checked = [1, 2, 3];
  previewRows = [
    { invoiceId: 1, version: 4, invoiceNo: 'INV-1', customerName: '<b>顧客</b>', total: 110000, email: true, recipient: 'a@example.invalid', warnings: ['invoice.warning.bankAccountMissing'], sendable: true },
    { invoiceId: 2, version: 0, invoiceNo: 'INV-2', customerName: '顧客2', total: 5000, email: true, warnings: [], sendable: false, reason: '宛先がありません' },
    { invoiceId: 3, version: 1, invoiceNo: 'INV-3', customerName: '顧客3', total: 220000, email: false, warnings: [], sendable: true }
  ];
  context.openBulkSendModal();
  await tick();
  assert.strictEqual(gets[0], '/api/invoices/bulk-send/preview?invoiceIds=1,2,3');
  assert.strictEqual(shown, 1);
  const table = el('#bulkSendTable tbody');
  const submit = el('btnSubmitBulkSend');
  assert.strictEqual(el('bulkSendSummary').textContent, 'invoice.bulkSend.summary|3|2|￥330,000|1');
  assert.ok(table.innerHTML.includes('a@example.invalid'));
  assert.ok(table.innerHTML.includes('宛先がありません'));
  assert.ok(table.innerHTML.includes('invoice.bulkSend.manual'));
  assert.ok(table.innerHTML.includes('invoice.warning.bankAccountMissing'));
  assert.ok(!table.innerHTML.includes('<b>顧客'), '顧客名をHTMLとして出さない');
  assert.strictEqual(submit.disabled, false);

  // 送れる請求書だけを、見せた版と一緒に申請する。2回押しても1回だけ。
  putHandler = () => Promise.resolve([
    { invoiceId: 1, invoiceNo: 'INV-1', status: 'REQUESTED' },
    { invoiceId: 3, invoiceNo: 'INV-3', status: 'FAILED', reason: '確認した後に内容が変わりました' }
  ]);
  context.submitBulkSend();
  context.submitBulkSend();
  await tick();
  assert.strictEqual(puts.length, 1);
  assert.deepStrictEqual(puts[0], { url: '/api/invoices/bulk-send', body: { invoices: [{ invoiceId: 1, version: 4 }, { invoiceId: 3, version: 1 }] } });
  assert.strictEqual(el('bulkSendSummary').textContent, 'invoice.bulkSend.result|1|0|1');
  assert.ok(table.innerHTML.includes('確認した後に内容が変わりました'));
  assert.ok(submit.classList.contains('d-none'), '結果の後は申請のボタンを出さない');
  assert.strictEqual(context.reloaded, 1);

  // 通信が切れた時は、申請が済んだか分からないことと確かめ方を伝え、そのままの押し直しはさせない。
  context.openBulkSendModal();
  await tick();
  putHandler = () => Promise.reject({ networkError: true });
  await context.submitBulkSend();
  assert.strictEqual(el('bulkSendSummary').textContent, 'invoice.bulkSend.unknown');
  assert.strictEqual(submit.disabled, true);

  // 送れる請求書が無ければ、申請のボタンは押せない。
  previewRows = [{ ...previewRows[1] }, { invoiceId: 9, sendable: false, warnings: [], reason: '請求書が見つかりません' }];
  context.openBulkSendModal();
  await tick();
  assert.strictEqual(submit.disabled, true);
  assert.ok(table.innerHTML.includes('請求書が見つかりません'));
  console.log('ok');
})().catch(error => { console.error(error); process.exit(1); });
