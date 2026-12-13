const fs = require('fs');
const vm = require('vm');
const assert = require('assert');
const labels = {
  'servicedesk.status.inProgress': '対応中',
  'servicedesk.status.waitingCustomer': '顧客確認待ち',
  'servicedesk.timeline.created': '新規起票',
  'servicedesk.timeline.statusChange': 'ステータス変更: {0} → {1}'
};
const sandbox = {
  console, $: () => ({ length: 0 }),
  SES: {
    i18n: {
      t: (k, ...args) => (labels[k] || k).replace(/\{(\d+)\}/g, (m, i) => args[Number(i)])
    }
  }
};
vm.createContext(sandbox);
vm.runInContext(fs.readFileSync('src/main/resources/static/js/modules/service-desk.js', 'utf8'), sandbox);

// 状態変更の理由メモがタイムラインに時系列で混ざる（#336）。
const items = sandbox.timelineItems(
  [{ commentText: '返信', createdAt: '2026-12-13T10:05:00' }],
  [
    { fromStatus: null, toStatus: 'RECEIVED', reason: '新規起票', createdAt: '2026-12-13T10:00:00' },
    { fromStatus: 'IN_PROGRESS', toStatus: 'WAITING_CUSTOMER', reason: 'QA9-顧客に確認中', createdAt: '2026-12-13T10:10:00' }
  ]);
assert.deepStrictEqual(items.map((i) => i.kind), ['stateEvent', 'comment', 'stateEvent']);
assert.strictEqual(items[2].event.reason, 'QA9-顧客に確認中');
// 見出しは表示名で、内部コードを出さない。
assert.strictEqual(sandbox.stateEventLabel(items[2].event), 'ステータス変更: 対応中 → 顧客確認待ち');
assert.strictEqual(sandbox.stateEventLabel(items[0].event), '新規起票');
console.log('ok');
