// #1742 派遣元事業所の登録・削除の後に、ほかのタブの事業所の選択肢を取り直すことと、
// 事業所が未選択のときに「集計する」が案内を出すことを、実ファイルを動かして確かめる。
const fs = require('fs');
const vm = require('vm');
const assert = require('assert');

let offices = [];
const requests = [];
const toasts = [];
const readyHandlers = [];
const panes = new Set(['dispatch-margin-pane', 'dispatch-report-pane', 'dispatch-ledger-pane']);

const elements = {};
function element(selector) {
  if (elements[selector]) return elements[selector];
  const isSelect = /-office$/.test(selector);
  const el = {
    length: 1, 0: { reset() {}, checkValidity: () => true, reportValidity() {} },
    _val: '', options: [], disabled: false,
    val(v) {
      if (!isSelect) { if (v === undefined) return this._val; this._val = v; return this; }
      // 実物の <select> と同じく、選択肢が無ければ null、値が選択肢に無ければ選べない。
      if (v === undefined) return this.options.length ? this._val : null;
      if (this.options.indexOf(String(v)) >= 0) this._val = String(v);
      return this;
    },
    empty() { this.options = []; this._val = ''; return this; },
    append(x) {
      if (isSelect) {
        const value = typeof x === 'string' ? /value="([^"]*)"/.exec(x)[1] : x._val;
        this.options.push(String(value));
        if (this.options.length === 1) this._val = String(value);
      }
      return this;
    },
    find(sel) {
      const self = this;
      return { remove() {
        assert.strictEqual(sel, 'option[value!=""]');
        self.options = self.options.filter(v => v === '');
        if (self.options.indexOf(self._val) < 0) self._val = self.options[0] || '';
      } };
    },
    prop(name, v) { if (v === undefined) return this[name]; this[name] = v; return this; },
    html() { return this; }, text() { return this; }, on() { return this; }, focus() { return this; }
  };
  return (elements[selector] = el);
}
function $(x) {
  if (x === '<option>') {
    return { _val: '', val(v) { this._val = v; return this; }, text() { return this; } };
  }
  if (typeof x !== 'string') return { ready(fn) { readyHandlers.push(fn); } };
  return element(x);
}
$.ajax = function (opts) {
  requests.push(opts.method + ' ' + opts.url);
  let res = { code: 200, data: [] };
  if (opts.url === '/api/dispatch-management/offices' && opts.method === 'GET') res.data = offices.slice();
  // 集計の描画はこのテストの対象ではないので、summary は返事を返さない。
  if (!/summary|classifications|snapshots/.test(opts.url) && opts.success) opts.success(res);
  const chain = { done() { return chain; }, fail() { return chain; }, always() { return chain; } };
  return chain;
};
const shown = {};
const sandbox = {
  $, console, Number, String, Date, Math, JSON, Promise, URLSearchParams,
  document: {
    getElementById(id) {
      if (id === 'dispatch-ledger-tab') {
        return { addEventListener(name, fn) { shown.ledger = fn; } };
      }
      return panes.has(id) ? { classList: { contains: () => false } } : null;
    },
    addEventListener(name, fn) { (shown.ready = shown.ready || []).push(fn); }
  },
  bootstrap: { Modal: function () { this.show = this.hide = function () {}; } },
  Toast: {
    success(m) { toasts.push('success:' + m); }, error(m) { toasts.push('error:' + m); },
    warning(m) { toasts.push('warning:' + m); }
  },
  Swal: { fire: () => ({ then(fn) { fn({ isConfirmed: true }); } }) },
  SES: { i18n: { t: k => k }, escapeHtml: s => String(s), once: (k, fn) => fn() }
};
sandbox.window = sandbox;
vm.createContext(sandbox);
const dir = 'src/main/resources/static/js/modules/';
['dispatch-management.js', 'dispatch-margin.js', 'dispatch-ledger.js', 'dispatch-report.js']
  .forEach(f => vm.runInContext(fs.readFileSync(dir + f, 'utf8'), sandbox, { filename: f }));
const run = code => vm.runInContext(code, sandbox);
const count = text => requests.filter(r => r.indexOf(text) >= 0).length;

element('#dl-filter-office').options = [''];
readyHandlers.concat(shown.ready || []).forEach(fn => fn());
element('#dm-fiscal-year').val(2025);
element('#dr-fiscal-year').val(2025);

// 1. 事業所が0件: 「集計する」は無反応にせず案内を出し、集計は呼ばない。
run('DispatchMargin.calculate()');
run('DispatchReport.load()');
assert.deepStrictEqual(toasts, [
  'warning:dispatchReport.validation.officeRequired',
  'warning:dispatchReport.validation.officeRequired']);
assert.strictEqual(count('summary'), 0);

// 2. 事業所を登録すると、読み直さなくても「情報提供」「事業報告」で選べる。台帳は開くまで読まない。
offices = [{ id: 1, name: 'A', version: 0 }];
run('saveDispatchOffice()');
assert.deepStrictEqual(element('#dm-office').options, ['1']);
assert.deepStrictEqual(element('#dr-office').options, ['1']);
assert.deepStrictEqual(element('#dl-filter-office').options, ['']);
assert.strictEqual(count('annual-report/summary?officeId=1'), 1, '初めて選べるようになったら集計する');
run('DispatchMargin.calculate()');
assert.strictEqual(count('margin/summary?officeId=1'), 1);

// 3. 台帳を開いた後の登録は台帳の絞り込みにも出る。選んでいた事業所は変えず、集計も読み直さない。
shown.ledger();
offices = [{ id: 2, name: 'B', version: 0 }, { id: 1, name: 'A', version: 1 }];
element('#dl-filter-office').val('1');
run('saveDispatchOffice()');
['#dm-office', '#dr-office'].forEach(s => {
  assert.deepStrictEqual(element(s).options, ['2', '1']);
  assert.strictEqual(element(s).val(), '1', s + ' の選択を保つ');
});
assert.deepStrictEqual(element('#dl-filter-office').options, ['', '2', '1']);
assert.strictEqual(element('#dl-filter-office').val(), '1');
assert.strictEqual(count('annual-report/summary'), 1, '入力中の内容を読み直しで消さない');

// 4. 選んでいた事業所を削除したら選択肢から消え、前の集計のまま確定できない。
offices = [{ id: 2, name: 'B', version: 0 }];
run('deleteDispatchOffice(1)');
assert.deepStrictEqual(element('#dm-office').options, ['2']);
assert.deepStrictEqual(element('#dr-office').options, ['2']);
assert.deepStrictEqual(element('#dl-filter-office').options, ['', '2']);
assert.strictEqual(element('#dm-confirm-btn').disabled, true);
assert.strictEqual(count('annual-report/summary?officeId=2'), 1);

// 5. タブが画面に無いときは何もしない。
panes.clear();
const before = requests.length;
run('DispatchMargin.refreshOffices(); DispatchReport.refreshOffices();');
assert.strictEqual(requests.length, before);
console.log('ok');
