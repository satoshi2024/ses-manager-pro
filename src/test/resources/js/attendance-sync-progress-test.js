// 勤怠同期の進み具合取得（loadSyncProgress）の失敗と0件の区別を確認する。
// 取得失敗でポーリングが止まらず次の周期に取り直し、表示も消えないこと、
// 0件では表示が消えてエラーも出ないことを固定する。
const fs = require('fs');
const vm = require('vm');
const assert = require('assert');

const elements = {};
function fakeEl(id) {
  if (!elements[id]) {
    const classes = new Set(id === 'attendanceSyncError' ? ['d-none'] : []);
    elements[id] = {
      id, innerHTML: '', textContent: '', value: '', dataset: {}, disabled: false,
      handlers: {},
      classList: {
        add: (c) => classes.add(c),
        remove: (c) => classes.delete(c),
        contains: (c) => classes.has(c),
        toggle: (c, force) => { if (force) classes.add(c); else classes.delete(c); }
      },
      addEventListener(ev, fn) { (this.handlers[ev] = this.handlers[ev] || []).push(fn); }
    };
  }
  return elements[id];
}

// /sync/runs の応答を順に返す。Error は通信失敗（fetch reject）として扱う
const runsQueue = [
  { code: 200, data: [{ direction: 'push', status: 'RUNNING', totalCount: 3, doneCount: 1, failedCount: 0 }] },
  new Error('network down'),
  { code: 200, data: [{ direction: 'push', status: 'SUCCEEDED', totalCount: 3, doneCount: 3, failedCount: 0 }] },
  { code: 500, message: 'progress unavailable' },
  { code: 200, data: [] }
];
let runsCalls = 0;

let pollCallback = null;
let pollCleared = false;

const sandbox = {
  console, URL, URLSearchParams,
  window: { location: { origin: 'http://localhost', search: '?month=2026-12' }, bootstrap: null },
  document: {
    getElementById: fakeEl,
    querySelector: () => null,
    querySelectorAll: () => []
  },
  setInterval: (fn) => { pollCallback = fn; pollCleared = false; return 1; },
  clearInterval: () => { pollCleared = true; },
  SES: {
    util: { clockOutLabel: (clockIn, clockOut) => clockOut || '' },
    escapeHtml: s => String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;'),
    i18n: { t: (k, fb) => Array.isArray(fb) ? `${k}:${fb.join('/')}` : (fb || k) },
    csrf: { header: () => ({}) },
    focusTarget: { notice: () => {} },
    pagination: { infoText: () => '' },
    errorText: (e, fb) => (e && e.message) || fb || 'error'
  },
  fetch: (url) => {
    if (url.includes('/sync/runs')) {
      runsCalls++;
      const next = runsQueue.shift();
      assert(next !== undefined, 'unexpected extra /sync/runs call');
      if (next instanceof Error) return Promise.reject(next);
      return Promise.resolve({ json: () => Promise.resolve(next) });
    }
    if (url.includes('/sync/persons')) {
      return Promise.resolve({ json: () => Promise.resolve({ code: 200, data: [] }) });
    }
    if (url.includes('/sync/status')) {
      return Promise.resolve({ json: () => Promise.resolve({ code: 200, data: null }) });
    }
    if (url.includes('/discrepancy')) {
      return Promise.resolve({ json: () => Promise.resolve({ code: 200, data: { items: [] } }) });
    }
    return Promise.resolve({
      json: () => Promise.resolve({ code: 200, data: { total: 0, size: 50, current: 1, months: [] } })
    });
  }
};
sandbox.window.bootstrap = { Modal: { getOrCreateInstance: () => ({ show() {} }) } };
sandbox.bootstrap = sandbox.window.bootstrap;
vm.createContext(sandbox);
vm.runInContext(fs.readFileSync('src/main/resources/static/js/modules/attendance-management.js', 'utf8'), sandbox);

const flush = async () => { for (let i = 0; i < 5; i++) await new Promise(setImmediate); };

(async () => {
  await flush();
  const progress = fakeEl('attendanceSyncProgress');
  const error = fakeEl('attendanceSyncError');
  // 初回取得で実行中が表示され、ポーリングが始まる
  assert(progress.innerHTML.includes('RUNNING'), progress.innerHTML);
  assert(pollCallback, 'polling started');
  assert(error.classList.contains('d-none'), 'no error initially');

  // ポーリング1周期目: 通信失敗。止まらず、表示も消えず、エラーが出る
  pollCallback();
  await flush();
  assert.strictEqual(pollCleared, false, 'polling survives a failed fetch');
  assert(progress.innerHTML.includes('RUNNING'), 'progress kept on failure: ' + progress.innerHTML);
  assert(!error.classList.contains('d-none'), 'error shown on failure');
  assert(error.textContent.includes('通信エラー'), error.textContent);

  // ポーリング2周期目: 取り直して完了。タイマーが止まり、エラーも消える
  pollCallback();
  await flush();
  assert.strictEqual(pollCleared, true, 'polling stops once finished');
  assert(progress.innerHTML.includes('SUCCEEDED'), progress.innerHTML);
  assert(error.classList.contains('d-none'), 'error cleared after recovery');

  // 月を変えて取得失敗（code!=200）: 0件と区別し、前の表示を残してエラーを出す
  const changeHandlers = elements['syncMonth'].handlers['change'] || [];
  assert(changeHandlers.length >= 1, 'syncMonth change handler registered');
  changeHandlers.forEach(fn => fn());
  await flush();
  assert(progress.innerHTML.includes('SUCCEEDED'), 'progress kept on error response: ' + progress.innerHTML);
  assert(!error.classList.contains('d-none'), 'error shown on error response');
  assert.strictEqual(error.textContent, 'progress unavailable');

  // 0件は失敗ではない: 表示が消え、エラーも出ない
  changeHandlers.forEach(fn => fn());
  await flush();
  assert.strictEqual(progress.innerHTML, '', 'progress cleared for zero runs');
  assert(error.classList.contains('d-none'), 'no error for zero runs');
  assert.strictEqual(runsCalls, 5);
  console.log('ok');
})().catch(e => { console.error(e); process.exit(1); });
