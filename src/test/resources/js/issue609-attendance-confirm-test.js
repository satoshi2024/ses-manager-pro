const fs = require('fs');
const vm = require('vm');
const assert = require('assert');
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
fakeEl('attendanceRoleFlags').dataset = { canApprove: 'true', canClose: 'true', canReopen: 'true' };
const handlers = {};
function fakeButton(name, dataset) {
  return { dataset, addEventListener(ev, fn) { if (ev === 'click') handlers[name] = fn; } };
}
const actionButtons = [
  fakeButton('approve', { attendanceAction: '/api/work-records/attendance/7/approve?month=2026-12', attendanceActionName: 'approve' }),
  fakeButton('reopen', { attendanceAction: '/api/work-records/attendance/7/reopen?month=2026-12', attendanceActionName: 'reopen', attendanceReopen: 'true' })
];
const discrepancyButton = fakeButton('discrepancy', { discrepancyConfirm: '7' });
const swalCalls = [];
let swalResults = [];
const posts = [];
const toasts = [];
const sandbox = {
  console, URL, URLSearchParams,
  window: { location: { origin: 'http://localhost', search: '' }, prompt: () => { throw new Error('window.prompt must not be used'); } },
  document: {
    getElementById: fakeEl,
    querySelector: () => null,
    querySelectorAll: (sel) => {
      if (sel === '[data-attendance-action]') return actionButtons;
      if (sel === '[data-discrepancy-confirm]') return [discrepancyButton];
      return [];
    }
  },
  Swal: { fire: (opts) => { swalCalls.push(opts); return Promise.resolve(swalResults.shift()); } },
  SES: {
    escapeHtml: s => String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;'),
    i18n: { t: (k, fb) => (Array.isArray(fb) ? k : (fb || k)) },
    csrf: { header: () => ({}) },
    swal: { themeConfig: () => ({}) },
    // #1673: common.js の SES.errorText と同じ作法。
    errorText: (e, fb, net) => typeof e === 'string' && e ? e : (e && (e.networkError || e.name === 'TypeError' || e.name === 'SyntaxError') ? (net || 'error.networkCheck') : ((e && e.message) || fb || 'error.processFailed')),
    toast: { success: (m) => toasts.push(m), error: () => {} }
  },
  fetch: (url, options) => {
    if (options && options.method === 'POST') {
      posts.push({ url, body: options.body || null });
      return Promise.resolve({ json: () => Promise.resolve({ code: 200, data: null }) });
    }
    let data;
    if (url.includes('/discrepancy?')) {
      data = { code: 200, data: { items: [{ engineerId: 7, engineerName: 'A', attendanceMinutes: 100, contractMinutes: 200, diffMinutes: -100, confirmed: false, overThreshold: true }] } };
    } else if (url.includes('/sync/status')) {
      data = { code: 200, data: null };
    } else {
      data = { code: 200, data: { total: 1, size: 50, current: 1, months: [{ engineerId: 7, engineerName: 'A', status: '提出済', workedMinutes: 480 }] } };
    }
    return Promise.resolve({ json: () => Promise.resolve(data) });
  }
};
vm.createContext(sandbox);
vm.runInContext(fs.readFileSync('src/main/resources/static/js/modules/attendance-management.js', 'utf8'), sandbox);
const tick = () => new Promise(r => setImmediate(r));

(async () => {
  await tick(); await tick();
  assert(handlers.approve && handlers.reopen && handlers.discrepancy, 'handlers registered');

  // 承認: 確認でキャンセルしたらPOSTしない
  swalResults = [{ isConfirmed: false }];
  await handlers.approve(); await tick();
  assert.strictEqual(swalCalls.length, 1);
  assert.strictEqual(swalCalls[0].text, 'この勤怠を承認しますか？');
  assert.strictEqual(posts.length, 0);

  // 承認: 確認したらPOSTして完了トースト
  swalResults = [{ isConfirmed: true }];
  await handlers.approve(); await tick(); await tick();
  assert.strictEqual(posts.length, 1);
  assert(posts[0].url.includes('/approve'), posts[0].url);
  assert(toasts.includes('勤怠を承認しました'), toasts.join(','));

  // 再オープン: Swal textarea入力（validator付き）で理由を送る
  swalResults = [{ isConfirmed: true, value: '  締め誤り  ' }];
  await handlers.reopen(); await tick(); await tick();
  const reopenCall = swalCalls[swalCalls.length - 1];
  assert.strictEqual(reopenCall.input, 'textarea');
  assert(reopenCall.inputValidator(''), 'empty reason rejected');
  assert.strictEqual(reopenCall.inputValidator('理由'), undefined);
  const reopenPost = posts[posts.length - 1];
  assert(reopenPost.url.includes('/reopen'), reopenPost.url);
  assert.strictEqual(JSON.parse(reopenPost.body).reason, '締め誤り');
  assert(toasts.includes('再オープン申請を受け付けました'), toasts.join(','));

  // 工数差異確認: Swal入力で理由を送り完了トースト
  swalResults = [{ isConfirmed: true, value: '客先確認済み' }];
  await handlers.discrepancy(); await tick(); await tick();
  const discPost = posts[posts.length - 1];
  assert(discPost.url.includes('/discrepancy/confirm'), discPost.url);
  assert.strictEqual(JSON.parse(discPost.body).reason, '客先確認済み');
  assert(toasts.includes('工数差異を確認済みにしました'), toasts.join(','));
  console.log('ok');
})().catch(e => { console.error(e); process.exit(1); });
