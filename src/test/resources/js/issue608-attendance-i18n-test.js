const fs = require('fs');
const vm = require('vm');
const assert = require('assert');
const labels = {
  'attendance.status.submitted': 'Submitted',
  'attendance.status.approved': 'Approved',
  'attendance.minutesUnit': 'min',
  'attendance.workType.normal': 'Regular workday',
  'attendance.workType.scheduledHoliday': 'Scheduled holiday',
  'workRecord.btn.daily': 'Daily details',
  'workRecord.daily.title': 'Daily details'
};
const elements = {};
function fakeEl(id) {
  if (!elements[id]) {
    elements[id] = {
      id, innerHTML: '', textContent: '', value: '', dataset: {}, disabled: false,
      classList: { add() {}, remove() {} },
      addEventListener() {}
    };
  }
  return elements[id];
}
let detailHandler = null;
const detailButton = {
  dataset: { attendanceDetail: '7', engineerName: 'A' },
  addEventListener(ev, fn) { if (ev === 'click') detailHandler = fn; }
};
const sandbox = {
  console, URL, URLSearchParams,
  // #746: 承認詳細からの遷移パラメータ（month・engineerId）を受ける
  window: { location: { origin: 'http://localhost', search: '?month=2026-11&engineerId=7' }, bootstrap: null },
  document: {
    getElementById: fakeEl,
    querySelector: () => null,
    querySelectorAll: (sel) => sel === '[data-attendance-detail]' ? [detailButton] : []
  },
  SES: {
    // 同じ日の退勤だけを使うため、時刻をそのまま返す（翌日の表示は common.js の役目）
    util: { clockOutLabel: (clockIn, clockOut) => clockOut || '' },
    escapeHtml: s => String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;'),
    i18n: { t: (k, fb) => labels[k] || (Array.isArray(fb) ? k : (fb || k)) },
    csrf: { header: () => ({}) },
    focusTarget: { notice: () => {} },
    // #1673: common.js の SES.errorText と同じ作法。
    errorText: (e, fb, net) => typeof e === 'string' && e ? e : (e && (e.networkError || e.name === 'TypeError' || e.name === 'SyntaxError') ? (net || 'error.networkCheck') : ((e && e.message) || fb || 'error.processFailed'))
  },
  fetch: (url) => {
    let data;
    if (url.includes('/days?')) {
      data = { code: 200, data: [{ workDate: '2026-12-01', clockIn: '09:00', clockOut: '18:00', breakMinutes: 60, workedMinutes: 480, workType: '通常', remarks: '' }] };
    } else if (url.includes('/discrepancy?')) {
      data = { code: 200, data: { items: [] } };
    } else if (url.includes('/sync/status')) {
      data = { code: 200, data: null };
    } else {
      data = { code: 200, data: { total: 1, size: 50, current: 1, months: [{ engineerId: 7, engineerName: 'A', status: '提出済', workedMinutes: 10800 }] } };
    }
    return Promise.resolve({ json: () => Promise.resolve(data) });
  }
};
sandbox.window.bootstrap = { Modal: { getOrCreateInstance: () => ({ show() {} }) } };
sandbox.bootstrap = sandbox.window.bootstrap;
vm.createContext(sandbox);
vm.runInContext(fs.readFileSync('src/main/resources/static/js/modules/attendance-management.js', 'utf8'), sandbox);

setImmediate(() => setImmediate(() => {
  const body = elements['attendanceManagementBody'].innerHTML;
  // #746: month パラメータで対象月が初期表示され、engineerId の行が強調される
  assert.strictEqual(elements['managementMonth'].value, '2026-11');
  assert(body.includes('data-engineer-id="7"') && body.includes('table-warning'), body);
  // #608: 状態バッジと分単位が英語で出る
  assert(body.includes('Submitted'), body);
  assert(body.includes('10,800min'), body);
  assert(!body.includes('提出済') && !body.includes('分'), body);
  assert(detailHandler, 'daily detail handler registered');
  detailHandler();
  setImmediate(() => setImmediate(() => {
    const daily = elements['attendanceDailyBody'].innerHTML;
    // #608: 日次明細の勤務区分が英語で出る
    assert(daily.includes('Regular workday'), daily);
    assert(!daily.includes('通常'), daily);
    console.log('ok');
  }));
}));
