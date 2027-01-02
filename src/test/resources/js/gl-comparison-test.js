// #1574 freeeとの月次比較（PR #1586 review 15・16）:
// 対応なし科目・対応追加フォームで自社科目を選ばずに保存できてしまわないこと、
// 理由を1行保存しても他の行の未保存の入力が消えないことを、実物の
// gl-comparison.js を最小の jQuery 代替で動かして確認する。
const fs = require('fs');
const vm = require('vm');
const assert = require('assert');

const source = fs.readFileSync('src/main/resources/static/js/modules/gl-comparison.js', 'utf8');
const esc = s => String(s == null ? '' : s)
  .replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');

// ---- 最小の jQuery 代替（要素はセレクタごとに1つ） ----
const elements = {};
const delegated = {};
function element(selector) {
  if (!elements[selector]) {
    const el = {
      _val: '', _html: '', _text: '', handlers: {},
      val(v) { if (v === undefined) return el._val; el._val = v; return el; },
      html(v) { if (v === undefined) return el._html; el._html = v; return el; },
      text(v) { if (v === undefined) return el._text; el._text = v; return el; },
      empty() { el._html = ''; el._text = ''; return el; },
      removeClass() { return el; }, addClass() { return el; },
      toggleClass() { return el; }, prop() { return el; },
      is() { return false; },
      on(event, handler) { el.handlers[event] = handler; return el; }
    };
    elements[selector] = el;
  }
  return elements[selector];
}
const freeeNameInput = { value: '' };
let suggestOptions = null;
let entityChangeCallback = null;
const documentStub = {
  on(event, selector, handler) { delegated[event + ' ' + selector] = handler; },
  getElementById(id) { return id === 'cmpMapFreeeName' ? freeeNameInput : null; }
};
function $(arg) {
  if (typeof arg === 'function') { arg(); return undefined; }
  if (arg === documentStub) return documentStub;
  if (arg && arg.__jq) return arg.__jq;
  return element(arg);
}
$.Deferred = () => ({ resolve: () => ({ promise: () => chain(Promise.resolve()) }) });

function chain(promise) {
  return {
    then(onFulfilled, onRejected) { return chain(promise.then(onFulfilled, onRejected)); },
    fail(onRejected) { return chain(promise.catch(onRejected)); },
    always(onFinally) { return chain(promise.finally(onFinally)); }
  };
}

// ---- サーバーの応答（架空の数字） ----
const amounts = { opening: 0, debit: 100, credit: 0, closing: 100 };
function row(id, reasonCode, memo) {
  return {
    glAccountId: id, glAccountCode: String(id), glAccountName: '科目' + id,
    freeeAccountNames: [], local: amounts, freee: amounts, diff: amounts,
    hasDiff: true, reasonCode, memo, reasonEffective: true,
    localJournalPath: '/general-ledger/entries', freeeJournalPath: '/general-ledger/comparison'
  };
}
function journalLine(id, targetKey, matched) {
  return {
    id, targetKey, transactionDate: '2026-08-05', side: 'DEBIT',
    freeeAccountName: '普通預金', accountName: '普通預金', glAccountCode: '1120',
    amount: 100, summary: '摘要' + id, matched,
    reasonCode: null, memo: null, reasonEffective: true
  };
}
function view(rowA, rowB) {
  return {
    status: 'DIFF', unexplainedDiffCount: 2, canAgree: false, agreedAt: null,
    snapshotImported: true, snapshotSource: 'CSV',
    snapshotFetchedAt: '2026-09-01T00:00:00', upToDate: true, upToDateReasons: null,
    bothTypesImported: true,
    snapshotTypes: [
      { reportType: 'BS', source: 'CSV', fetchedAt: '2026-09-01T00:00:00', upToDate: true, carried: false, rowCount: 1 },
      { reportType: 'PL', source: 'API', fetchedAt: '2026-08-20T00:00:00', upToDate: true, carried: true, rowCount: 1 }
    ],
    unmappedAccounts: [{
      freeeAccountName: '未対応科目', freeeAccountItemId: 999, reportType: 'BS', freee: amounts
    }],
    rows: [rowA, rowB],
    journal: {
      imported: true, matchedCount: 1, fetchedAt: '2026-09-01T00:00:00',
      freeeOnly: [journalLine(555, 'stable-key-1', false)], localOnly: [],
      excludedOutOfMonthCount: 0, accountId: null, accountCode: null, accountName: null,
      accountLines: null
    }
  };
}
// accountId 絞り込みの GET だけ accountLines が入る
function withAccountLines(v) {
  const copy = JSON.parse(JSON.stringify(v));
  copy.journal.accountId = 101;
  copy.journal.accountCode = '101';
  copy.journal.accountName = '科目101';
  copy.journal.accountLines = [journalLine(556, 'stable-key-2', true), journalLine(555, 'stable-key-1', false)];
  return copy;
}
const initialView = () => view(row(101, null, null), row(102, null, null));
const savedView = () => view(row(101, 'DATE_BASIS', '保存するメモ'), row(102, null, null));

const apiCalls = [];
let currentView = initialView();
let conflictNext = false;
const GL = {
  esc, yen: v => String(v), canOpenMenu: () => true,
  currentMonth: () => '2026-08',
  notifyError: e => { if (!(e && e.status === 409)) throw e; },
  loadLegalEntities(selector, callback) { entityChangeCallback = callback; callback(1); return chain(Promise.resolve(1)); },
  api(path, options) {
    apiCalls.push({ path, options });
    if (path.startsWith('/api/general-ledger/accounts')) {
      return chain(Promise.resolve([
        { id: 11, code: '1110', name: '現金' }, { id: 22, code: '5110', name: '売上高' }]));
    }
    if (path.startsWith('/api/general-ledger/comparison/mappings') && (!options || !options.method)) {
      return chain(Promise.resolve([]));
    }
    if (path === '/api/general-ledger/comparison/reasons') {
      if (conflictNext) {
        conflictNext = false;
        // ほかの人が先に保存した後の画面
        currentView = view(row(101, 'LOCAL_BUG', 'ほかの人のメモ'), row(102, null, null));
        return chain(Promise.reject({ status: 409, message: 'changed' }));
      }
      currentView = savedView();
      return chain(Promise.resolve(currentView));
    }
    if (path === '/api/general-ledger/comparison/import-journal-csv') {
      const v = JSON.parse(JSON.stringify(currentView));
      v.journal.excludedOutOfMonthCount = 3;
      return chain(Promise.resolve(v));
    }
    if (path === '/api/general-ledger/comparison/import-trial-empty') {
      const v = JSON.parse(JSON.stringify(currentView));
      v.bothTypesImported = true;
      v.snapshotTypes = [
        v.snapshotTypes[0],
        {
          reportType: options.json.reportType, source: 'CSV',
          fetchedAt: '2026-09-02T00:00:00', upToDate: true, carried: false, rowCount: 0
        }
      ];
      currentView = v;
      return chain(Promise.resolve(v));
    }
    if (path.startsWith('/api/general-ledger/comparison?')) {
      return chain(Promise.resolve(
        path.includes('accountId=101') ? withAccountLines(currentView) : currentView));
    }
    return chain(Promise.resolve({}));
  }
};

const box = {
  console, $, GL, URLSearchParams, encodeURIComponent,
  FormData,
  SES: {
    autocomplete: {
      attach(input, options) { suggestOptions = options; }
    },
    i18n: {
      t: (key, ...args) => {
        let msg = typeof args[args.length - 1] === 'string' ? args.pop() : key;
        const params = Array.isArray(args[0]) ? args[0] : args;
        params.forEach((v, i) => { msg = msg.replace('{' + i + '}', v); });
        return msg;
      }
    }
  },
  document: documentStub,
  window: { location: { search: '?accountId=101' }, sessionStorage: { setItem() {}, getItem: () => null } }
};
box.window.SES = box.SES;
vm.createContext(box);
vm.runInContext(source, box);

const tick = () => new Promise(resolve => setTimeout(resolve, 0));
async function settle() { for (let i = 0; i < 10; i++) await tick(); }
const mappingPosts = () => apiCalls.filter(c =>
  c.path === '/api/general-ledger/comparison/mappings' && c.options && c.options.method === 'POST');

function fakeCell(targetKey, code, memo) {
  return {
    find(selector) {
      if (selector === '.cmp-save-reason') {
        return { data: k => ({ 'target-type': 'ACCOUNT', 'target-key': String(targetKey) })[k], attr: () => '' };
      }
      if (selector === '.cmp-reason-code') return { val: () => code };
      return { val: () => memo };
    }
  };
}

(async () => {
  await settle();

  // 15: 空の選択肢が先頭で選択済み（先頭の科目が選択済みにならない）
  const mapAccountHtml = element('#cmpMapAccount').html();
  assert(mapAccountHtml.startsWith('<option value="" selected>選択してください</option>'), mapAccountHtml);
  const unmappedHtml = element('#cmpUnmappedBody').html();
  assert(unmappedHtml.includes('<option value="" selected>選択してください</option>'
    + '<option value="11">1110 現金</option>'), unmappedHtml);

  // 15: 対応なし科目で選ばずに「対応を追加」を押しても保存しない
  const mapButton = { __jq: { data: () => '0' } };
  delegated['click .cmp-map-unmapped'].call(mapButton);
  await settle();
  assert.strictEqual(mappingPosts().length, 0, '未選択で対応が保存された');

  // 15: 対応追加フォームも未選択では保存しない
  element('#cmpMapAccount').val('');
  element('#cmpMapFreeeName').val('未対応科目');
  element('#cmpMappingForm').handlers.submit({ preventDefault() {} });
  await settle();
  assert.strictEqual(mappingPosts().length, 0, '未選択で対応が保存された（フォーム）');

  // 16: 他の行（102）の理由・メモと、対応なし科目の選択を入力中にする
  const draftInput = { __jq: { closest: () => fakeCell(102, 'TAX_CALC', '入力中のメモ') } };
  delegated['input change .cmp-reason-code, .cmp-reason-memo'].call(draftInput);
  const unmappedSelect = { __jq: { data: () => '0', val: () => '22' } };
  delegated['change .cmp-unmapped-account'].call(unmappedSelect);

  // 16: 1行（101）を保存して再描画しても、入力中の行と選択が残る
  const saveButton = {
    __jq: {
      closest: () => fakeCell(101, 'DATE_BASIS', '保存するメモ'),
      data: k => ({ 'target-type': 'ACCOUNT', 'target-key': '101' })[k],
      attr: () => ''
    }
  };
  delegated['click .cmp-save-reason'].call(saveButton);
  await settle();
  const bodyHtml = element('#cmpBody').html();
  assert(bodyHtml.includes('保存するメモ'), '保存した行のメモが表示されない: ' + bodyHtml);
  assert(bodyHtml.includes('入力中のメモ'), '他の行の未保存のメモが消えた: ' + bodyHtml);
  assert(bodyHtml.includes('<option value="TAX_CALC" selected>'),
    '他の行の未保存の理由が消えた: ' + bodyHtml);
  assert(element('#cmpUnmappedBody').html().includes('<option value="22" selected>'),
    '対応なし科目の選択が消えた');

  // #1866: ほかの人が先に保存していたら、入力中の値を残したまま保存済みの内容を見せ、次の保存で今の値を送る
  const viewBeforeConflict = currentView;
  delegated['input change .cmp-reason-code, .cmp-reason-memo'].call(
    { __jq: { closest: () => fakeCell(101, 'DATE_BASIS', '自分の新しいメモ') } });
  conflictNext = true;
  delegated['click .cmp-save-reason'].call(saveButton);
  await settle();
  const conflictHtml = element('#cmpBody').html();
  assert(conflictHtml.includes('自分の新しいメモ'), '入力中の値が消えた: ' + conflictHtml);
  assert(conflictHtml.includes('保存済みの内容（ほかの人が更新）') && conflictHtml.includes(' / ほかの人のメモ'),
    '保存済みの内容が見えない: ' + conflictHtml);
  assert(conflictHtml.includes('data-shown-code="LOCAL_BUG" data-shown-memo="ほかの人のメモ"'), conflictHtml);
  const savedButton = { __jq: Object.assign({}, saveButton.__jq,
    { attr: k => ({ 'data-shown-code': 'LOCAL_BUG', 'data-shown-memo': 'ほかの人のメモ' })[k] }) };
  delegated['click .cmp-save-reason'].call(savedButton);
  await settle();
  const lastSave = apiCalls.filter(c => c.path === '/api/general-ledger/comparison/reasons').pop().options.json;
  assert.strictEqual(lastSave.shownReasonCode, 'LOCAL_BUG');
  assert.strictEqual(lastSave.shownMemo, 'ほかの人のメモ');
  currentView = viewBeforeConflict;

  // 16: 月を変えたら前の月の入力を持ち越さず、戻れば残っている
  element('#cmpMonth').val('2026-09');
  element('#cmpReload').handlers.click();
  await settle();
  assert(!element('#cmpBody').html().includes('入力中のメモ'), '別の月に未保存の入力が持ち越された');
  element('#cmpMonth').val('2026-08');
  element('#cmpReload').handlers.click();
  await settle();
  assert(element('#cmpBody').html().includes('入力中のメモ'), '元の月に戻しても未保存の入力が無い');

  // 組A連携1: 理由の対象キーは行IDではなく安定キー（targetKey）
  assert(element('#cmpFreeeOnlyBody').html().includes('data-target-key="stable-key-1"'),
    'freee明細の理由キーが安定キーでない: ' + element('#cmpFreeeOnlyBody').html());

  // 組A連携2: accountId を読んで科目の freee 明細（対応済み含む）を出す
  assert(apiCalls.some(c => c.path.includes('/api/general-ledger/comparison?')
    && c.path.includes('accountId=101')), 'accountId 付きで取得していない');
  const accountLinesHtml = element('#cmpAccountLines').html();
  assert(accountLinesHtml.includes('この科目のfreee明細'), accountLinesHtml);
  assert(accountLinesHtml.includes('本システムと対応済み'), accountLinesHtml);
  assert(accountLinesHtml.includes('片方のみ'), accountLinesHtml);

  // 組A連携3: 区分ごとの取込日時と、引き継いだ区分の表示（両区分とも取込済みなら0件記録ボタンは出さない）
  const snapshotHtml = element('#cmpSnapshotInfo').html();
  assert(snapshotHtml.includes('BS: CSV / 2026-09-01 00:00:00'), snapshotHtml);
  assert(snapshotHtml.includes('PL: API / 2026-08-20 00:00:00'), snapshotHtml);
  assert(snapshotHtml.includes('引き継いだ区分です'), snapshotHtml);
  assert(!snapshotHtml.includes('cmp-record-empty'), '取込済みの区分に0件記録ボタンが出ている: ' + snapshotHtml);

  // 組A連携4: 対象月外で除外した件数を出す（絞り込み中の取り直し後も残る）
  const journalInput = { files: [{ name: 'journal.csv' }], value: 'journal.csv' };
  element('#cmpJournalCsv').handlers.change.call(journalInput);
  await settle();
  assert(element('#cmpJournalInfo').text().includes('対象月以外の行 3 件は取り込みませんでした'),
    element('#cmpJournalInfo').text());
  assert(element('#cmpAccountLines').html().includes('この科目のfreee明細'),
    '取込後に科目明細が消えた');

  // 組A連携3: 欠けた区分は未取込と出し、BS/PL揃うまで未完了の文言と「0件として記録」ボタンを出す
  currentView = JSON.parse(JSON.stringify(currentView));
  currentView.bothTypesImported = false;
  currentView.snapshotTypes = [currentView.snapshotTypes[0]];
  element('#cmpReload').handlers.click();
  await settle();
  const incompleteHtml = element('#cmpSnapshotInfo').html();
  assert(incompleteHtml.includes('PL: 未取込'), incompleteHtml);
  assert(incompleteHtml.includes('BSとPLの両方がそろうまで比較は未完了です'), incompleteHtml);
  assert(incompleteHtml.includes('data-report-type="PL"'), incompleteHtml);
  assert(!incompleteHtml.includes('data-report-type="BS"'), '取込済みのBSに0件記録ボタンが出ている: ' + incompleteHtml);

  // 「0件として記録」を押すと import-trial-empty を呼び、0件と表示される
  const emptyButton = { __jq: { data: k => (k === 'report-type' ? 'PL' : undefined) } };
  delegated['click .cmp-record-empty'].call(emptyButton);
  await settle();
  const emptyCalls = apiCalls.filter(c => c.path === '/api/general-ledger/comparison/import-trial-empty');
  assert.strictEqual(emptyCalls.length, 1);
  assert.strictEqual(emptyCalls[0].options.json.legalEntityId, 1);
  assert.strictEqual(emptyCalls[0].options.json.targetMonth, '2026-08');
  assert.strictEqual(emptyCalls[0].options.json.reportType, 'PL');
  const emptyHtml = element('#cmpSnapshotInfo').html();
  assert(emptyHtml.includes('PL: CSV / 2026-09-02 00:00:00 / 0件'), emptyHtml);

  // 集計途中のAPI取込（upToDate: false・0件）にも「0件として記録」ボタンは出さない
  currentView = JSON.parse(JSON.stringify(currentView));
  currentView.upToDate = false;
  currentView.bothTypesImported = true;
  currentView.snapshotTypes = [
    { reportType: 'BS', source: 'API', fetchedAt: '2026-09-03T00:00:00', upToDate: false, carried: false, rowCount: 0 },
    { reportType: 'PL', source: 'API', fetchedAt: '2026-09-03T00:00:00', upToDate: false, carried: false, rowCount: 0 }
  ];
  element('#cmpReload').handlers.click();
  await settle();
  const staleHtml = element('#cmpSnapshotInfo').html();
  assert(staleHtml.includes('集計途中'), staleHtml);
  assert(!staleHtml.includes('cmp-record-empty'), '集計途中の区分に0件記録ボタンが出ている: ' + staleHtml);

  // #1746: 候補を選ぶとhidden IDが入り、名前を書き換えるとIDが消える
  assert(suggestOptions, 'freee科目名の候補が付けられていない');
  assert(suggestOptions.items.some(item => item.id === 999 && item.value === '未対応科目'),
    '候補に未対応科目が無い: ' + JSON.stringify(suggestOptions.items));
  suggestOptions.onSelect({ id: 999, value: '未対応科目' });
  assert.strictEqual(String(element('#cmpMapFreeeId').val()), '999', '候補選択でhidden IDが入らない');
  assert.strictEqual(freeeNameInput.value, '未対応科目');
  element('#cmpMapFreeeName').val('未対応科目');
  element('#cmpMapFreeeName').handlers.input.call({ __jq: { val: () => '未対応科目' } });
  assert.strictEqual(String(element('#cmpMapFreeeId').val()), '999', '同じ名前のままなのにIDが消えた');
  element('#cmpMapFreeeName').val('書き換えた科目');
  freeeNameInput.value = '書き換えた科目';
  element('#cmpMapFreeeName').handlers.input.call({ __jq: { val: () => '書き換えた科目' } });
  assert.strictEqual(element('#cmpMapFreeeId').val(), '', '名前を書き換えても古いIDが残る');

  // 法人を変えたら科目名とhidden IDの両方を空にする
  suggestOptions.onSelect({ id: 999, value: '未対応科目' });
  element('#cmpMapFreeeName').val('未対応科目');
  entityChangeCallback(2);
  await settle();
  assert.strictEqual(element('#cmpMapFreeeName').val(), '', '法人切替で科目名が残る');
  assert.strictEqual(element('#cmpMapFreeeId').val(), '', '法人切替でhidden IDが残る');

  // 15: 選択すれば保存できる
  element('#cmpMapAccount').val('22');
  element('#cmpMapFreeeName').val('未対応科目');
  element('#cmpMappingForm').handlers.submit({ preventDefault() {} });
  await settle();
  assert.strictEqual(mappingPosts().length, 1);
  assert.strictEqual(mappingPosts()[0].options.json.glAccountId, 22);

  console.log('gl-comparison-test: OK');
})().catch(e => { console.error(e); process.exit(1); });
