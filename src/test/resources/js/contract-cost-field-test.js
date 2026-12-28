// PR #663 review: 契約編集の原価欄は応答の原価の有無ではなく権限（canViewCost）で出し分ける。
// 権限があっても原価が未登録（null）の契約で欄が隠れると、サーバの必須（400）に応えられない。
const fs = require('fs');
const vm = require('vm');
const assert = require('assert');

function makeSandbox(detail) {
  const elements = {};
  const element = selector => {
    if (!elements[selector]) {
      const el = {
        selector, value: '', props: {}, visible: null, length: 0,
        0: { reset() {} },
        val(v) { if (v === undefined) return this.value; this.value = v; return this; },
        prop(name, v) { this.props[name] = v; return this; },
        toggle(show) { this.visible = show; return this; },
        show() { this.visible = true; return this; },
        hide() { this.visible = false; return this; },
        is() { return false; },
        find() { return { length: 0, remove() {} }; },
        on() { return this; },
        empty() { return this; },
        append() { return this; },
        html() { return this; },
        text() { return this; },
        attr() { return this; },
        addClass() { return this; },
        removeClass() { return this; },
        remove() { return this; }
      };
      elements[selector] = el;
    }
    return elements[selector];
  };
  const documentStub = { getElementById: id => ({ id }) };
  const $ = arg => (arg === documentStub ? { ready() {}, on() {} } : element(String(arg)));
  $.get = url => {
    const promise = Promise.resolve(url.startsWith('/api/contracts/')
      ? { code: 200, data: detail }
      : { code: 200, data: [] });
    promise.done = fn => { promise.then(fn); return promise; };
    return promise;
  };
  $.ajax = () => {};
  const sandbox = {
    console, $, document: documentStub, URLSearchParams,
    window: { location: { search: '' } },
    bootstrap: { Modal: { getInstance: () => ({ hide() {} }), getOrCreateInstance: () => ({ show() {} }) } },
    Toast: { success() {}, error() {} },
    SES: {
      escapeHtml: s => String(s),
      i18n: { t: k => k },
      util: { consumeNewActionParam: () => false }
    }
  };
  vm.createContext(sandbox);
  vm.runInContext(fs.readFileSync('src/main/resources/static/js/modules/contract.js', 'utf8'), sandbox);
  return { sandbox, element };
}

async function openEdit(detail) {
  const { sandbox, element } = makeSandbox(detail);
  sandbox.openEditContract(detail.id);
  // openEditContract は Promise を返さないため、選択肢と詳細の解決を待つ。
  for (let i = 0; i < 5; i++) await new Promise(resolve => setImmediate(resolve));
  return element;
}

async function main() {
  const base = { id: 10, version: 1, sellingPrice: 800000 };

  // 権限あり・原価未登録: 欄を出し、必須にする（入力して保存できる）。
  let element = await openEdit({ ...base, canViewCost: true });
  assert.strictEqual(element('#cont-costPrice-wrap').visible, true, '権限あり・原価nullで欄が出る');
  assert.strictEqual(element('#cont-costPrice').props.required, true);
  assert.strictEqual(element('#cont-costPrice').value, '');

  // 権限あり・原価あり: 従来どおり値入りで出す。
  element = await openEdit({ ...base, canViewCost: true, costPrice: 600000 });
  assert.strictEqual(element('#cont-costPrice-wrap').visible, true);
  assert.strictEqual(element('#cont-costPrice').props.required, true);
  assert.strictEqual(element('#cont-costPrice').value, 600000);

  // 権限なし: 欄を出さず、必須にもしない（送らなければサーバが旧値を保つ）。
  element = await openEdit({ ...base, canViewCost: false });
  assert.strictEqual(element('#cont-costPrice-wrap').visible, false, '権限なしで欄が隠れる');
  assert.strictEqual(element('#cont-costPrice').props.required, false);

  // 権限が応答に無い場合は安全側（欄を出さない）。
  element = await openEdit({ ...base, costPrice: 600000 });
  assert.strictEqual(element('#cont-costPrice-wrap').visible, false);
  assert.strictEqual(element('#cont-costPrice').props.required, false);

  console.log('contract cost field: OK');
}

main().catch(err => { console.error(err); process.exit(1); });
