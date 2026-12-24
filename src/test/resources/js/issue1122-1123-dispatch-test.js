// #1122 台帳表の列潰れ / #1123 事業報告の成功通知 / #1117 事業年度の空欄。
// 実ブラウザの描画ではなく、生成HTML・送信有無・Toast呼び出しで固定する。
const fs = require('fs');
const vm = require('vm');
const assert = require('assert');

const messages = {
  'common.msg.networkError': '通信エラー',
  'dispatchReport.error.fiscalYearRange': '事業年度は2000年から2100年の間で入れてください',
  'dispatchReport.msg.draftSaved': '手入力・手修正を保存しました',
  'dispatchReport.msg.confirmed': '確定しました',
  'dispatchReport.msg.submissionRecorded': '提出済みを記録しました'
};

const elements = {};
function element(selector) {
  if (!elements[selector]) {
    elements[selector] = {
      selector, _html: '', _val: '', appended: '', focused: false,
      val(v) { if (v === undefined) return this._val; this._val = v; return this; },
      html(h) { if (h === undefined) return this._html; this._html = h; return this; },
      append(h) { this.appended += h; return this; },
      empty() { this.appended = ''; this._html = ''; return this; },
      prop() { return this; },
      focus() { this.focused = true; return this; }
    };
  }
  return elements[selector];
}
element('#dr-office')._val = '1';
element('#dr-fiscal-year')._val = '2025';

const summary = {
  dispatchOfficeId: 1, fiscalYear: 2025, draftVersion: 1, confirmable: true,
  officeName: '本社', periodStartDate: '2025-12-01', periodEndDate: '2026-11-30',
  june1AsOfDate: '2026-06-01', formYear: 2027, noResult: false,
  agreementAttachmentNote: '', missing: [], trainingShortfalls: [],
  manual: {}, adjustments: [], faces: [], relatedClient: {}, deadlines: []
};
const ledgerRow = {
  contractId: 9, workerName: '架空要員', contractNo: 'C-9',
  customerName: '株式会社架空派遣先ロングネーム', dispatchOfficeName: '架空本社事業所',
  employmentTermType: 'INDEFINITE', dispatchFrom: '2025-04-01', dispatchTo: '2026-03-31',
  ongoing: true, retentionDueDate: null, latestLedgerDeliveryId: 5,
  latestLedgerStoredAt: '2026-01-01 10:00:00', contentChangedAfterStored: false
};

const requests = [];
const toasts = { success: [], error: [] };
const sandbox = {
  console, URLSearchParams,
  document: { addEventListener() {}, getElementById: () => ({}) },
  SES: {
    // 二度押しの防止（common.js）は対象外なので、そのまま送る
    once: (key, send) => send(),
    i18n: { t: (key, fallback) => messages[key] || fallback || key },
    pagination: { render: (id, current, pages, onClick) => { sandbox.__pagination = { id, current, pages, onClick }; } },
    escapeHtml: v => String(v == null ? '' : v)
      .replaceAll('&', '&amp;').replaceAll('<', '&lt;').replaceAll('>', '&gt;')
      .replaceAll('"', '&quot;').replaceAll("'", '&#39;')
  },
  Toast: {
    success: msg => toasts.success.push(msg),
    error: msg => toasts.error.push(msg)
  },
  Swal: { fire: () => Promise.resolve({ isConfirmed: true }) },
  $: Object.assign(
    selector => typeof selector === 'object' ? { ready() {} }
      : selector === '.dr-adjustment-row'
        ? { each() {}, last: () => ({ get: () => ({}), find: () => ({ focus() {} }) }) }
        : element(selector),
    { ajax(opts) {
        requests.push(opts);
        if (opts.url.includes('/ledgers')) opts.success({ code: 200, data: { records: [ledgerRow], total: 21, current: 1, size: 20, pages: 2 } });
        else if (opts.url.includes('/classifications')) {
          opts.success({ code: 200, data: { unclassifiedContracts: [] } });
        } else if (opts.url.includes('/snapshots')) opts.success({ code: 200, data: [] });
        else if (opts.success) opts.success({ code: 200, data: summary });
        if (opts.complete) opts.complete();
      } })
};
vm.createContext(sandbox);
function loadModule(file, name) {
  sandbox[name] = vm.runInContext(
    fs.readFileSync('src/main/resources/static/js/modules/' + file, 'utf8')
      + '\n;' + name + ';',
    sandbox, { filename: file });
}
loadModule('dispatch-report.js', 'DispatchReport');
loadModule('dispatch-ledger.js', 'DispatchLedger');

function reset() {
  requests.length = 0;
  toasts.success.length = 0;
  toasts.error.length = 0;
  element('#dr-fiscal-year').focused = false;
}

(async function () {
  // #1117: 空欄・範囲外・小数は集計せず、知らせを出して入力欄へ戻す
  for (const bad of ['', ' ', '0', '1999', '2101', '2025.5']) {
    reset();
    element('#dr-fiscal-year')._val = bad;
    sandbox.DispatchReport.load();
    assert.strictEqual(requests.length, 0, 'no request for fiscalYear=' + JSON.stringify(bad));
    assert.deepStrictEqual(toasts.error,
      ['事業年度は2000年から2100年の間で入れてください'], 'notice for ' + JSON.stringify(bad));
    assert.ok(element('#dr-fiscal-year').focused, 'focus returns to fiscal year');
  }
  // #1117: 事業所未選択でも空欄の知らせは握り潰されない
  reset();
  element('#dr-office')._val = '';
  element('#dr-fiscal-year')._val = '';
  sandbox.DispatchReport.load();
  assert.strictEqual(requests.length, 0);
  assert.strictEqual(toasts.error.length, 1, 'notice even without office');
  element('#dr-office')._val = '1';

  // 正常な事業年度は従来どおり集計する
  reset();
  element('#dr-fiscal-year')._val = '2025';
  sandbox.DispatchReport.load();
  assert.ok(requests.some(r => r.url.includes('/summary') && r.url.includes('fiscalYear=2025')),
    'summary requested for 2025');
  assert.deepStrictEqual(toasts.error, []);

  // #1123: 手入力・手修正の保存成功で知らせる
  reset();
  sandbox.DispatchReport.saveDraft();
  assert.deepStrictEqual(toasts.success, ['手入力・手修正を保存しました'], 'draft saved toast');

  // #1123: 確定・提出済み記録の成功通知も維持する
  reset();
  sandbox.DispatchReport.confirm();
  await new Promise(resolve => setImmediate(resolve));
  assert.ok(toasts.success.includes('確定しました'), 'confirmed toast');
  reset();
  sandbox.DispatchReport.recordSubmission('FORM11');
  assert.ok(toasts.success.includes('提出済みを記録しました'), 'submission toast');

  // #1122: 操作ボタンは折り返せる形で出し、期間も nowrap にしない
  reset();
  sandbox.DispatchLedger.loadList();
  const rowHtml = element('#dl-table-body').appended;
  assert.ok(rowHtml.includes('株式会社架空派遣先ロングネーム'), 'customer name rendered');
  assert.ok(rowHtml.includes('d-flex flex-wrap'), 'actions wrap');
  assert.ok(!rowHtml.includes('text-end text-nowrap'), 'actions not nowrap');
  assert.ok(rowHtml.includes('<td class="py-2">2025-04-01 〜 2026-03-31</td>'),
    'period can wrap');
  assert.ok(rowHtml.includes('今の内容を表示・印刷') && rowHtml.includes('確定して保管')
    && rowHtml.includes('保管済みPDF'), 'all actions present');

  // #1243: 一覧はページ送り付きで読み、ページ送りUIへ総ページ数を渡す
  const ledgerRequest = requests.find(r => r.url.includes('/ledgers'));
  assert.ok(ledgerRequest.url.includes('current=1') && ledgerRequest.url.includes('size=20'),
    'ledger list is paged: ' + ledgerRequest.url);
  assert.deepStrictEqual(
    { id: sandbox.__pagination.id, current: sandbox.__pagination.current, pages: sandbox.__pagination.pages },
    { id: 'dl-pagination', current: 1, pages: 2 }, 'pagination rendered');

  // #1243: キーワード（要員名・契約番号・派遣先名）を送る
  reset();
  element('#dl-filter-keyword')._val = '架空要員';
  sandbox.DispatchLedger.loadList();
  const keywordRequest = requests.find(r => r.url.includes('/ledgers'));
  assert.ok(keywordRequest.url.includes('keyword=' + encodeURIComponent('架空要員')),
    'keyword sent: ' + keywordRequest.url);
  element('#dl-filter-keyword')._val = '';

  console.log('issue1122-1123-dispatch-test: OK');
})().catch(err => { console.error(err); process.exit(1); });
