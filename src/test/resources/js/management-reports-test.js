const fs = require('fs');
const vm = require('vm');
const assert = require('assert');

const elements = new Map();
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
      val: function () { return ''; }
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
    data: [{ id: 99, deliveryStatus: 'ENQUEUED', recipientUserId: 2 }]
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
        return fallback.replace(/\{(\d+)\}/g, (_, i) => String(args[Number(i)]));
      }
    },
    csrf: { header: () => ({}) }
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
assert(el('#report-version-list').htmlValue.includes('編集'), '編集ボタンが表示されること');
assert(el('#report-version-list').htmlValue.includes('公開'), '公開ボタンが表示されること');
assert(el('#report-run-history').htmlValue.includes('表示'), '表示ボタンが表示されること');
assert(el('#report-run-history').htmlValue.includes('配布'), '配布ボタンが表示されること');
assert(el('#runResult').htmlValue.includes('生成結果 7'), '生成結果ラベルが表示されること');
assert(el('#runResult').htmlValue.includes('配布 99'), '配布ラベルが表示されること');
assert(el('#runResult').htmlValue.includes('受信者: ユーザーID 2'), '受信者ラベルが表示されること');
assert(el('#runResult').htmlValue.includes('取消'), '取消ボタンが表示されること');
assert(el('#report-schedule-list').htmlValue.includes('停止'), '停止ボタンが表示されること');
assert(el('#report-schedule-list').htmlValue.includes('有効化'), '有効化ボタンが表示されること');

console.log('ok');
