// #641 1on1候補日5件 / #644 残数の申請中併記 / #645 却下・取下げ経費 / #646 取消申請中の表示を Node で確認する。
const fs = require('fs');
const vm = require('vm');
const assert = require('assert');

function makeSandbox() {
  const elements = {};
  const fakeEl = id => {
    if (!elements[id]) {
      elements[id] = {
        id, innerHTML: '', textContent: '', value: '', children: [],
        appendChild(child) { this.children.push(child); },
        querySelectorAll() { return []; },
        addEventListener() {}
      };
    }
    return elements[id];
  };
  const sandbox = {
    console,
    document: { addEventListener() {}, getElementById: fakeEl, createElement() { return { innerHTML: '' }; } },
    bootstrap: { Modal: { getInstance() { return { hide() {} }; }, getOrCreateInstance() { return { show() {} }; } } },
    Toast: { success() {}, error() {} },
    URLSearchParams, window: { location: { search: '' } },
    SES: {
      toast: { error: message => { throw new Error('想定外のエラー表示: ' + message); }, success() {} },
      escapeHtml: s => String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;'),
      i18n: { t: (k, ...args) => {
        if (k === 'leave.balance.pending') {
          return '申請中' + args[0][0] + '・利用可能' + args[0][1];
        }
        return typeof args[args.length - 1] === 'string' ? args[args.length - 1] : k;
      } },
      api: { get: () => Promise.resolve({ records: [], pages: 1, total: 0 }), post: () => Promise.resolve({}) },
      // #1192: leave-my.js の showError が未紐付け判定に使う（common.js の SES.myNotLinked）。
      // 上の i18n 代替は既定文言が無いキーではキー自体を返すため、判定もキーとの一致で行う。
      myNotLinked: {
        shown: false,
        isMessage(message) {
          if (!message) return false;
          return message === 'error.my.notLinked'
            || message === 'error.attendance.notLinked'
            || message === '要員アカウントが紐付けられていません';
        },
        show() { this.shown = true; }
      },
      // #1673: common.js の SES.errorText と同じ作法（サーバーの理由はそのまま、通信失敗は案内文言）。
      errorText: (e, fb, net) => typeof e === 'string' && e ? e : (e && (e.networkError || e.name === 'TypeError' || e.name === 'SyntaxError') ? (net || 'error.networkCheck') : ((e && e.message) || fb || 'error.processFailed')),
      util: { formatCurrency: v => '¥' + Number(v).toLocaleString('ja-JP') }
    }
  };
  vm.createContext(sandbox);
  return { sandbox, elements, fakeEl };
}

async function main() {
  // #641: 入力欄が5つあり、5件とも申請へ送られる（案内は「最大5件」）。
  const html = fs.readFileSync('src/main/resources/templates/my-one-on-ones/index.html', 'utf8');
  [1, 2, 3, 4, 5].forEach(n => assert(html.includes(`id="candidate-${n}"`), `candidate-${n}`));
  const one = makeSandbox();
  let posted = null;
  one.sandbox.SES.api.post = (url, body) => { posted = { url, body }; return Promise.resolve({}); };
  vm.runInContext(fs.readFileSync('src/main/resources/static/js/modules/my-one-on-ones.js', 'utf8'), one.sandbox);
  one.fakeEl('oneonone-counterpart').value = '42';
  const dates = ['2027-01-04', '2027-01-05', '2027-01-06', '2027-01-07', '2027-01-08'];
  dates.forEach((d, i) => { one.fakeEl('candidate-' + (i + 1)).value = d; });
  await one.sandbox.create();
  assert.strictEqual(posted.url, '/api/my/one-on-ones');
  assert.strictEqual(JSON.stringify(posted.body.candidateDates), JSON.stringify(dates));
  // 申請後は5欄とも空になる。
  [1, 2, 3, 4, 5].forEach(n => assert.strictEqual(one.fakeEl('candidate-' + n).value, ''));

  // #645: 却下・取下げは申請中ではなくその状態で出て、編集（直して再申請）だけができる。
  const exp = makeSandbox();
  vm.runInContext(fs.readFileSync('src/main/resources/static/js/modules/my-expenses.js', 'utf8'), exp.sandbox);
  assert.strictEqual(exp.sandbox.displayStatus({ status: '申請中', approvalStatus: 'rejected' }), '却下');
  assert.strictEqual(exp.sandbox.displayStatus({ status: '申請中', approvalStatus: 'withdrawn' }), '取下げ');
  assert.strictEqual(exp.sandbox.displayStatus({ status: '申請中', approvalStatus: 'in_review' }), '申請中');
  assert.strictEqual(exp.sandbox.displayStatus({ status: '承認済', approvalStatus: 'approved' }), '承認済');
  const rejectedActions = exp.sandbox.actionCellHtml({ id: 7, status: '申請中', approvalStatus: 'rejected' });
  assert(rejectedActions.includes('data-action="edit"'), rejectedActions);
  assert(!rejectedActions.includes('data-action="submit"'), rejectedActions);
  const inReviewActions = exp.sandbox.actionCellHtml({ id: 8, status: '申請中', approvalStatus: 'in_review' });
  assert(!inReviewActions.includes('data-action="edit"'), inReviewActions);

  // #645（管理側）: 同じ導出で却下・取下げを出す。
  const mgmt = makeSandbox();
  vm.runInContext(fs.readFileSync('src/main/resources/static/js/modules/expense-management.js', 'utf8'), mgmt.sandbox);
  assert.strictEqual(mgmt.sandbox.displayStatus({ status: '申請中', approvalStatus: 'rejected' }), '却下');
  assert.strictEqual(mgmt.sandbox.displayStatus({ status: '申請中', approvalStatus: 'withdrawn' }), '取下げ');
  assert.strictEqual(mgmt.sandbox.expenseStatusBadgeClass({ status: '申請中', approvalStatus: 'rejected' }), 'status-danger');

  // #644/#646: 取消申請中はその状態で出てボタンが無く、残数には申請中と利用可能が併記される。
  const leave = makeSandbox();
  const leaveEl = id => {
    const el = leave.fakeEl(id);
    el.classList = { add() {}, remove() {} };
    el.reset = () => {};
    return el;
  };
  ['leaveApplyForm', 'leaveBody', 'leaveState', 'leaveBalance', 'leaveError'].forEach(leaveEl);
  leave.sandbox.fetch = url => Promise.resolve({
    json: () => Promise.resolve(url.includes('balance')
      ? { code: 200, data: [{ leaveType: '有給', mode: 'internal', balanceMinutes: 4800, pendingMinutes: 480 }] }
      : { code: 200, data: [
          { id: 1, leaveType: '有給', startDate: '2026-12-22', endDate: '2026-12-22', requestedMinutes: 480,
            status: '承認済', approvalStatus: 'approved', cancelApprovalStatus: 'in_review' },
          { id: 2, leaveType: '有給', startDate: '2026-12-23', endDate: '2026-12-23', requestedMinutes: 480,
            status: '承認済', approvalStatus: 'approved', cancelApprovalStatus: 'rejected' }
        ] })
  });
  vm.runInContext(fs.readFileSync('src/main/resources/static/js/modules/leave-my.js', 'utf8'), leave.sandbox);
  await new Promise(resolve => setImmediate(resolve));
  const rowsHtml = leave.elements['leaveBody'].innerHTML;
  assert(rowsHtml.includes('取消申請中'), rowsHtml);
  // 取消申請ボタンは取消が却下された2件目だけに出る。
  assert.strictEqual((rowsHtml.match(/data-action="cancel"/g) || []).length, 1, rowsHtml);
  assert(rowsHtml.includes('data-id="2"'), rowsHtml);
  const balanceHtml = leave.elements['leaveBalance'].innerHTML;
  assert(balanceHtml.includes('申請中') && balanceHtml.includes('利用可能'), balanceHtml);

  console.log('ok');
}

main().catch(error => { console.error(error); process.exit(1); });
