const fs = require('fs');
const vm = require('vm');
const assert = require('assert');
const labels = {
  'changeRequest.status.draft': 'Draft',
  'changeRequest.status.applied': 'Pending approval',
  'changeRequest.status.approved': 'Approved',
  'changeRequest.status.reflected': 'Applied',
  'changeRequest.status.returned': 'Returned',
  'changeRequest.status.withdrawn': 'Withdrawn',
  'changeRequest.status.rejected': 'Rejected',
  'changeRequest.status.conflict': 'Conflict'
};
const sandbox = {
  console,
  document: { addEventListener: () => {}, getElementById: () => null },
  SES: {
    escapeHtml: s => String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;'),
    i18n: { t: (k, fb) => labels[k] || fb || k },
    api: { get: () => Promise.resolve({}) },
    util: {}
  }
};
vm.createContext(sandbox);
vm.runInContext(fs.readFileSync('src/main/resources/static/js/modules/engineer-change-requests.js', 'utf8'), sandbox);
// #611: 状態バッジが表示言語（英語）で出る。未知の状態はそのまま。
for (const [ja, en] of [['下書き', 'Draft'], ['申請中', 'Pending approval'], ['承認済', 'Approved'],
    ['反映済', 'Applied'], ['差戻し', 'Returned'], ['取下げ', 'Withdrawn'], ['却下', 'Rejected'],
    ['競合', 'Conflict']]) {
  const html = sandbox.changeRequestStatusBadge(ja);
  assert(html.includes('>' + en + '<'), html);
  assert(!html.includes(ja), html);
}
assert(sandbox.changeRequestStatusBadge('未知').includes('未知'));
assert(sandbox.changeRequestStatusBadge(null).includes('>-<'));
console.log('ok');
