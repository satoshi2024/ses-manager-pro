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
    status: '申請中', approvalStatus: 'in_review', approvalRequestId: 42 },
  { id: 2, expenseNo: 'EXP-2', engineerName: 'B', expenseDate: '2026-08-01', category: '交通費', amount: 100,
    status: '下書き', approvalStatus: null, approvalRequestId: null }
]);
assert(elements['expense-table-body'].children[0].innerHTML.includes('/approval/requests/42'));
assert(!elements['expense-table-body'].children[1].innerHTML.includes('/approval/requests/'));
console.log('ok');
