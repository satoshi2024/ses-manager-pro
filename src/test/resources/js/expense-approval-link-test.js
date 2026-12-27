const fs = require('fs');
const vm = require('vm');
const assert = require('assert');
const elements = {};
function fakeEl(id) {
  if (!elements[id]) elements[id] = { id, innerHTML: '', textContent: '', value: '', children: [],
    appendChild(c) { this.children.push(c); }, querySelectorAll() { return []; }, addEventListener() {} };
  return elements[id];
}
const sandbox = { console,
  document: { addEventListener() {}, getElementById: fakeEl, createElement() { return { innerHTML: '' }; } },
  SES: { escapeHtml: s => String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;'),
    i18n: { t: (k, fb) => fb || k }, api: { get: () => Promise.resolve({}) },
    util: { formatCurrency: v => String(v) } } };
vm.createContext(sandbox);
vm.runInContext(fs.readFileSync('src/main/resources/static/js/modules/expense-management.js', 'utf8'), sandbox);
sandbox.renderExpenses([
  { id: 1, expenseNo: 'EXP-1', engineerName: 'A', expenseDate: '2026-08-01', category: '交通費', amount: 100,
    status: '申請中', approvalStatus: 'in_review', approvalRequestId: 42, approvalViewable: true },
  { id: 2, expenseNo: 'EXP-2', engineerName: 'B', expenseDate: '2026-08-01', category: '交通費', amount: 100,
    status: '下書き', approvalStatus: null, approvalRequestId: null },
  // #1506: 承認詳細を開けない人・判定が無い応答にはリンクを出さない。状態と詳細ボタンは出す。
  { id: 3, expenseNo: 'EXP-3', engineerName: 'C', expenseDate: '2026-08-01', category: '交通費', amount: 100,
    status: '申請中', approvalStatus: 'returned', approvalRequestId: 43, approvalViewable: false },
  { id: 4, expenseNo: 'EXP-4', engineerName: 'D', expenseDate: '2026-08-01', category: '交通費', amount: 100,
    status: '申請中', approvalStatus: 'in_review', approvalRequestId: 44 }
]);
assert(elements['expense-table-body'].children[0].innerHTML.includes('/approval/requests/42'));
assert(!elements['expense-table-body'].children[1].innerHTML.includes('/approval/requests/'));
[2, 3].forEach(i => {
  const html = elements['expense-table-body'].children[i].innerHTML;
  assert(!html.includes('/approval/requests/'), html);
  assert(html.includes('data-action="detail"'), html);
});
assert(elements['expense-table-body'].children[2].innerHTML.includes('差戻し'));
console.log('ok');
