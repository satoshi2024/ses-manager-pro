// #1116 事業報告9面の読みやすさ: 見出し行・欄名表示・桁区切り・手修正の欄選択/行ボタン。
// 実ブラウザの描画ではなく、dispatch-report.js の生成HTMLと送信payloadで固定する。
const fs = require('fs');
const vm = require('vm');
const assert = require('assert');

const messages = {
  'common.actions': '操作', 'common.msg.networkError': 'error',
  'dispatchReport.summary.period': '報告対象期間',
  'dispatchReport.summary.june1': '6月1日現在の状況の日',
  'dispatchReport.summary.formYear': '様式の版',
  'dispatchReport.summary.noResult': '実績無',
  'dispatchReport.missing.title': '不足', 'dispatchReport.missing.none': '不足なし',
  'dispatchReport.shortfall.title': '不足時間', 'dispatchReport.shortfall.none': 'なし',
  'dispatchReport.face.source': '元の一覧を見る',
  'dispatchReport.face.computed': '計算した値', 'dispatchReport.face.reason': '手修正の理由',
  'dispatchReport.face.columnLabel': '欄', 'dispatchReport.face.columnValue': '値',
  'dispatchReport.btn.editCell': '手修正',
  'dispatchReport.adjustment.fieldKey': '欄の番号',
  'dispatchReport.adjustment.selectField': '修正する欄を選んでください',
  'dispatchReport.adjustment.value': '手修正の値', 'dispatchReport.adjustment.reason': '理由',
  'dispatchReport.related.totalHours': '総労働時間',
  'dispatchReport.related.relatedHours': '関係派遣先時間',
  'dispatchReport.related.ratio': '割合', 'dispatchReport.related.overLimit': '超過',
  'dispatchReport.related.customer': '派遣先', 'dispatchReport.related.flag': '関係派遣先',
  'dispatchReport.related.hours': '労働時間'
};

const elements = {};
function element(selector) {
  if (!elements[selector]) {
    elements[selector] = {
      selector, _html: '', _val: '', appended: '',
      val(v) { if (v === undefined) return this._val; this._val = v; return this; },
      html(h) { if (h === undefined) return this._html; this._html = h; return this; },
      append(h) { this.appended += h; return this; },
      empty() { return this; }, prop() { return this; }, focus() { return this; }
    };
  }
  return elements[selector];
}
element('#dr-office')._val = '1';
element('#dr-fiscal-year')._val = '2025';

// 手修正行のコレクション（collectAdjustments / editCell 用に差し替え可能）
let adjustmentRows = [];
let lastRowFocused = false;
function rowsCollection() {
  return {
    each(cb) { adjustmentRows.forEach(row => cb.call(row)); },
    last() {
      return {
        get: () => ({ scrollIntoView() {} }),
        find: () => ({ focus() { lastRowFocused = true; } })
      };
    }
  };
}
function fakeRow(key, value, reason) {
  const values = { '.dr-adj-key': key, '.dr-adj-value': value, '.dr-adj-reason': reason };
  return { find: sel => ({ val: () => values[sel], focus() { lastRowFocused = true; } }),
           get: () => ({ scrollIntoView() {} }) };
}

const summary = {
  dispatchOfficeId: 1, fiscalYear: 2025, draftVersion: 3,
  officeName: '本社', periodStartDate: '2025-12-01', periodEndDate: '2026-11-30',
  june1AsOfDate: '2026-06-01', formYear: 2027, noResult: false,
  agreementAttachmentNote: '', missing: [], trainingShortfalls: [],
  manual: {}, deadlines: [],
  adjustments: [
    { fieldKey: '2.2.sales', value: '5000000', reason: '訂正' },
    { fieldKey: '9.unknown', value: '1', reason: '旧キー' }
  ],
  relatedClient: {
    totalHours: '12345.5', relatedHours: '1234', ratioPercent: '12.34',
    overLimit: false,
    customers: [{ customerId: 7, customerName: '顧客A', related: true, hours: '1234.5' }]
  },
  faces: [
    { title: '第1面', cells: [
      { fieldKey: '1.license', label: '許可番号', value: '1234567890', unit: null,
        sourceCount: 0, sourceItems: [] },
      { fieldKey: '1.8', label: '8 事業年度', value: '2025-12-01 ～ 2026-11-30',
        unit: null, sourceCount: 0, sourceItems: [] }
    ] },
    { title: '第2面', cells: [
      { fieldKey: '2.1.total.over1yProspect',
        label: '（1）②派遣労働者総計 うち同じ職場に1年以上派遣見込みの者',
        value: '1234', unit: '人', sourceCount: 0, sourceItems: [] },
      { fieldKey: '2.2.sales', label: '（2）労働者派遣事業の売上高（税込み）',
        value: '5000000', unit: '円', computedValue: '4752000',
        adjustedValue: '5000000', adjustmentReason: '訂正',
        sourceCount: 1, sourceItems: [{ label: '要員A', detail: '2026-01' }] },
      { fieldKey: '2.5.topCustomer.1', label: '（5）③主な派遣先事業主 1位',
        value: '株式会社X（住所）取引額（税込み）3344000円', unit: null,
        sourceCount: 0, sourceItems: [] },
      { fieldKey: '2.9.decimal', label: '小数', value: '12345.60', unit: '円',
        sourceCount: 0, sourceItems: [] }
    ] }
  ]
};

const requests = [];
const sandbox = {
  console,
  document: { addEventListener() {}, getElementById: () => ({}) },
  SES: {
    // 二度押しの防止（common.js）は対象外なので、そのまま送る
    once: (key, send) => send(),
    i18n: { t: key => messages[key] || key },
    escapeHtml: v => String(v == null ? '' : v)
      .replaceAll('&', '&amp;').replaceAll('<', '&lt;').replaceAll('>', '&gt;')
      .replaceAll('"', '&quot;').replaceAll("'", '&#39;')
  },
  Toast: { error() {}, success() {} },
  $: Object.assign(
    selector => typeof selector === 'object' ? selector
      : selector === '.dr-adjustment-row' ? rowsCollection() : element(selector),
    { ajax(opts) {
        requests.push(opts);
        if (opts.url.includes('/summary')) opts.success({ code: 200, data: summary });
        else if (opts.url.includes('/classifications')) {
          opts.success({ code: 200, data: { unclassifiedContracts: [] } });
        } else if (opts.url.includes('/snapshots')) opts.success({ code: 200, data: [] });
        else if (opts.success) opts.success({ code: 200, data: summary });
      } })
};
vm.createContext(sandbox);
sandbox.DispatchReport = vm.runInContext(
  fs.readFileSync('src/main/resources/static/js/modules/dispatch-report.js', 'utf8')
    + '\n;DispatchReport;',
  sandbox, { filename: 'dispatch-report.js' });

sandbox.DispatchReport.load();
const faces = element('#dr-faces')._html;

// 面ごとにヘッダー行がある
assert.strictEqual((faces.match(/<thead/g) || []).length, 2, 'thead per face');
assert.ok(faces.includes('>欄</th>') && faces.includes('>値</th>'), 'header labels');
// 欄名が主表示で、内部キーは小さく併記
assert.ok(faces.includes('（1）②派遣労働者総計 うち同じ職場に1年以上派遣見込みの者'));
assert.ok(faces.includes('<div class="small text-muted">2.1.total.over1yProspect</div>'));
assert.ok(!faces.includes('<td class="text-nowrap">2.1.total.over1yProspect</td>'),
  'internal key is not a standalone column');
// 桁区切り: 金額・人数・文中の取引額・小数保持
assert.ok(faces.includes('5,000,000 円'), 'adjusted amount grouped');
assert.ok(faces.includes('計算した値: 4,752,000'), 'computed amount grouped');
assert.ok(faces.includes('取引額（税込み）3,344,000円'), 'embedded amount grouped');
assert.ok(faces.includes('1,234 人'), 'count grouped');
assert.ok(faces.includes('12,345.60 円'), 'decimals kept');
// 許可番号・日付は区切らない
assert.ok(faces.includes('1234567890') && !faces.includes('1,234,567,890'), 'license untouched');
assert.ok(faces.includes('2025-12-01 ～ 2026-11-30'), 'dates untouched');
// 行ごとの手修正ボタン
assert.ok(faces.includes('data-field-key="2.2.sales"'));
assert.ok(faces.includes('DispatchReport.editCell(this.dataset.fieldKey)'));

// 手修正は選択式（面ごとの optgroup、欄名＋キー表示、既存値が selected）
const adjustments = element('#dr-adjustments')._html;
assert.ok(adjustments.includes('<select class="form-select border-theme dr-adj-key"'));
assert.ok(adjustments.includes('<optgroup label="第2面">'));
assert.ok(adjustments.includes(
  '（2）労働者派遣事業の売上高（税込み）（2.2.sales）</option>'));
assert.ok(adjustments.includes('<option value="2.2.sales" selected>'), 'existing selected');
// 選択肢に無い既存キーは消えずに残る
assert.ok(adjustments.includes('<option value="9.unknown" selected>9.unknown</option>'));

// 関係派遣先の時間も桁区切り
const related = element('#dr-related')._html;
assert.ok(related.includes('12,345.5h') && related.includes('1,234.5h'), 'related hours grouped');

// 行ボタン: 新しい手修正行が欄選択済み＋現在値入りで追加される
element('#dr-adjustments').appended = '';
sandbox.DispatchReport.editCell('2.1.total.over1yProspect');
const appended = element('#dr-adjustments').appended;
assert.ok(appended.includes('<option value="2.1.total.over1yProspect" selected>'));
assert.ok(appended.includes('value="1234"'), 'current value prefilled ungrouped for editing');
assert.ok(lastRowFocused, 'value focused');

// 既に同じ欄の行があれば追加せずそちらへ
adjustmentRows = [fakeRow('2.2.sales', '5000000', '訂正')];
element('#dr-adjustments').appended = '';
lastRowFocused = false;
sandbox.DispatchReport.editCell('2.2.sales');
assert.strictEqual(element('#dr-adjustments').appended, '', 'no duplicate row');
assert.ok(lastRowFocused);

// 保存payloadの形式は従来どおり fieldKey（内部キー）のまま
adjustmentRows = [fakeRow('2.2.sales', '5000000', '訂正')];
sandbox.DispatchReport.saveDraft();
const draft = requests.filter(r => r.url.includes('/draft')).pop();
const payload = JSON.parse(draft.data);
assert.deepStrictEqual(payload.adjustments,
  [{ fieldKey: '2.2.sales', value: '5000000', reason: '訂正' }]);

console.log('issue1116-dispatch-report-test: OK');
