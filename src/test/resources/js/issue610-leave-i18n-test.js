const fs = require('fs');
const vm = require('vm');
const assert = require('assert');
const labels = {
  'leave.type.paid': 'Paid leave', 'leave.type.half': 'Half day',
  'leave.type.hourly': 'Hourly leave', 'leave.type.special': 'Special leave',
  'leave.status.applied': 'Applied', 'leave.status.approved': 'Approved',
  'leave.status.cancelled': 'Cancelled', 'leave.status.rejected': 'Rejected', 'leave.minutesUnit': 'min',
  'common.unit.days': 'Days', 'approval.status.approved': 'Approved', 'approval.status.rejected': 'Rejected',
  'leave.balance.format': '{0} Days ({1}h)'
};
const elements = {};
function fakeEl(id) {
  if (!elements[id]) {
    elements[id] = {
      id, innerHTML: '', textContent: '', value: '', disabled: false,
      classList: { add() {}, remove() {} },
      setAttribute() {}, removeAttribute() {},
      querySelector: () => null, appendChild() {},
      addEventListener(ev, fn) { this['on_' + ev] = fn; }
    };
  }
  return elements[id];
}
fakeEl('leaveBalanceEngineer').value = '7';
const sandbox = {
  console, URLSearchParams,
  // #746: 承認詳細からの遷移パラメータ（month・leaveId）を受ける
  window: { location: { search: '?month=2026-11&leaveId=11' } },
  document: {
    getElementById: fakeEl,
    querySelector: () => null,
    createElement: () => ({ value: '', textContent: '' })
  },
  SES: {
    escapeHtml: s => String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;'),
    i18n: { t: (k, ...args) => { let m = labels[k] || (typeof args[args.length - 1] === 'string' ? args[args.length - 1] : k); if (Array.isArray(args[0])) args[0].forEach((v, i) => { m = m.replace('{' + i + '}', v); }); return m; } },
    // #1673: common.js の SES.errorText と同じ作法。
    errorText: (e, fb, net) => typeof e === 'string' && e ? e : (e && (e.networkError || e.name === 'TypeError' || e.name === 'SyntaxError') ? (net || 'error.networkCheck') : ((e && e.message) || fb || 'error.processFailed')),
    toast: { error: () => {} }
  },
  fetch: (url) => {
    let data;
    if (url.includes('/api/engineers/options')) {
      data = { code: 200, data: [{ id: 7, name: 'A' }] };
    } else if (url.includes('/ledger/balance')) {
      data = { code: 200, data: [
        { leaveType: '有給', mode: 'internal', balanceMinutes: 0 },
        { leaveType: '半休', mode: 'internal', balanceMinutes: 960 }
      ] };
    } else {
      data = { code: 200, data: [
        { id: 11, engineerName: 'A', leaveType: '特別休暇', startDate: '2026-12-01', endDate: '2026-12-01', requestedMinutes: 960, status: '承認済', approvalStatus: 'approved' },
        { id: 12, engineerName: 'B', leaveType: '時間休', startDate: '2026-12-02', endDate: null, requestedMinutes: 60, status: '申請中', approvalStatus: null },
        { id: 13, engineerName: 'C', leaveType: '有給', startDate: '2026-12-03', endDate: '2026-12-03', requestedMinutes: 960, status: '申請中', approvalStatus: 'rejected' }
      ] };
    }
    return Promise.resolve({ ok: true, json: () => Promise.resolve(data) });
  }
};
vm.createContext(sandbox);
vm.runInContext(fs.readFileSync('src/main/resources/static/js/modules/leave-management.js', 'utf8'), sandbox);
const tick = () => new Promise(r => setImmediate(r));

(async () => {
  await tick(); await tick();
  const body = elements['leaveManagementBody'].innerHTML;
  // #746: month パラメータで対象月が初期表示され、leaveId の行だけが強調される
  assert.strictEqual(elements['leaveMonth'].value, '2026-11');
  assert(body.includes('data-leave-id="11"') && body.includes('table-warning'), body);
  assert.strictEqual((body.match(/table-warning/g) || []).length, 1, body);
  // #610: 一覧の種別・状態・分単位・承認状態が英語で出る
  assert(body.includes('Special leave') && body.includes('Hourly leave'), body);
  assert(body.includes('Approved') && body.includes('Applied'), body);
  assert(body.includes('(960 min)'), body);
  assert(!body.includes('特別休暇') && !body.includes('承認済') && !body.includes('分)'), body);
  assert(!body.includes('>approved<'), body);
  // #1707: 却下で終わった休暇は保存状態「申請中」でも状態バッジが却下になる（承認状態列と合わせて2箇所）。
  assert.strictEqual((body.match(/Rejected/g) || []).length, 2, body);

  // #610: 残数バッジの種別と「0 Days」の空白
  elements['leaveBalanceLoad'].on_click();
  await tick(); await tick();
  const balance = elements['leaveBalanceResult'].innerHTML;
  assert(balance.includes('Paid leave: 0 Days'), balance);
  assert(balance.includes('Half day: 2 Days'), balance);
  assert(!balance.includes('有給') && !balance.includes('半休'), balance);
  console.log('ok');
})().catch(e => { console.error(e); process.exit(1); });
