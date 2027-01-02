// #1906 BP支払の「税・口座」: 税込で入れた金額を税抜と税へ分けて保存の中身に入れること、
// 続けて押しても二度引かないことを、実物の invoice.js を最小の DOM で動かして確認する。
const fs = require('fs');
const vm = require('vm');
const assert = require('assert');

const source = fs.readFileSync('src/main/resources/static/js/modules/invoice.js', 'utf8');
const elements = {};
function el(id) {
  if (!elements[id]) {
    const handlers = {};
    elements[id] = {
      value: '', textContent: '', innerHTML: '', checked: false, disabled: false, dataset: {}, handlers,
      addEventListener(type, fn) { (handlers[type] = handlers[type] || []).push(fn); },
      // 実際のbuttonと同じく、disabledの間はclickを届けない
      fire(type) { if (!(type === 'click' && this.disabled)) (handlers[type] || []).forEach(fn => fn({ target: this })); },
      appendChild() {}, querySelector: () => null, querySelectorAll: () => [],
      classList: { add() {}, remove() {}, toggle() {}, contains: () => false }
    };
  }
  return elements[id];
}

const ready = [];
const puts = [];
const errors = [];
const context = {
  console: { log() {}, error() {} }, setTimeout, URLSearchParams, Intl,
  document: {
    addEventListener(type, fn) { if (type === 'DOMContentLoaded') ready.push(fn); },
    getElementById: el, querySelector: el, querySelectorAll: () => [], createElement: () => el('created')
  },
  bootstrap: { Modal: { getOrCreateInstance: () => ({ show() {} }), getInstance: () => null } },
  fetch: (url, options) => {
    if (options && options.method === 'PUT') puts.push({ url, body: JSON.parse(options.body) });
    return new Promise(() => {});
  },
  SES: { escapeHtml: String, csrf: { header: () => ({}) }, toast: { error: m => errors.push(m), success() {} }, i18n: { t: key => key } }
};
context.window = context;
context.location = { search: '' };
vm.createContext(context);
vm.runInContext(source, context);
context.loadGlBankAccountsInto = () => Promise.resolve();
// この画面の初期処理のうち、税・口座のものだけを動かす
const setup = ready.filter(fn => fn.toString().includes('btnBpTaxSplit'));
assert.strictEqual(setup.length, 1);
setup[0]();

function open(row) {
  context.row = Object.assign({ id: 5, version: 3, serviceEndDate: '2026-10-31', taxRate: 0.1 }, row);
  vm.runInContext("bpPaymentRowMap.set('5', row); openBpTaxModal(5);", context);
}
function save() {
  el('btnSaveBpTax').fire('click');
  return puts.pop().body;
}
const shown = () => [el('bpTaxExclusiveAmount').value, el('bpTaxAmount').value, el('bpTaxInclusiveAmount').textContent].map(String);

// 分けなければ、今の金額のまま送る
open({ amount: 500000, taxAmount: 50000 });
assert.deepStrictEqual(shown(), ['500000', '50000', '￥550,000']);
assert.strictEqual(save().amount, 500000);

// 分けると合計が元の金額になる。続けて押しても二度引かない
el('btnBpTaxSplit').fire('click');
el('btnBpTaxSplit').fire('click');
assert.deepStrictEqual(shown(), ['454546', '45454', '￥500,000']);
const body = save();
assert.deepStrictEqual([body.amount, body.taxAmount, body.taxRate, body.version], [454546, 45454, 0.1, 3]);

// 請求書から転記した税額は、計算し直さずに使う
open({ amount: 500000, taxAmount: 45455, taxAmountFromInvoice: 1 });
el('btnBpTaxSplit').fire('click');
assert.deepStrictEqual(shown(), ['454545', '45455', '￥500,000']);

// 税率0%は分けても変わらない
open({ amount: 500000, taxAmount: 0, taxRate: 0 });
el('btnBpTaxSplit').fire('click');
assert.deepStrictEqual(shown(), ['500000', '0', '￥500,000']);

// 税抜金額を手で変えたら、前の税額を残さずサーバーの計算に任せる
open({ amount: 500000, taxAmount: 50000 });
el('bpTaxExclusiveAmount').value = '400000';
el('bpTaxExclusiveAmount').fire('input');
assert.strictEqual(el('bpTaxInclusiveAmount').textContent, 'invoice.bpTax.autoCalc');
const manual = save();
assert.deepStrictEqual([manual.amount, manual.taxAmount], [400000, null]);

// 空欄・0・円未満は、分けることも保存もせずに知らせる
for (const invalid of ['', '0', '100.5']) {
  open({ amount: 500000, taxAmount: 50000 });
  el('bpTaxExclusiveAmount').value = invalid;
  errors.length = 0;
  el('btnBpTaxSplit').fire('click');
  el('btnSaveBpTax').fire('click');
  assert.strictEqual(errors.length, 2, invalid);
  assert.strictEqual(puts.length, 0, invalid);
}
console.log('OK');
