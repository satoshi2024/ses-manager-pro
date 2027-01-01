// #519・#665・#669・#671・#675・#684 の画面JSを、文字列の有無ではなく実際の分岐で確認する。
// ブラウザの描画そのものではないため、列幅（#666）と折り返し（#686）はJava側の契約テストで固定する。
const fs = require('fs');
const vm = require('vm');
const assert = require('assert');

function translator(messages) {
  return (key, args) => {
    let message = messages[key];
    if (message === undefined) return typeof args === 'string' ? args : key;
    if (Array.isArray(args)) {
      args.forEach((value, i) => { message = message.replaceAll('{' + i + '}', String(value)); });
    }
    return message;
  };
}

function escapeHtml(value) {
  return String(value == null ? '' : value)
    .replaceAll('&', '&amp;').replaceAll('<', '&lt;').replaceAll('>', '&gt;')
    .replaceAll('"', '&quot;').replaceAll("'", '&#39;');
}

function run(sandbox, path) {
  vm.createContext(sandbox);
  vm.runInContext(fs.readFileSync(path, 'utf8'), sandbox, { filename: path });
  return sandbox;
}

const tick = async () => { for (let i = 0; i < 5; i++) await new Promise(resolve => setImmediate(resolve)); };

async function oneOnOne() {
  const elements = {};
  const element = id => {
    if (!elements[id]) {
      const el = { id, innerHTML: '', value: '', querySelectorAll: () => [], addEventListener() {},
        classes: new Set() };
      el.classList = { toggle(cls, force) { if (force) el.classes.add(cls); else el.classes.delete(cls); } };
      elements[id] = el;
    }
    return elements[id];
  };
  let detail = {};
  const posts = [];
  const toasts = [];
  const swalConfigs = [];
  let swalResult = { isConfirmed: false };
  const messages = {
    'oneOnOne.status.requested': 'Requested', 'oneOnOne.status.scheduled': 'Scheduled',
    'oneOnOne.status.done': 'Done', 'oneOnOne.status.cancelled': 'Cancelled',
    'oneOnOne.hrOnly': 'HR only', 'oneOnOne.engineerName': 'Engineer',
    'oneOnOne.counterpart': 'Counterpart', 'oneOnOne.dates': 'Candidate dates',
    'oneOnOne.status': 'Status', 'oneOnOne.record': 'Record',
    'oneOnOne.cancelReason': 'Cancellation reason',
    'error.oneOnOne.cancelReasonRequired': 'Enter a cancellation reason',
    'oneOnOne.toast.cancelled': '1-on-1 cancelled',
    'common.page.info': 'Showing {1}-{2} of {0}', 'common.detail': 'Detail'
  };
  const sandbox = run({
    console,
    document: {
      addEventListener() {}, getElementById: element, querySelectorAll: () => []
    },
    bootstrap: { Modal: { getOrCreateInstance: () => ({ show() {} }) } },
    Swal: { fire(config) { swalConfigs.push(config); return Promise.resolve(swalResult); } },
    SES: { pagination: { infoText: (total, start, end) => (total > 0 ? [total, start, end].join('/') : 'zero') },
      escapeHtml, i18n: { t: translator(messages) },
      toast: { success: m => toasts.push(['success', m]), error: m => toasts.push(['error', m]) },
      api: {
        get: url => Promise.resolve(url === '/api/one-on-ones'
          ? { current: 1, size: 10, total: 0, records: [] } : detail),
        post: (url, payload) => { posts.push([url, payload]); return Promise.resolve({}); }
      }
    }
  }, 'src/main/resources/static/js/modules/one-on-one-management.js');

  // #675: 一覧の状態とHR限定が英語になる（DB値の日本語をそのまま出さない）。
  sandbox.render([{ id: 1, engineerName: 'A', counterpartName: 'B', candidateDates: [],
    status: '日程確定', privateNoteRef: '9' }]);
  assert.ok(element('oneonone-body').innerHTML.includes('>Scheduled<'));
  assert.ok(element('oneonone-body').innerHTML.includes('>HR only<'));
  assert.ok(!element('oneonone-body').innerHTML.includes('日程確定'));
  // #1151: 機密相談を保存できない行だけなら見出し列も隠す。保存できる行があれば出す。
  assert.ok(element('oneonone-private-note-header').classes.has('d-none'),
    '保存できない人には機密相談の列見出しを出さない');
  sandbox.render([{ id: 2, engineerName: 'A', counterpartName: 'B', candidateDates: [],
    status: '日程確定', privateNoteRef: '9', canEditPrivateNote: true }]);
  assert.ok(!element('oneonone-private-note-header').classes.has('d-none'),
    '保存できる人には機密相談の列見出しを出す');

  // #519・#675: 取消済の詳細に取消ボタンは無く、見出し・状態・理由が英語で出る。
  detail = { id: 1, engineerName: 'A', counterpartName: 'B', candidateDates: ['2026-12-20'],
    status: '取消', cancellationReason: 'Schedule conflict' };
  sandbox.openDetail(1);
  await tick();
  let html = element('detail-body').innerHTML;
  for (const label of ['Engineer', 'Counterpart', 'Candidate dates', 'Status', 'Record',
      'Cancelled', 'Cancellation reason', 'Schedule conflict']) {
    assert.ok(html.includes(label), label + ' が詳細に出る');
  }
  assert.ok(!html.includes('id="btn-cancel"'), '取消済に取消ボタンを出さない');

  detail = { ...detail, status: '実施済', cancellationReason: null };
  sandbox.openDetail(1);
  await tick();
  assert.ok(!element('detail-body').innerHTML.includes('id="btn-cancel"'), '実施済にも出さない');

  detail = { ...detail, status: '日程確定' };
  sandbox.openDetail(1);
  await tick();
  assert.ok(element('detail-body').innerHTML.includes('id="btn-cancel"'));

  // 確認を閉じたら送信しない。空の理由は入力時点で拒否し、入力した理由はtrimして送る。
  swalResult = { isConfirmed: false };
  await sandbox.confirmCancelOneOnOne(1);
  assert.strictEqual(posts.length, 0);
  const config = swalConfigs[swalConfigs.length - 1];
  assert.strictEqual(config.input, 'textarea');
  assert.strictEqual(config.inputValidator('  '), 'Enter a cancellation reason');
  assert.strictEqual(config.inputValidator('reason'), undefined);
  swalResult = { isConfirmed: true, value: '  Schedule conflict  ' };
  await sandbox.confirmCancelOneOnOne(1);
  await tick();
  assert.strictEqual(posts.length, 1);
  assert.strictEqual(posts[0][0], '/api/one-on-ones/1/cancel');
  assert.strictEqual(posts[0][1].reason, 'Schedule conflict');
  assert.ok(toasts.some(t => t[0] === 'success' && t[1] === '1-on-1 cancelled'));
}

async function workRecord() {
  const documentStub = {};
  const $ = arg => (arg === documentStub ? { ready() {} } : {});
  const calls = [];
  const toasts = [];
  const configs = [];
  let swalResult = { isConfirmed: false };
  let fetchResult = { code: 200 };
  let reloads = 0;
  const messages = {
    'workRecord.toast.approved': 'Approved', 'workRecord.toast.rejected': 'Returned',
    'error.workRecord.rejectCommentRequired': 'Comment required',
    'common.msg.networkError': 'Network error', 'common.msg.saveFail': 'Save failed'
  };
  const sandbox = run({
    console, $, document: documentStub,
    alert: () => { throw new Error('window.alert を使わない'); },
    prompt: () => { throw new Error('window.prompt を使わない'); },
    Swal: { fire(config) { configs.push(config); return Promise.resolve(swalResult); } },
    Toast: { success: m => toasts.push(['success', m]), error: m => toasts.push(['error', m]) },
    fetch: (url, options) => {
      calls.push([url, options]);
      return fetchResult instanceof Error
        ? Promise.reject(fetchResult)
        : Promise.resolve({ json: () => Promise.resolve(fetchResult) });
    },
    SES: { escapeHtml, i18n: { t: translator(messages) }, csrf: { header: () => ({}) } }
  }, 'src/main/resources/static/js/modules/work-record.js');
  sandbox.loadWorkRecords = () => { reloads++; };

  // #665: 承認は確認を閉じたら送信せず、確認したら成功トーストと再読込を行う。
  await sandbox.approveWorkRecord(7);
  assert.strictEqual(calls.length, 0, '確認なしで承認しない');
  swalResult = { isConfirmed: true };
  await sandbox.approveWorkRecord(7);
  assert.strictEqual(calls[0][0], '/api/work-records/7/approve');
  assert.deepStrictEqual(toasts.pop(), ['success', 'Approved']);
  assert.strictEqual(reloads, 1);

  // 差戻しはSweetAlertの必須コメント入力で、業務エラーはトーストに出す。
  fetchResult = { code: 409, message: 'Already changed' };
  swalResult = { isConfirmed: true, value: '  Fix hours  ' };
  await sandbox.rejectWorkRecord(7);
  const config = configs[configs.length - 1];
  assert.strictEqual(config.input, 'textarea');
  assert.strictEqual(config.inputAttributes.maxlength, 500);
  assert.strictEqual(config.inputValidator(' '), 'Comment required');
  assert.strictEqual(JSON.parse(calls[1][1].body).comment, 'Fix hours');
  assert.deepStrictEqual(toasts.pop(), ['error', 'Already changed']);
  assert.strictEqual(reloads, 1, '失敗時は再読込でエラーを隠さない');

  fetchResult = new Error('offline');
  await sandbox.approveWorkRecord(7);
  assert.deepStrictEqual(toasts.pop(), ['error', 'Network error']);
}

function invoice() {
  const sandbox = run({
    console, document: { addEventListener() {} }, window: {},
    SES: { escapeHtml, i18n: { t: translator({ 'common.page.info': 'Showing {1}-{2} of {0}' }) },
      pagination: { infoText: (total, start, end) => `Showing ${start}-${end} of ${total}` },
      // #1673: common.js の SES.errorText と同じ作法。
      errorText: (e, fb, net) => typeof e === 'string' && e ? e : (e && (e.networkError || e.name === 'TypeError' || e.name === 'SyntaxError') ? (net || 'error.networkCheck') : ((e && e.message) || fb || 'error.processFailed')) }
  }, 'src/main/resources/static/js/modules/invoice.js');
  // #669: 件数は表示中の範囲で数え、最終ページ・0件でも範囲が逆転しない。
  assert.strictEqual(sandbox.invoicePaginationInfo(
    { total: 482, current: 1, size: 20, records: Array(20) }), 'Showing 1-20 of 482');
  assert.strictEqual(sandbox.invoicePaginationInfo(
    { total: 482, current: 25, size: 20, records: Array(2) }), 'Showing 481-482 of 482');
  assert.strictEqual(sandbox.invoicePaginationInfo(
    { total: 0, current: 1, size: 20, records: [] }), 'Showing 0-0 of 0');
}

async function contract() {
  const elements = {};
  let shownHandler = null;
  const element = selector => {
    if (!elements[selector]) {
      elements[selector] = {
        selector, value: '', props: {}, visible: null, length: 0, 0: { reset() {} },
        val(v) { if (v === undefined) return this.value; this.value = v; return this; },
        prop(name, v) { this.props[name] = v; return this; },
        toggle(show) { this.visible = show; return this; },
        show() { this.visible = true; return this; },
        hide() { this.visible = false; return this; },
        is() { return false; }, find() { return { length: 0 }; },
        on(event, handler) { if (event === 'shown.bs.modal') shownHandler = handler; return this; },
        empty() { return this; }, append() { return this; }, html() { return this; },
        text() { return this; }, attr() { return this; },
        addClass() { return this; }, removeClass() { return this; }
      };
    }
    return elements[selector];
  };
  const form = {
    applyFromMonth: { value: '2027-01' }, sellingPrice: { value: '800000' },
    costPrice: { value: '600000' }, reason: { value: '' }, reset() {}
  };
  const documentStub = {
    getElementById: id => id === 'priceRevForm' ? form
      : { id, classList: { add() {}, remove() {} } },
    querySelector: () => ({ innerHTML: '', appendChild() {} })
  };
  const $ = arg => {
    if (typeof arg === 'function') { arg(); return {}; }
    return arg === documentStub ? { ready() {}, on() {} } : element(String(arg));
  };
  $.get = () => Promise.resolve({ code: 200, data: [] });
  $.ajax = () => {};
  let modalShown = 0;
  function Modal() { return { show() { modalShown++; } }; }
  Modal.getInstance = () => ({ hide() {} });
  Modal.getOrCreateInstance = () => ({ show() {} });
  const toasts = [];
  const fetches = [];
  const messages = {
    'contract.contractType.quasiMandate': 'Quasi-mandate',
    'contract.contractType.contract': 'Contract Work',
    'contract.contractType.dispatch': 'Dispatch',
    'js.contract.type.quasi': 'Quasi-Mandate',
    'common.msg.saveFail': 'Save failed', 'common.msg.networkError': 'Network error',
    'contract.priceRevision.deleteConfirm': 'Delete the revision from {0}?',
    'common.deleteConfirmTitle': 'Delete confirmation', 'common.delete': 'Delete'
  };
  // #1745: 削除は SES.util.confirm（SweetAlert2）を通る。取消時は callback を呼ばない
  const confirmCalls = [];
  let confirmAccepted = true;
  const sandbox = {
    console, $, document: documentStub, URLSearchParams, window: { location: { search: '' } },
    bootstrap: { Modal },
    alert: () => { throw new Error('window.alert を使わない'); },
    Toast: { success: m => toasts.push(['success', m]), error: m => toasts.push(['error', m]) },
    fetch: (url, options) => {
      fetches.push([url, options && options.method]);
      const data = options && options.method === 'POST' ? { code: 403, message: 'No cost permission' }
        : options && options.method === 'DELETE' ? { code: 409, message: 'Already applied' }
        : { code: 200, data: [] };
      return Promise.resolve({ json: () => Promise.resolve(data) });
    },
    SES: {
      escapeHtml, i18n: { t: translator(messages) }, csrf: { header: () => ({}) },
      toast: { success() {}, error() {} },
      util: { consumeNewActionParam: () => false,
        confirm: (message, onConfirm, options) => {
          confirmCalls.push([message, options]);
          if (confirmAccepted) onConfirm();
        } }
    }
  };
  run(sandbox, 'src/main/resources/static/js/modules/contract.js');
  vm.runInContext(fs.readFileSync('src/main/resources/static/js/modules/contract-price-revision.js', 'utf8'),
    sandbox, { filename: 'contract-price-revision.js' });

  // #671: 3種別とも変換し、未知の値は隠さない。
  assert.strictEqual(sandbox.contractTypeLabel('準委任'), 'Quasi-mandate');
  assert.strictEqual(sandbox.contractTypeLabel('請負'), 'Contract Work');
  assert.strictEqual(sandbox.contractTypeLabel('派遣'), 'Dispatch');
  assert.strictEqual(sandbox.contractTypeLabel('その他'), 'その他');
  assert.strictEqual(sandbox.contractTypeLabel(null), 'Quasi-Mandate');

  // #684: shown.bs.modal の時点で権限なしなら改定エリアもモーダルも出さない。
  element('#cont-id').value = '10';
  sandbox.window.contractCanViewCost = false;
  shownHandler();
  await tick();
  assert.strictEqual(element('#priceRevisionArea').visible, false);
  sandbox.openPriceRevisionModal();
  assert.strictEqual(modalShown, 0);

  sandbox.window.contractCanViewCost = true;
  shownHandler();
  await tick();
  assert.strictEqual(element('#priceRevisionArea').visible, true);
  sandbox.openPriceRevisionModal();
  assert.strictEqual(modalShown, 1);

  // 万一の403・競合も画面内トーストで出す。
  await sandbox.submitPriceRevision();
  assert.deepStrictEqual(toasts.pop(), ['error', 'No cost permission']);
  // 確認を取り消したら DELETE を送らない（確認の文言・ボタンも対象月を出す）
  confirmAccepted = false;
  const fetchesBeforeCancel = fetches.length;
  sandbox.deletePriceRevision(10, '2027-01');
  await tick();
  assert.strictEqual(fetches.length, fetchesBeforeCancel, '取消時は API を呼ばない');
  const lastConfirm = confirmCalls[confirmCalls.length - 1];
  assert.strictEqual(lastConfirm[0], 'Delete the revision from 2027-01?');
  assert.strictEqual(lastConfirm[1].title, 'Delete confirmation');
  assert.strictEqual(lastConfirm[1].confirmButtonText, 'Delete');
  assert.strictEqual(lastConfirm[1].confirmButtonColor, '#dc3545');
  // 確認したら確定側（deletePriceRevisionConfirmed）が DELETE を送り、競合はトーストで出す
  confirmAccepted = true;
  sandbox.deletePriceRevision(10, '2027-01');
  await tick();
  assert.deepStrictEqual(toasts.pop(), ['error', 'Already applied']);
  assert.ok(fetches.some(call => call[1] === 'DELETE'));
}

async function main() {
  await oneOnOne();
  await workRecord();
  invoice();
  await contract();
  console.log('browser QA group C JS: OK');
}

main().catch(err => { console.error(err); process.exit(1); });
