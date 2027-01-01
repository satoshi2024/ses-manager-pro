// #1666 帳簿リセットで開始日・終了日が開いた時の値へ戻ること、
// #1667 関連リンクが内部IDでなく仕訳番号（期が違うときは期番号付き）で出ること、
// #1670 訂正画面の種別が保存される種別（決算整理はそのまま、それ以外は CORRECTION）で
//       表示され変更できないことを、実物の gl-books.js / gl-entries.js で確認する。
const fs = require('fs');
const vm = require('vm');
const assert = require('assert');

const esc = s => String(s == null ? '' : s)
  .replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');

function chain(promise) {
  return {
    then(onFulfilled, onRejected) { return chain(promise.then(onFulfilled, onRejected)); },
    fail(onRejected) { return chain(promise.catch(onRejected)); },
    always(onFinally) { return chain(promise.finally(onFinally)); }
  };
}
const tick = async () => { for (let i = 0; i < 5; i++) await new Promise(r => setImmediate(r)); };

function makeSandbox(detail) {
  const elements = {};
  const delegated = {};
  function element(selector) {
    if (!elements[selector]) {
      const el = {
        _val: '', _html: '', _text: '', handlers: {}, props: {}, options: new Set(),
        length: 1,
        val(v) { if (v === undefined) return el._val; el._val = v; return el; },
        html(v) { if (v === undefined) return el._html; el._html = v; return el; },
        text(v) { if (v === undefined) return el._text; el._text = v; return el; },
        empty() { el._html = ''; return el; },
        append(v) {
          if (typeof v === 'string') {
            el._html += v;
            const m = v.match(/<option value="([^"]+)"/);
            if (m) el.options.add(m[1]);
          }
          return el;
        },
        remove() { return el; },
        prop(name, v) { if (v === undefined) return el.props[name]; el.props[name] = v; return el; },
        is() { return false; },
        attr() { return el; },
        removeClass() { return el; }, addClass() { return el; }, toggleClass() { return el; },
        hasClass() { return false; },
        show() { return el; }, hide() { return el; },
        find() { return element(selector + ' *'); },
        each() { return el; },
        data() { return undefined; },
        on(event, handler) { el.handlers[event] = handler; return el; }
      };
      elements[selector] = el;
    }
    return elements[selector];
  }
  const documentStub = {
    getElementById() { return { classList: { contains: () => false } }; }
  };
  function $(arg) {
    if (typeof arg === 'function') { arg(); return undefined; }
    if (arg === documentStub) {
      return { on(event, selector, handler) { delegated[event + ' ' + selector] = handler; } };
    }
    if (arg && typeof arg.data === 'function') return arg;
    if (typeof arg === 'string' && arg.startsWith('<')) return element('created:' + arg);
    const opt = typeof arg === 'string' && arg.match(/^#enType option\[value="([^"]+)"\]$/);
    if (opt) {
      const enType = element('#enType');
      return {
        length: enType.options.has(opt[1]) ? 1 : 0,
        remove() { enType.options.delete(opt[1]); return this; }
      };
    }
    return element(arg);
  }
  $.Deferred = () => {
    const d = { resolve: () => d, promise: () => chain(Promise.resolve()) };
    return d;
  };
  $.when = () => chain(Promise.resolve());

  const sandbox = {
    console, URLSearchParams, Promise, Number, String, JSON,
    window: { location: { search: '' }, sessionStorage: { setItem() {}, getItem: () => null } },
    document: documentStub,
    bootstrap: { Modal: { getOrCreateInstance: () => ({ show() {}, hide() {} }) }, Tab: function () {} },
    SES: { i18n: { t: (key, def, fallback) => {
      const tpl = Array.isArray(def) ? (fallback || key) : def;
      return Array.isArray(def)
        ? String(tpl).replace(/\{(\d+)\}/g, (m, i) => def[Number(i)])
        : tpl;
    } } },
    GL: {
      esc,
      yen: v => String(v == null ? 0 : v),
      today: () => '2026-12-31',
      currentMonth: () => '2026-12',
      entryBadges: () => '',
      canOpenMenu: () => false,
      // main（#1657）の GL.label / GL.requireEntityId。表示名は値そのままで足りる。
      label: (group, value) => (value == null ? '' : String(value)),
      requireEntityId: entityId => !!entityId,
      // #1676: gl-common.js の GL.entryLink と同じ作法（開けないメニューでは番号の文字だけ）。
      entryLink: (id, label) => esc(label),
      notifyError() {}, notifyOk() {}, notifyWarn() {},
      newRequestKey: () => 'key',
      loadLegalEntities: () => chain(new Promise(() => {})),
      api: url => chain(Promise.resolve(
        url.includes('/entries/') ? detail : { items: [], rows: [], groups: [] }))
    },
    $,
    jQuery: $
  };
  sandbox.window.SES = sandbox.SES;
  return { sandbox, elements, delegated, element };
}

function run(sandbox, path) {
  vm.createContext(sandbox);
  vm.runInContext(fs.readFileSync(path, 'utf8'), sandbox, { filename: path });
}

async function booksReset() {
  const { sandbox, element } = makeSandbox(null);
  run(sandbox, 'src/main/resources/static/js/modules/gl-books.js');
  // 開いた時: 開始日=当月1日、終了日=今日
  assert.strictEqual(element('#bkFrom').val(), '2026-12-01');
  assert.strictEqual(element('#bkTo').val(), '2026-12-31');
  element('#bkFrom').val('2026-10-01');
  element('#bkTo').val('2026-10-01');
  element('#bkReset').handlers.click();
  assert.strictEqual(element('#bkFrom').val(), '2026-12-01', '#1666 開始日が戻る');
  assert.strictEqual(element('#bkTo').val(), '2026-12-31', '#1666 終了日が戻る');
}

async function entryDetailAndCorrect(entryType, expectedType) {
  const detail = {
    id: 39, entryNumber: 3, periodNumber: 2, transactionDate: '2026-10-01',
    entryType, summary: '取消', enteredAt: '2026-10-01T10:00:00',
    originalEntryId: 38, originalEntryNumber: 2, originalPeriodNumber: 1,
    reversalEntryId: 40, reversalEntryNumber: 4, reversalPeriodNumber: 2,
    linkedReversalEntryId: 41, linkedReversalEntryNumber: 5, linkedReversalPeriodNumber: 2,
    linkedCorrections: [{ id: 42, entryNumber: 6, periodNumber: 2 }],
    lines: [{ side: 'DEBIT', accountCode: '6150', accountName: '雑費', amount: 100 }],
    attachments: []
  };
  const { sandbox, element, delegated } = makeSandbox(detail);
  run(sandbox, 'src/main/resources/static/js/modules/gl-entries.js');
  const view = delegated['click .btn-view-entry'];
  assert.ok(view, '詳細を開くハンドラがある');
  view.call({ data: () => '39' }, { preventDefault() {} });
  await tick();
  const html = element('#glEntryDetailBody').html();
  assert.ok(html.includes('元仕訳 #2（第1期）'), '#1667 元仕訳は番号+期番号: ' + html);
  assert.ok(html.includes('取消仕訳 #4'), '#1667 取消仕訳は番号');
  assert.ok(html.includes('この仕訳の取消 #5'), '#1667 この仕訳の取消は番号');
  assert.ok(html.includes('訂正仕訳 #6'), '#1667 訂正仕訳は番号');
  assert.ok(!html.includes('#38') && !html.includes('#40') && !html.includes('#41') && !html.includes('#42'),
    '#1667 内部IDを表示しない');
  assert.ok(html.includes('data-id="38"'), '#1667 遷移用IDは残る');
  assert.ok(html.includes('関連リンク:'), '関連リンク見出しも言語切替に追随するkeyを使う');

  element('#btnOpenCorrect').handlers.click();
  assert.strictEqual(element('#enType').val(), expectedType,
    '#1670 訂正画面の種別は保存される種別');
  assert.strictEqual(element('#enType').prop('disabled'), true, '#1670 種別は変更できない');

  // 新規を開き直すと種別は選び直せる（CORRECTION の選択肢も残らない）
  element('#btnNewEntry').handlers.click();
  assert.strictEqual(element('#enType').val(), 'NORMAL');
  assert.strictEqual(element('#enType').prop('disabled'), false);
  assert.ok(!element('#enType').options.has('CORRECTION'), '#1670 新規に CORRECTION を残さない');
}

(async () => {
  await booksReset();
  await entryDetailAndCorrect('CLOSING_ADJ', 'CLOSING_ADJ');
  await entryDetailAndCorrect('NORMAL', 'CORRECTION');
  console.log('gl-books-entries-1666-1670-test: OK');
})().catch(e => { console.error(e); process.exit(1); });
