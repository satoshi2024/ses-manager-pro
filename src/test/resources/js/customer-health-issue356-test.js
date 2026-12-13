// #356: 定例会(QBR)記録の顧客欄が顧客IDの数値入力ではなく顧客名の選択肢になり、
// 候補に無い現在値も黙って消えないことを実物のJSで確かめる。
const fs = require('fs');
const vm = require('vm');
const assert = require('assert');

const messages = {};
for (const line of fs.readFileSync('src/main/resources/messages.properties', 'utf8').split(/\r?\n/)) {
  const i = line.indexOf('=');
  if (i > 0 && !line.startsWith('#')) messages[line.slice(0, i)] = line.slice(i + 1);
}

const handlers = {};
const ajaxCalls = [];
let customerOptions = [
  { id: 353, name: '架空虹ヶ丘印刷株式会社' },
  { id: 354, name: '架空青葉商事株式会社' },
];
const elements = {};
function element(selector) {
  if (!elements[selector]) {
    const el = {
      _val: '',
      _html: '',
      _selectedText: '',
      on: (event, fn) => { handlers[selector + ':' + event] = fn; return el; },
      val: function (v) {
        if (v === undefined) return el._val;
        el._val = v;
        return el;
      },
      html: () => el,
      empty: () => { el._html = ''; return el; },
      append: (html) => { el._html += html; return el; },
      find: () => ({ text: () => el._selectedText, length: 0 }),
      text: () => el,
      prop: () => el,
      addClass: () => el,
      removeClass: () => el,
      modal: () => el,
    };
    elements[selector] = el;
  }
  return elements[selector];
}
const documentStub = {};
function $(arg) {
  if (arg === documentStub) return { ready: (fn) => fn() };
  return element(arg);
}
$.ajax = (opts) => {
  ajaxCalls.push(opts);
  if (opts.url === '/api/customers/options') {
    opts.success({ code: 200, data: customerOptions });
  }
};
const sandbox = {
  console,
  document: documentStub,
  jQuery: $,
  $,
  SES: { i18n: { t: (key) => messages[key] || key } },
};
sandbox.window = sandbox;
vm.createContext(sandbox);
vm.runInContext(fs.readFileSync('src/main/resources/static/js/modules/customer-health.js', 'utf8'), sandbox);

const select = elements['#qbrCustomerId'];
assert(select._html.includes('顧客を選択してください'), select._html);
assert(select._html.includes('<option value="353">架空虹ヶ丘印刷株式会社</option>'), select._html);
assert(select._html.includes('<option value="354">架空青葉商事株式会社</option>'), select._html);

// 選択中の顧客が候補から外れても、モーダル再表示で現在値を消さない。
select._val = '999';
select._selectedText = '範囲外になった顧客';
customerOptions = [{ id: 353, name: '架空虹ヶ丘印刷株式会社' }];
const showModal = handlers['#qbrModal:show.bs.modal'];
assert(showModal, 'モーダル表示ハンドラが登録されていない');
showModal();
assert(select._html.includes('<option value="999">範囲外になった顧客</option>'), select._html);
assert.strictEqual(String(select._val), '999');
console.log('ok');
