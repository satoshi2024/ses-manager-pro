const fs = require('fs');
const vm = require('vm');
const assert = require('assert');

const elements = new Map();
// 表示言語の辞書（後半で英語bundleを読み込み、?lang=en の表示を確かめる）
let MESSAGES = {};
function el(selector) {
  if (!elements.has(selector)) {
    const e = {
      0: { reset: () => {} },
      selector,
      htmlValue: '',
      textValue: '',
      disabled: false,
      attrs: { 'data-admin': 'true' },
      on: () => e,
      html: function (v) { if (v === undefined) return e.htmlValue; e.htmlValue = String(v); return e; },
      append: function (v) { e.htmlValue += String(v); return e; },
      text: function (v) { if (v === undefined) return e.textValue; e.textValue = String(v); return e; },
      prop: function (name, v) { if (name === 'disabled') e.disabled = v; return e; },
      attr: function (name) { return e.attrs[name]; },
      valValue: '',
      val: function (v) { if (v === undefined) return e.valValue; e.valValue = String(v); return e; }
    };
    elements.set(selector, e);
  }
  return elements.get(selector);
}

const getResponses = {
  '/api/management-reports/templates': {
    code: 200,
    data: [{ id: 1, templateName: '月次経営レポート', status: 'ACTIVE' }]
  },
  '/api/management-reports/templates/1/versions': {
    code: 200,
    data: [
      { id: 10, versionNo: 1, status: 'DRAFT' },
      { id: 11, versionNo: 2, status: 'PUBLISHED' }
    ]
  },
  '/api/management-reports/runs?limit=20': {
    code: 200,
    data: [{ id: 7, periodFrom: '2026-04-01', periodTo: '2026-04-30', cutoffKind: 'MONTHLY_CLOSING', status: 'SUCCEEDED' }]
  },
  '/api/management-reports/runs/7': {
    code: 200,
    data: { run: { id: 7, status: 'SUCCEEDED' }, sections: [] }
  },
  '/api/management-reports/runs/7/deliveries': {
    code: 200,
    data: [{ id: 99, deliveryStatus: 'ENQUEUED', recipientUserId: 2, recipientName: '山田 太郎' }]
  },
  '/api/management-reports/schedules': {
    code: 200,
    data: [
      { id: 5, templateVersionId: 11, cronExpression: '0 0 9 1 * ?', enabled: 1, nextRunAt: '2026-05-01 09:00', lastRunAt: null, failureCount: 0 },
      { id: 6, templateVersionId: 11, cronExpression: '0 0 9 * * MON', enabled: 0, nextRunAt: '2026-05-04 09:00', lastRunAt: null, failureCount: 0 }
    ]
  }
};

function $(arg) {
  if (typeof arg === 'function') { arg(); return el('document'); }
  return el(arg);
}
$.get = function (url, cb) {
  const res = getResponses[url];
  if (!res) throw new Error('Unexpected GET: ' + url);
  cb(res);
};
$.ajax = function () {};

const sandbox = {
  console,
  URLSearchParams,
  location: { search: '' },
  $,
  document: { getElementById: (id) => ({ id }) },
  bootstrap: { Modal: function () { return { show: () => {}, hide: () => {} }; } },
  Toast: { error: () => {}, success: () => {} },
  Swal: { fire: () => Promise.resolve({ isConfirmed: false }) },
  SES: {
    escapeHtml: (s) => String(s == null ? '' : s),
    i18n: {
      t: function (key, ...args) {
        const fallback = String(args[args.length - 1]);
        const params = Array.isArray(args[0]) ? args[0] : args;
        const base = Object.prototype.hasOwnProperty.call(MESSAGES, key) ? MESSAGES[key] : fallback;
        return base.replace(/\{(\d+)\}/g, (_, i) => String(params[Number(i)]));
      }
    },
    csrf: { header: () => ({}) },
    // #1673: common.js の SES.errorText と同じ作法。
    errorText: (e, fb, net) => typeof e === 'string' && e ? e : (e && (e.networkError || e.name === 'TypeError' || e.name === 'SyntaxError') ? (net || 'error.networkCheck') : ((e && e.message) || fb || 'error.processFailed'))
  }
};
sandbox.window = sandbox;
vm.createContext(sandbox);
vm.runInContext(fs.readFileSync('src/main/resources/static/js/modules/management-reports.js', 'utf8'), sandbox);

// 実際に viewRun も実行して #runResult と deliveries の描画を検証する
sandbox.viewRun(7);

const renderedTargets = [
  '#report-template-list',
  '#report-version-list',
  '#report-run-history',
  '#runResult',
  '#report-schedule-list'
];

for (const selector of renderedTargets) {
  const html = el(selector).htmlValue;
  assert(html.length > 0, selector + ' が空ではないこと');
  assert(!html.includes('SES.i18n.t('), selector + ' にソースコードが混入しないこと: ' + html);
  assert(!html.includes("' +"), selector + ' に文字列連結の断片が混入しないこと: ' + html);
}

assert(el('#report-template-list').htmlValue.includes('版を作成'), '版を作成ボタンが表示されること');

// #908: 区切りのない長いテンプレート名は1行省略（text-truncate）＋title全文で出し、
// 1文字ずつ折り返す text-break は使わない。状態表示は省略対象の外に残る。
const longTemplateName = 'あ'.repeat(40);
getResponses['/api/management-reports/templates'].data = [{ id: 1, templateName: longTemplateName, status: 'ACTIVE' }];
sandbox.loadReportTemplates();
const templateListHtml = el('#report-template-list').htmlValue;
assert(templateListHtml.includes('class="text-truncate"'), 'テンプレート名が1行省略されること: ' + templateListHtml);
assert(!templateListHtml.includes('text-break'), 'text-break で折り返さないこと: ' + templateListHtml);
assert(templateListHtml.includes('title="' + longTemplateName + ' ('), 'title に全文が入ること: ' + templateListHtml);
assert(templateListHtml.includes('flex-shrink-0 text-nowrap'), '状態表示が省略されずに残ること: ' + templateListHtml);
assert(el('#report-version-list').htmlValue.includes('編集'), '編集ボタンが表示されること');
assert(el('#report-version-list').htmlValue.includes('公開'), '公開ボタンが表示されること');
assert(el('#report-run-history').htmlValue.includes('表示'), '表示ボタンが表示されること');
assert(el('#report-run-history').htmlValue.includes('配布'), '配布ボタンが表示されること');
assert(el('#runResult').htmlValue.includes('生成結果 7'), '生成結果ラベルが表示されること');
assert(el('#runResult').htmlValue.includes('配布 99'), '配布ラベルが表示されること');
assert(el('#runResult').htmlValue.includes('受信者: 山田 太郎'), '受信者はIDではなく氏名で表示されること');
assert(el('#runResult').htmlValue.includes('取消'), '取消ボタンが表示されること');
assert(el('#report-schedule-list').htmlValue.includes('停止'), '停止ボタンが表示されること');
assert(el('#report-schedule-list').htmlValue.includes('有効化'), '有効化ボタンが表示されること');

// #551: ?lang=en でレポート内容の値の項目名・日時・生成結果に内部キーやISO日時が出ないこと
MESSAGES = {};
fs.readFileSync('src/main/resources/messages_en.properties', 'utf8').split(/\r?\n/).forEach(line => {
  if (!line || line.startsWith('#')) return;
  const idx = line.indexOf('=');
  if (idx > 0) MESSAGES[line.slice(0, idx).trim()] = line.slice(idx + 1);
});
sandbox.renderReportSections([{
  sectionKey: 'gross-profit', sectionStatus: 'SUCCEEDED', factType: '実績', confirmation: '速報',
  dataAsOfAt: '2026-12-14T12:03:15.625013222', freshnessStatus: 'FRESH', snapshotHash: 'abcdef0123456789',
  valueJson: '{"month":"2026-10","grossProfit":1200,"isActual":true,"monthlyForecasts":[{"yearMonth":"2026-11","benchCount":2}]}'
}]);
const sectionHtml = el('#report-section-table').htmlValue;
for (const raw of ['>month<', '>grossProfit<', '>isActual<', 'yearMonth', 'benchCount', 'T12:03']) {
  assert(!sectionHtml.includes(raw), 'レポート内容に内部キー・ISO日時が出ないこと: ' + raw + ' / ' + sectionHtml);
}
assert(sectionHtml.includes('Gross profit'), '値の項目名が英語で表示されること: ' + sectionHtml);
// #552: 分類（実績/予測・確定/速報）も表示言語で出す
assert(sectionHtml.includes('Actual / Preliminary'), '分類が英語で表示されること: ' + sectionHtml);
assert(!sectionHtml.includes('実績') && !sectionHtml.includes('速報'), '分類に日本語が残らないこと: ' + sectionHtml);
assert(sectionHtml.includes('2026-12-14 12:03'), 'データ基準日時が読める形で表示されること: ' + sectionHtml);

getResponses['/api/management-reports/schedules'].data[0].nextRunAt = '2027-01-01T09:00:00';
getResponses['/api/management-reports/schedules'].data[0].lastRunAt = '2026-12-01T09:00:00.123';
sandbox.loadReportSchedules();
const scheduleHtml = el('#report-schedule-list').htmlValue;
assert(scheduleHtml.includes('2027-01-01 09:00') && scheduleHtml.includes('2026-12-01 09:00'),
  '次回実行・直近の実行が読める形で表示されること: ' + scheduleHtml);
assert(!scheduleHtml.includes('T09:00'), '定期実行にISO日時が出ないこと: ' + scheduleHtml);
// #771: 停止中の定期実行は次回実行を表示しない（過去時刻が残って誤解を招かない）
assert(!scheduleHtml.includes('2026-05-04'), '停止中の次回実行が表示されないこと: ' + scheduleHtml);
assert(scheduleHtml.includes('—'), '停止中の次回実行が未設定表示になること: ' + scheduleHtml);

// #551: 生成直後の結果表示に SUCCEEDED・run=・dataAsOf= 等の内部表記やISO日時が出ないこと
el('#report-version').val('11');
el('#report-period').val('2026-10');
$.ajax = function (opts) {
  if (opts.url.endsWith('/recipient-preview')) {
    opts.success({ code: 200, data: { previewHash: 'h', recipients: [{ scopeDecision: 'ALLOW' }] } });
  } else if (opts.url === '/api/management-reports/runs') {
    opts.success({ code: 200, data: { run: { id: 919036, status: 'SUCCEEDED', periodFrom: '2026-10-01', periodTo: '2026-10-31',
      cutoffKind: 'GENERATED_AT', timezoneId: 'Asia/Tokyo', dataAsOfAt: '2026-12-14T12:03:15.625013222' }, sections: [] } });
  }
};
sandbox.generateReport({ preventDefault: () => {} });
const runHtml = el('#runResult').htmlValue;
for (const raw of ['>SUCCEEDED<', 'run=', 'period=', 'cutoff=', 'timezone=', 'dataAsOf=', 'T12:03']) {
  assert(!runHtml.includes(raw), '生成結果に内部表記が出ないこと: ' + raw + ' / ' + runHtml);
}
assert(runHtml.includes('919036') && runHtml.includes('2026-12-14 12:03'), '生成結果の番号と日時が表示されること: ' + runHtml);

console.log('ok');
