const fs = require('fs');
const vm = require('vm');
const assert = require('assert');
const labels = {
  'servicedesk.status.received': '受付',
  'servicedesk.status.inProgress': '対応中',
  'servicedesk.status.waitingCustomer': '顧客確認待ち',
  'servicedesk.status.resolved': '解決',
  'servicedesk.status.closed': '終了'
};
const sandbox = { console, $: () => ({ length: 0 }), SES: { i18n: { t: (k) => labels[k] || k } } };
vm.createContext(sandbox);
vm.runInContext(fs.readFileSync('src/main/resources/static/js/modules/service-desk.js', 'utf8'), sandbox);
// バッジは表示名だけ（内部コード併記なし、#340）。絞り込みと同じ表示名になる。
for (const [code, label] of Object.entries({
  RECEIVED: '受付', IN_PROGRESS: '対応中', WAITING_CUSTOMER: '顧客確認待ち', RESOLVED: '解決', CLOSED: '終了'
})) {
  const badge = sandbox.getStatusBadge(code);
  assert(badge.includes('>' + label + '</span>'), badge);
  assert(!badge.includes('('), badge);
  assert.strictEqual(sandbox.statusLabel(code), label);
}
console.log('ok');
