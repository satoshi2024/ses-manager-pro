// PR #1684 第2回review低2: 科目を無効にすると、その科目を使う固定資産・前払費用・
// 仕訳下書きを編集できない問題。編集中の現在値は無効でも「（無効）」付きで残し、
// 新規作成・テンプレート適用・候補には無効科目を出さないことを実物の画面JSで確認する。
const fs = require('fs');
const vm = require('vm');
const assert = require('assert');

const esc = s => String(s == null ? '' : s)
  .replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');
const tick = async () => { for (let i = 0; i < 8; i++) await new Promise(r => setImmediate(r)); };

function augment(promise) {
  return {
    then(onFulfilled, onRejected) { return augment(promise.then(onFulfilled, onRejected)); },
    fail(onRejected) { return augment(promise.catch(onRejected)); },
    done(fn) { promise.then(vals => fn(...(Array.isArray(vals) ? vals : [vals]))); return this; }
  };
}

function makeSandbox(api) {
  const elements = {};
  const delegated = {};
  const attaches = [];

  function makeElement(selector) {
    const el = {
      _val: '', _html: '', _text: '', handlers: {}, props: {}, attrs: {},
      options: new Map(), children: {}, rows: [], length: 1,
      val(v) {
        if (v === undefined) return el._val;
        // 実ブラウザの select と同じく、選択肢に無い値は空（null）になる
        el._val = (el.options.size > 0 && !el.options.has(String(v))) ? null : v;
        return el;
      },
      html(v) { if (v === undefined) return el._html; el._html = v; return el; },
      text(v) { if (v === undefined) return el._text; el._text = v; return el; },
      empty() { el._html = ''; el.options.clear(); el.rows = []; return el; },
      append(v) {
        if (typeof v === 'string') {
          el._html += v;
          for (const m of v.matchAll(/<option value="([^"]*)"[^>]*>([^<]*)<\/option>/g)) {
            el.options.set(m[1], m[2]);
          }
          parseRowCells(el, v);
        } else if (v && typeof v === 'object') {
          el.rows.push(v);
        }
        return el;
      },
      prop(name, v) {
        if (selector.includes(',')) {
          selector.split(',').forEach(s => element(s.trim()).prop(name, v));
          return el;
        }
        if (v === undefined) return el.props[name];
        el.props[name] = v;
        return el;
      },
      is(q) { return q === ':checked' ? !!el.props.checked : false; },
      attr(name, v) {
        if (v === undefined) return el.attrs[name];
        el.attrs[name] = v;
        return el;
      },
      removeClass() { return el; }, addClass() { return el; }, toggleClass() { return el; },
      show() { return el; }, hide() { return el; }, toggle() { return el; }, remove() { return el; },
      find(sel) {
        if (!el.children[sel]) el.children[sel] = makeElement(selector + ' ' + sel);
        return el.children[sel];
      },
      each(fn) {
        const rows = selector === '#enLinesBody tr' ? element('#enLinesBody').rows : el.rows;
        rows.forEach((row, i) => fn.call(row, i, row));
        return el;
      },
      data() { return undefined; },
      closest() { return el; },
      on(event, selectorOrHandler, maybeHandler) {
        el.handlers[event] = maybeHandler || selectorOrHandler;
        return el;
      }
    };
    el[0] = el;
    return el;
  }

  // 仕訳明細行（$('<tr>') へ td のHTMLを append する作り）から入力欄の初期値を拾う
  function parseRowCells(row, html) {
    const inputClasses = ['ln-acct-input', 'ln-acct-id', 'ln-amount', 'ln-tax-amt',
      'ln-reg-no', 'ln-qty', 'ln-unit-price', 'ln-desc'];
    inputClasses.forEach(cls => {
      const m = html.match(new RegExp('class="[^"]*' + cls + '[^"]*"[^>]*?value="([^"]*)"'));
      if (m) row.find('.' + cls)._val = m[1];
    });
    ['ln-side', 'ln-tax', 'ln-bank-account', 'ln-inv-reg'].forEach(cls => {
      if (!html.includes(cls)) return;
      const child = row.find('.' + cls);
      let selected = null;
      for (const m of html.matchAll(/<option value="([^"]*)"([^>]*)>/g)) {
        child.options.set(m[1], '');
        if (m[2].includes('selected')) selected = m[1];
      }
      child._val = selected != null ? selected : (child.options.keys().next().value || '');
    });
  }

  function element(selector) {
    if (!elements[selector]) elements[selector] = makeElement(selector);
    return elements[selector];
  }

  const documentStub = { getElementById: () => ({}) };
  function $(arg) {
    if (typeof arg === 'function') { arg(); return undefined; }
    if (arg === documentStub) {
      return { on(event, selector, handler) { delegated[event + ' ' + selector] = handler; } };
    }
    if (typeof arg === 'string' && arg.startsWith('<')) return makeElement('created');
    if (typeof arg === 'string') return element(arg);
    return arg;
  }
  $.Deferred = () => {
    let resolve;
    const p = augment(new Promise(r => { resolve = r; }));
    return { resolve: v => resolve(v), promise: () => p };
  };
  $.when = (...ps) => augment(Promise.all(ps));

  function Modal() {}
  Modal.prototype.show = function () {};
  Modal.prototype.hide = function () {};
  Modal.getInstance = () => ({ hide() {} });
  Modal.getOrCreateInstance = () => ({ show() {}, hide() {} });

  const messages = { 'gl.account.disabled': '無効' };
  const sandbox = {
    console, URLSearchParams, Promise, Number, String, JSON, FormData: class { append() {} },
    window: { location: { search: '' }, sessionStorage: { setItem() {}, getItem: () => null } },
    document: documentStub,
    bootstrap: { Modal },
    Swal: { fire: () => Promise.resolve({ isConfirmed: false }) },
    SES: {
      i18n: {
        t(key, args, fallback) {
          const tpl = messages[key] || (Array.isArray(args) ? (fallback || key) : (args || key));
          return Array.isArray(args)
            ? String(tpl).replace(/\{(\d+)\}/g, (m, i) => args[Number(i)])
            : tpl;
        }
      },
      autocomplete: { attach(el, opts) { attaches.push({ el, opts }); } }
    },
    GL: {
      esc,
      yen: v => String(v == null ? 0 : v),
      today: () => '2026-12-31',
      currentMonth: () => '2026-12',
      entryBadges: () => '',
      label: (group, value) => value,
      periodLabel: p => p.name,
      noPeriodOption: () => '',
      taxCodeLabel: (codes, code) => code,
      canOpenMenu: () => false,
      entryLink: (id, label) => esc(label),
      notifyError() {}, notifyOk() {}, notifyWarn() {},
      newRequestKey: () => 'key',
      loadLegalEntities: () => augment(Promise.resolve(1)),
      api: (url, opts) => augment(Promise.resolve(api(url, opts || {})))
    },
    $,
    jQuery: $
  };
  sandbox.window.SES = sandbox.SES;
  return { sandbox, element, delegated, attaches };
}

function run(sandbox, path) {
  vm.createContext(sandbox);
  vm.runInContext(fs.readFileSync(path, 'utf8'), sandbox, { filename: path });
}

const acct = (id, code, name, category, enabled) => ({ id, code, name, category, enabled });
const accountsFor = (all, url) => url.includes('includeDisabled=true')
  ? all : all.filter(a => a.enabled !== 0);

async function fixedAssets() {
  const all = [
    acct(11, '1210', '工具器具備品', 'ASSET', 1),
    acct(19, '1219', '減価償却累計額', 'ASSET', 0),
    acct(13, '1290', '旧資産科目', 'ASSET', 0),
    acct(14, '6250', '減価償却費', 'EXPENSE', 1),
    acct(15, '6290', '旧費用科目', 'EXPENSE', 0),
    acct(16, '1140', '前払費用', 'ASSET', 1),
    acct(17, '1190', '旧前払科目', 'ASSET', 0),
    acct(18, '6230', '保険料', 'EXPENSE', 1),
    acct(20, '6291', '旧保険科目', 'EXPENSE', 0),
    acct(21, '1120', '普通預金', 'ASSET', 1)
  ];
  const asset = {
    id: 1, version: 3, assetCode: 'FA-001', name: '旧PC', assetKind: 'TANGIBLE',
    assetCategory: 'TOOLS_EQUIPMENT', acquisitionDate: '2025-04-01', inServiceDate: '2025-04-01',
    acquisitionCost: 100000, accumulatedDepreciation: 0, currentBookValue: 100000,
    depreciationTreatment: 'NORMAL', depreciationMethod: 'DECLINING_BALANCE_200',
    usefulLifeYears: 4, deferredAmortYears: 5, postingMode: 'INDIRECT',
    accountId: 13, accumDeprAccountId: 19, expenseAccountId: 15,
    location: '', mAssetId: null, note: '', status: 'ACTIVE', hasPostedDepreciation: false
  };
  // #1888: 以前に保存された繰延資産には、画面の既定の耐用年数4が残っている
  const deferredAsset = Object.assign({}, asset, {
    id: 5, assetCode: 'FA-005', name: '創立費', assetKind: 'DEFERRED', assetCategory: 'FOUNDING_COST',
    depreciationTreatment: 'DEFERRED_ARBITRARY', depreciationMethod: 'ARBITRARY', usefulLifeYears: 4, deferredAmortYears: 5
  });
  const deferral = {
    id: 2, version: 1, name: '保険', prepaidAccountId: 17, expenseAccountId: 20,
    totalAmount: 120000, remainingBalance: 120000, paymentDate: '2026-04-01',
    startMonth: '2026-04', endMonth: '2027-03', contractGroupKey: '',
    shortTermExpenseFlag: 0, note: '', status: 'ACTIVE', lines: []
  };
  const saves = [];
  const api = (url, opts) => {
    if (opts.json) { saves.push({ url, body: opts.json }); return {}; }
    if (url.includes('/periods?')) return [{ id: 1, name: '第1期', startDate: '2026-04-01', endDate: '2027-03-31' }];
    if (url.includes('/accounts?')) return accountsFor(all, url);
    if (url.includes('/m-assets')) return [];
    if (url.includes('/deferrals?')) return [deferral];
    if (url.includes('/fixed-assets?')) return [asset, deferredAsset];
    if (url.includes('/depreciation/history')) return [];
    if (url.includes('/reconcile')) return { allMatched: true, totalLedgerBookValue: 0, totalGlBalance: 0, rows: [] };
    if (url.includes('/beppyo16-summary')) {
      return { periodName: '第1期', periodMonths: 12, smePeriodCap: 0, smeUsedInPeriod: 0, smeRemainingCap: 0, groups: [] };
    }
    return {};
  };
  const { sandbox, element, delegated } = makeSandbox(api);
  run(sandbox, 'src/main/resources/static/js/modules/gl-fixed-assets.js');
  await tick();

  // 初期表示（新規作成の選択肢）に無効科目は出ない
  assert.ok(element('#faAccountId').options.has('11'));
  assert.ok(!element('#faAccountId').options.has('13'), '無効な資産科目を新規の選択肢に出さない');
  assert.ok(!element('#faAccumAccountId').options.has('19'), '無効な累計額科目を新規の選択肢に出さない');
  assert.ok(!element('#faExpenseAccountId').options.has('15'), '無効な費用科目を新規の選択肢に出さない');
  assert.ok(!element('#defPrepaidAcct').options.has('17'));
  assert.ok(!element('#defExpenseAcct').options.has('20'));
  assert.ok(!element('#dispRecvAccountId').options.has('13'), '除却の入金科目にも無効科目を出さない');

  // 編集: 現在値の3科目が無効でも選択され、「（無効）」が付く
  delegated['click .btn-edit-fa'].call({ data: () => '1' });
  assert.strictEqual(element('#faAccountId').val(), '13', '資産科目の現在値を保持する');
  assert.strictEqual(element('#faAccumAccountId').val(), '19', '累計額科目の現在値を保持する');
  assert.strictEqual(element('#faExpenseAccountId').val(), '15', '費用科目の現在値を保持する');
  assert.ok(element('#faAccountId').options.get('13').includes('（無効）'));
  assert.ok(element('#faAccumAccountId').options.get('19').includes('（無効）'));
  assert.ok(element('#faExpenseAccountId').options.get('15').includes('（無効）'));

  // そのまま保存しても3科目とも送られる（0 / null にならない）
  element('#btnSaveFixedAsset').handlers.click();
  await tick();
  const assetSave = saves.find(s => s.url.endsWith('/fixed-assets/1'));
  assert.ok(assetSave, '固定資産の更新が送られる');
  assert.strictEqual(assetSave.body.accountId, 13);
  assert.strictEqual(assetSave.body.accumDeprAccountId, 19, '累計額科目の設定が消えない');
  assert.strictEqual(assetSave.body.expenseAccountId, 15);

  // 新規作成へ切り替えると無効科目の選択肢が残らず、既定科目も有効なものだけ選ぶ
  element('#btnNewFixedAsset').handlers.click();
  assert.ok(!element('#faAccountId').options.has('13'), '新規へ切替で無効科目が残らない');
  assert.ok(!element('#faAccumAccountId').options.has('19'));
  assert.ok(!element('#faExpenseAccountId').options.has('15'));
  assert.strictEqual(element('#faAccountId').val(), '11');
  assert.strictEqual(element('#faAccumAccountId').val(), '', '既定の累計額科目が無効なら自動選択しない');
  assert.strictEqual(element('#faExpenseAccountId').val(), '14');

  // #1888: 繰延を選ぶと耐用年数は空になり、有形へ戻すと既定値に戻る
  element('#faKind').val('DEFERRED');
  element('#faKind').handlers.change.call(element('#faKind'));
  assert.strictEqual(element('#faUsefulLife').val(), '');
  element('#faKind').val('TANGIBLE');
  element('#faKind').handlers.change.call(element('#faKind'));
  assert.strictEqual(element('#faUsefulLife').val(), '4');
  const source = fs.readFileSync('src/main/resources/static/js/modules/gl-fixed-assets.js', 'utf8');
  const body = source.slice(source.indexOf('function displayYears'), source.indexOf('function applyDefaultAccountsForKind'));
  const displayYears = new Function(body.replace(/\/\*\*[\s\S]*$/, '') + '; return displayYears;')();
  assert.strictEqual(displayYears(deferredAsset), 5, '繰延資産は繰延の償却年数を出す');
  assert.strictEqual(displayYears(asset), 4);

  // 前払費用の編集: 現在値を保持して保存できる
  delegated['click .btn-edit-def'].call({ data: () => '2' });
  assert.strictEqual(element('#defPrepaidAcct').val(), '17', '前払科目の現在値を保持する');
  assert.strictEqual(element('#defExpenseAcct').val(), '20', '費用科目の現在値を保持する');
  assert.ok(element('#defPrepaidAcct').options.get('17').includes('（無効）'));
  assert.ok(element('#defExpenseAcct').options.get('20').includes('（無効）'));
  element('#btnSaveDeferral').handlers.click();
  await tick();
  const defSave = saves.find(s => s.url.endsWith('/deferrals/2'));
  assert.ok(defSave, '前払費用の更新が送られる');
  assert.strictEqual(defSave.body.prepaidAccountId, 17);
  assert.strictEqual(defSave.body.expenseAccountId, 20);

  // 前払費用の新規へ切り替えると残留せず、既定は有効科目になる
  element('#btnNewDeferral').handlers.click();
  assert.ok(!element('#defPrepaidAcct').options.has('17'), '新規へ切替で無効科目が残らない');
  assert.ok(!element('#defExpenseAcct').options.has('20'));
  assert.strictEqual(element('#defPrepaidAcct').val(), '16');
  assert.strictEqual(element('#defExpenseAcct').val(), '18');
}

async function entries() {
  const all = [
    acct(11, '6150', '雑費', 'EXPENSE', 1),
    acct(13, '6290', '旧費用科目', 'EXPENSE', 0),
    acct(14, '4110', '売上高', 'REVENUE', 1)
  ];
  const draft = {
    id: 7, version: 1, transactionDate: '2026-12-01', entryType: 'NORMAL',
    summary: '下書き', priorMonthFlag: 0,
    lines: [
      { side: 'DEBIT', accountId: 13, amount: 1000, taxCode: null },
      { side: 'CREDIT', accountId: 14, amount: 1000, taxCode: null }
    ]
  };
  const saves = [];
  const api = (url, opts) => {
    if (opts.json) { saves.push({ url, body: opts.json }); return {}; }
    if (url.includes('/bank-statements/accounts')) return [];
    if (url.includes('/accounts?')) return accountsFor(all, url);
    if (url.includes('/tax-codes')) return [];
    if (url.includes('/templates')) {
      return [{ id: 5, name: 'tpl', defaultSummary: '', lines: [
        { side: 'DEBIT', accountCode: '6290', description: '' },
        { side: 'CREDIT', accountCode: '4110', description: '' }
      ] }];
    }
    if (url.endsWith('/drafts/7')) return draft;
    if (url.includes('/drafts?')) return [];
    if (url.includes('/books/journal')) return { items: [], total: 0, page: 1, size: 50 };
    if (url.includes('/closing/pending')) return [];
    return {};
  };
  const { sandbox, element, delegated, attaches } = makeSandbox(api);
  run(sandbox, 'src/main/resources/static/js/modules/gl-entries.js');
  await tick();

  // 下書き編集: 無効科目の明細が空欄にならず「（無効）」付きで出る
  delegated['click .btn-edit-draft'].call({ data: () => '7' });
  await tick();
  const rows = element('#enLinesBody').rows;
  assert.strictEqual(rows.length, 2);
  assert.strictEqual(rows[0].find('.ln-acct-input').val(), '6290 旧費用科目（無効）',
    '無効科目の現在値を表示する');
  assert.strictEqual(rows[0].find('.ln-acct-id').val(), '13');
  assert.strictEqual(rows[1].find('.ln-acct-input').val(), '4110 売上高');

  // 候補には無効科目を出さない
  const items = attaches[attaches.length - 1].opts.items;
  assert.ok(items.some(i => i.id === 11));
  assert.ok(!items.some(i => i.id === 13), '候補に無効科目を出さない');

  // 科目欄へ触れて現在値の表示に戻しても保持され、そのまま保存できる
  const input = rows[0].find('.ln-acct-input');
  input.val('629');
  input.handlers['input change blur'].call(input);
  assert.strictEqual(rows[0].find('.ln-acct-id').val(), '', '候補に無い文字では古いIDを残さない');
  input.val('6290 旧費用科目（無効）');
  input.handlers['input change blur'].call(input);
  assert.strictEqual(rows[0].find('.ln-acct-id').val(), 13, '現在値へ戻すと保持する');
  // 無効科目のコードだけを新規入力しても解決しない
  const creditInput = rows[1].find('.ln-acct-input');
  creditInput.val('6290');
  creditInput.handlers['input change blur'].call(creditInput);
  assert.strictEqual(rows[1].find('.ln-acct-id').val(), '', '無効科目を新規に選べない');
  creditInput.val('4110 売上高');
  creditInput.handlers['input change blur'].call(creditInput);
  assert.strictEqual(rows[1].find('.ln-acct-id').val(), 14);

  element('#btnSaveDraft').handlers.click();
  await tick();
  const save = saves.find(s => s.url.endsWith('/drafts/7'));
  assert.ok(save, '下書きの更新が送られる');
  assert.strictEqual(save.body.lines[0].accountId, 13, '無効科目の明細を保持して保存する');
  assert.strictEqual(save.body.lines[1].accountId, 14);

  // テンプレート適用（新規作成）では無効科目を持ち込まない
  element('#btnNewEntry').handlers.click();
  const tplSel = element('#enTemplateSelect');
  tplSel.val('5');
  tplSel.handlers.change.call(tplSel);
  const tplRows = element('#enLinesBody').rows;
  assert.strictEqual(tplRows.length, 2);
  assert.strictEqual(tplRows[0].find('.ln-acct-input').val(), '', 'テンプレートの無効科目は空欄で選び直させる');
  assert.strictEqual(tplRows[0].find('.ln-acct-id').val(), '');
  assert.strictEqual(tplRows[1].find('.ln-acct-input').val(), '4110 売上高');
}

(async () => {
  await fixedAssets();
  await entries();
  console.log('gl-disabled-account-current-value-test: OK');
})().catch(e => { console.error(e); process.exit(1); });
