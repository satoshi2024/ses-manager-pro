// #359: 顧客ヘルスの顧客名検索欄で Enter を押すと検索され、
// IME変換確定の Enter では検索されないことを実物のJSで確かめる。
const fs = require('fs');
const vm = require('vm');
const assert = require('assert');

const handlers = {};
const ajaxCalls = [];
function element(selector) {
  return {
    on: (event, fn) => { handlers[selector + ':' + event] = fn; },
    val: () => '',
    html: () => {},
    text: () => {},
    prop: () => {},
    addClass: () => {},
    removeClass: () => {},
    modal: () => {},
    find: () => ({ text: () => '', length: 0 }),
    append: () => {},
    empty: function () { return this; },
  };
}
const documentStub = {};
function $(arg) {
  if (arg === documentStub) return { ready: (fn) => fn() };
  return element(arg);
}
$.ajax = (opts) => { if (opts.url === '/api/customer-success/health') ajaxCalls.push(opts); };
const sandbox = {
  console,
  window: {},
  document: documentStub,
  jQuery: $,
  $,
  SES: { i18n: { t: (key) => key } },
};
sandbox.window = sandbox;
vm.createContext(sandbox);
vm.runInContext(fs.readFileSync('src/main/resources/static/js/modules/customer-health.js', 'utf8'), sandbox);

// 初期表示で1回検索する。
assert.strictEqual(ajaxCalls.length, 1);
assert.strictEqual(ajaxCalls[0].url, '/api/customer-success/health');

const keydown = handlers['#healthKeyword:keydown'];
assert(keydown, '検索欄の keydown ハンドラが登録されていない');

let prevented = 0;
keydown({ key: 'Enter', isComposing: false, keyCode: 13, preventDefault: () => { prevented++; } });
assert.strictEqual(ajaxCalls.length, 2, 'Enterで検索されること');
assert.strictEqual(prevented, 1);

// IME変換確定の Enter・他のキーでは検索しない。
keydown({ key: 'Enter', isComposing: true, keyCode: 13, preventDefault: () => { prevented++; } });
keydown({ key: 'Enter', isComposing: false, keyCode: 229, preventDefault: () => { prevented++; } });
keydown({ key: 'a', isComposing: false, keyCode: 65, preventDefault: () => { prevented++; } });
assert.strictEqual(ajaxCalls.length, 2);
assert.strictEqual(prevented, 1);
console.log('ok');
