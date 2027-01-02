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

function screen({ capture, hold = false }) {
  const elements = {};
  const el = id => elements[id] || (elements[id] = {
    id, files: [], dataset: {}, listeners: {}, clicks: 0, text: '',
    // 実物と同じく、value を空にすると選んだファイルも消える
    get value() { return this.text; },
    set value(next) { this.text = next; if (!next) this.files = []; },
    // ボタンはテンプレートの初期表示（d-none）から始める
    classes: new Set(['d-none']),
    get classList() {
      return {
        add: c => this.classes.add(c), remove: c => this.classes.delete(c),
        toggle: (c, on) => (on ? this.classes.add(c) : this.classes.delete(c))
      };
    },
    addEventListener(type, listener) { this.listeners[type] = listener; },
    click() { this.clicks++; },
    appendChild() {}, querySelectorAll: () => [], reset() {}
  });
  const errors = [];
  const sent = [];
  const replies = [];
  let hides = 0;
  let ready = null;
  class HTMLInputElement {}
  if (capture) HTMLInputElement.prototype.capture = '';
  const sandbox = {
    console, HTMLInputElement, URLSearchParams, Intl, Date,
    FormData: class { append(name, file) { this[name] = file; } },
    fetch: (url, options) => {
      sent.push({ url, file: options.body.file });
      const ok = { status: 200, text: () => Promise.resolve('{"code":200,"data":{}}') };
      if (!hold) return Promise.resolve(ok);
      // 応答の順番をテストから決める
      return new Promise((resolve, reject) => replies.push({ ok: () => resolve(ok), fail: () => reject(new Error('offline')) }));
    },
    document: {
      addEventListener: (type, listener) => { ready = listener; },
      getElementById: el, querySelector: () => null, createElement: () => ({})
    },
    bootstrap: { Modal: Object.assign(function () { this.show = () => {}; }, { getInstance: () => ({ hide() { hides++; el('receiptModal').listeners['hidden.bs.modal'](); } }) }) },
    SES: {
      toast: { error: message => errors.push(message), success() {}, warning() {}, info() {} },
      i18n: { t: (key, args) => (Array.isArray(args) ? key + ':' + args[0] : key) },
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
  const pick = file => {
    el('receipt-file').files = [file];
    el('receipt-file').value = 'C:\\fakepath\\' + file.name;
    el('receipt-file').listeners.change();
  };
  return { sandbox, el, errors, sent, replies, shoot, pick, hides: () => hides };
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
  const name = target => target.el('receipt-photo-name');
  phone.shoot(photo('first.jpg'));
  assert(!name(phone).classes.has('d-none'));
  assert.strictEqual(name(phone).textContent, 'my.expense.receipt.photoSelected:first.jpg');
  phone.el('receipt-camera-btn').listeners.click();
  assert.strictEqual(phone.el('receipt-camera').value, '', '同じ名前の撮り直しでも change が起きるよう空に戻す');
  phone.shoot(photo('second.jpg'));
  phone.shoot(null); // 撮らずに戻っても選択は残る
  phone.sandbox.uploadReceipt();
  // 送信中は選び直せない。終わると戻る。
  const controls = ['receipt-upload-btn', 'receipt-camera-btn', 'receipt-file'];
  assert(controls.every(id => phone.el(id).disabled) && !phone.el('receipt-progress').classes.has('d-none'));
  await flush();
  assert(controls.every(id => !phone.el(id).disabled) && phone.el('receipt-progress').classes.has('d-none'));
  assert.strictEqual(phone.hides(), 1);
  assert.strictEqual(phone.sent.length, 1);
  assert.strictEqual(phone.sent[0].url, '/api/my/expenses/7/receipt');
  assert.strictEqual(phone.sent[0].file.name, 'second.jpg');
  assert.deepStrictEqual(phone.errors, []);

  // 送るのは最後に選んだ1つだけ。窓を閉じると写真も消え、次の経費へ持ち越さない。
  const last = screen({ capture: true });
  last.shoot(photo('photo.jpg'));
  last.pick(photo('b.pdf', MB, 'application/pdf'));
  assert(name(last).classes.has('d-none'));
  last.sandbox.uploadReceipt();
  await flush();
  last.shoot(photo('photo2.jpg'));
  assert.strictEqual(last.el('receipt-file').files.length, 0);
  last.sandbox.uploadReceipt();
  await flush();
  assert.deepStrictEqual(last.sent.map(s => s.file.name), ['b.pdf', 'photo2.jpg']);
  last.el('receiptModal').listeners['hidden.bs.modal']();
  last.sandbox.uploadReceipt();
  assert.strictEqual(last.sent.length, 2);
  assert.deepStrictEqual(last.errors, ['my.expense.receipt.selectFile']);

  // 10MB ちょうどは通す。超えた写真と許可しない形式は撮った時点で理由を出し、前の選択も消して取り違えを防ぐ。
  const limit = screen({ capture: true });
  limit.shoot(photo('limit.jpg', 10 * MB));
  assert.deepStrictEqual(limit.errors, []);
  limit.shoot(photo('big.jpg', 10 * MB + 1));
  assert(name(limit).classes.has('d-none'));
  limit.sandbox.uploadReceipt();
  limit.pick(photo('b.pdf', MB, 'application/pdf'));
  limit.shoot(photo('shot.heic', MB, 'image/heic'));
  limit.sandbox.uploadReceipt();
  // ファイルの欄から選んだ時の検査も今までどおり。
  limit.pick(photo('big.pdf', 10 * MB + 1, 'application/pdf'));
  limit.sandbox.uploadReceipt();
  assert.deepStrictEqual(limit.errors, [
    'my.expense.receipt.photoTooLarge', 'my.expense.receipt.selectFile',
    'my.expense.receipt.invalidType', 'my.expense.receipt.selectFile', 'my.expense.receipt.tooLarge'
  ]);
  assert.strictEqual(limit.sent.length, 0);

  // 送信中に窓を閉じて別の添付を始めた時、先の送信が成功しても失敗しても、今の窓と写真と送信中の表示は変わらない。
  for (const reply of ['ok', 'fail']) {
    const again = screen({ capture: true, hold: true });
    again.sandbox.openReceiptModal('1');
    again.shoot(photo('one.jpg'));
    again.sandbox.uploadReceipt();
    again.el('receiptModal').listeners['hidden.bs.modal']();
    again.sandbox.openReceiptModal('2');
    again.shoot(photo('two.jpg'));
    again.sandbox.uploadReceipt();
    again.replies[0][reply]();
    await flush();
    assert.strictEqual(again.hides(), 0, '先の送信で今の窓を閉じない');
    assert(!name(again).classes.has('d-none'));
    assert(controls.every(id => again.el(id).disabled), '今の送信は続いている');
    assert.deepStrictEqual(again.errors, reply === 'fail' ? ['common.error'] : []);
    again.replies[1].fail();
    await flush();
    assert(controls.every(id => !again.el(id).disabled));
    // 失敗した写真は残るので、もう一度送れる。
    again.sandbox.uploadReceipt();
    again.replies[2].ok();
    await flush();
    assert.strictEqual(again.hides(), 1);
    assert.deepStrictEqual(again.sent.map(s => [s.url, s.file.name]), [
      ['/api/my/expenses/1/receipt', 'one.jpg'],
      ['/api/my/expenses/2/receipt', 'two.jpg'],
      ['/api/my/expenses/2/receipt', 'two.jpg']
    ]);
  }
}

main().then(() => console.log('OK'), error => { console.error(error); process.exit(1); });
