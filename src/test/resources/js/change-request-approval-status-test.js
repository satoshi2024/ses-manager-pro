const fs = require('fs'); const vm = require('vm'); const assert = require('assert');
const labels = { 'approval.status.approved': '承認済み', 'approval.status.inReview': '承認待ち' };
const sandbox = { console, document: { addEventListener: () => {}, getElementById: () => null },
  SES: { escapeHtml: s => String(s), i18n: { t: (k, fb) => labels[k] || fb || k }, api: { get: () => Promise.resolve({}) }, util: {} } };
vm.createContext(sandbox);
vm.runInContext(fs.readFileSync('src/main/resources/static/js/modules/engineer-change-requests.js', 'utf8'), sandbox);
assert.strictEqual(sandbox.approvalStatusLabel('approved'), '承認済み');
assert.strictEqual(sandbox.approvalStatusLabel('in_review'), '承認待ち');
assert.strictEqual(sandbox.approvalStatusLabel(null), '—');
assert.strictEqual(sandbox.approvalStatusLabel('unknown_x'), 'unknown_x');
console.log('ok');
