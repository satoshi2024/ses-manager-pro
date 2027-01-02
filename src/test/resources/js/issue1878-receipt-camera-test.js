/*
 * #1878: 領収書の添付で、カメラを直接起動して撮った写真を送れること。
 * 実物の my-expenses.js を読み込み、ボタンの表示、撮影後の受け渡し、送る前の検査、送信する中身を確かめる。
 * 実行: node src/test/resources/js/issue1878-receipt-camera-test.js
 */
'use strict';
const fs = require('fs');
const vm = require('vm');
const assert = require('assert');

const MB = 1024 * 1024;
const source = fs.readFileSync('src/main/resources/static/js/modules/my-expenses.js', 'utf8');
const html = fs.readFileSync('src/main/resources/templates/my-expenses/index.html', 'utf8');

function screen({ capture }) {
  const elements = {};
  const el = id => elements[id] || (elements[id] = {
    id, files: [], value: '', dataset: {}, listeners: {}, clicks: 0,
    // ボタンはテンプレートの初期表示（d-none）から始める
    classes: new Set(['d-none']),
    get classList() {
      return { add: c => this.classes.add(c), remove: c => this.classes.delete(c), toggle() {} };
    },
    addEventListener(type, listener) { this.listeners[type] = listener; },
    click() { this.clicks++; },
    appendChild() {}, querySelectorAll: () => [], reset() {}
  });
  const errors = [];
  const sent = [];
  let ready = null;
  class HTMLInputElement {}
  if (capture) HTMLInputElement.prototype.capture = '';
  const sandbox = {
    console, HTMLInputElement, URLSearchParams, Intl, Date,
    DataTransfer: class {
      constructor() { this.files = []; this.items = { add: file => this.files.push(file) }; }
    },
    FormData: class { append(name, file) { this[name] = file; } },
    fetch: (url, options) => {
      sent.push({ url, file: options.body.file });
      return Promise.resolve({ status: 200, text: () => Promise.resolve('{"code":200,"data":{}}') });
    },
    document: {
      addEventListener: (type, listener) => { ready = listener; },
      getElementById: el, querySelector: () => null, createElement: () => ({})
    },
    bootstrap: { Modal: Object.assign(function () { this.show = () => {}; }, { getInstance: () => ({ hide() {} }) }) },
    SES: {
      toast: { error: message => errors.push(message), success() {}, warning() {}, info() {} },
      i18n: { t: key => key },
      csrf: { header: () => ({}) },
      escapeHtml: String,
      pagination: { infoText: () => '' },
      api: { get: () => Promise.resolve({ records: [], current: 1, size: 10, total: 0 }) }
    }
  };
  sandbox.window = { addEventListener() {}, location: { search: '' } };
  vm.createContext(sandbox);
  vm.runInContext(source, sandbox);
  ready();
  const shoot = file => {
    el('receipt-camera').files = file ? [file] : [];
    el('receipt-camera').value = file ? 'C:\\fakepath\\' + file.name : '';
    el('receipt-camera').listeners.change();
  };
  return { sandbox, el, errors, sent, shoot };
}

const photo = (name, size = 3 * MB, type = 'image/jpeg') => ({ name, size, type });
const flush = () => new Promise(resolve => setTimeout(resolve, 0));

async function main() {
  // テンプレート: カメラ用の入力と、保存済みの写真・PDF を選ぶ今までの入力の両方がある。
  const input = id => (html.match(new RegExp(`<input[^>]*id="${id}"[^>]*>`)) || [''])[0];
  assert(input('receipt-camera').includes('accept="image/*"') && input('receipt-camera').includes('capture="environment"'));
  assert(input('receipt-file').includes('accept=".pdf,.png,.jpg,.jpeg"'));
  assert(!input('receipt-file').includes('capture'), '今までの選び方はカメラだけに固定しない');
  assert(/<button[^>]*id="receipt-camera-btn"[^>]*d-none/.test(html), '対応を確かめるまでボタンは隠す');

  // PC: ボタンは出さず、今までの選び方はそのまま送れる。
  const pc = screen({ capture: false });
  assert(pc.el('receipt-camera-btn').classes.has('d-none'));
  pc.sandbox.openReceiptModal('5');
  pc.el('receipt-file').files = [photo('a.pdf', MB, 'application/pdf')];
  pc.sandbox.uploadReceipt();
  assert.strictEqual(pc.sent[0].file.name, 'a.pdf');

  // スマートフォン: ボタン1つでカメラの入力が開き、撮った写真がそのまま送られる。
  const phone = screen({ capture: true });
  assert(!phone.el('receipt-camera-btn').classes.has('d-none'));
  phone.el('receipt-camera-btn').listeners.click();
  assert.strictEqual(phone.el('receipt-camera').clicks, 1);
  phone.sandbox.openReceiptModal('7');
  phone.shoot(photo('first.jpg'));
  assert.strictEqual(phone.el('receipt-file').files[0].name, 'first.jpg');
  assert.strictEqual(phone.el('receipt-camera').value, '', '撮り直しでも change が起きるよう空に戻す');
  phone.shoot(photo('second.jpg'));
  phone.shoot(null); // 撮らずに戻っても選択は残る
  phone.sandbox.uploadReceipt();
  await flush();
  assert.strictEqual(phone.sent.length, 1);
  assert.strictEqual(phone.sent[0].url, '/api/my/expenses/7/receipt');
  assert.strictEqual(phone.sent[0].file.name, 'second.jpg');
  assert.deepStrictEqual(phone.errors, []);

  // 10MB ちょうどは通し、超えた写真と許可しない形式は撮った時点で理由を出して選ばない。
  const limit = screen({ capture: true });
  limit.shoot(photo('limit.jpg', 10 * MB));
  limit.shoot(photo('big.jpg', 10 * MB + 1));
  limit.shoot(photo('shot.heic', MB, 'image/heic'));
  assert.deepStrictEqual(limit.errors, ['my.expense.receipt.photoTooLarge', 'my.expense.receipt.invalidType']);
  assert.strictEqual(limit.el('receipt-file').files[0].name, 'limit.jpg');

  // ファイルの欄から選んだ時の検査も今までどおり。
  limit.el('receipt-file').files = [photo('big.pdf', 10 * MB + 1, 'application/pdf')];
  limit.sandbox.uploadReceipt();
  assert.strictEqual(limit.errors[2], 'my.expense.receipt.tooLarge');
  assert.strictEqual(limit.sent.length, 0);
}

main().then(() => console.log('OK'), error => { console.error(error); process.exit(1); });
