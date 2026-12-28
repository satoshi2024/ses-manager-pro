const fs = require('fs');
const vm = require('vm');
const assert = require('assert');
const labels = {
  'my.expense.category.transport': 'Transportation',
  'my.expense.category.reimbursement': 'Reimbursement',
  'my.expense.category.training': 'Training'
};
const elements = {};
function fakeEl(id) {
  if (!elements[id]) {
    elements[id] = {
      id, innerHTML: '', textContent: '', value: '', children: [],
      appendChild(child) { this.children.push(child); },
      querySelectorAll() { return []; },
      addEventListener() {}
    };
  }
  return elements[id];
}
let detailRow = null;
const sandbox = {
  console,
  document: {
    addEventListener() {},
    getElementById: fakeEl,
    createElement() { return { innerHTML: '' }; }
  },
  bootstrap: { Modal: { getOrCreateInstance() { return { show() {} }; } } },
  SES: {
    escapeHtml: s => String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;'),
    i18n: { t: (k, fb) => labels[k] || (Array.isArray(fb) ? k : (fb || k)) },
    api: { get: () => Promise.resolve(detailRow) },
    util: { formatCurrency: v => '¥' + v },
    pagination: { infoText: (total, start, end) => (total > 0 ? [total, start, end].join('/') : 'zero'), pageRange: () => [1] }
  }
};
vm.createContext(sandbox);
vm.runInContext(fs.readFileSync('src/main/resources/static/js/modules/expense-management.js', 'utf8'), sandbox);

// #606: 一覧の科目が表示言語（英語）で出る。未知の科目はそのまま、空は '-'
assert.strictEqual(sandbox.expenseCategoryLabel('交通費'), 'Transportation');
assert.strictEqual(sandbox.expenseCategoryLabel('研修費'), 'Training');
assert.strictEqual(sandbox.expenseCategoryLabel('立替経費'), 'Reimbursement');
assert.strictEqual(sandbox.expenseCategoryLabel('その他'), 'その他');
assert.strictEqual(sandbox.expenseCategoryLabel(null), '-');
sandbox.renderExpenses([{
  id: 1, expenseNo: 'EX-1', engineerName: 'A', expenseDate: '2026-12-01', category: '交通費',
  description: 'x', amount: 100, status: '申請中'
}]);
const rowHtml = elements['expense-table-body'].children[0].innerHTML;
assert(rowHtml.includes('Transportation') && !rowHtml.includes('>交通費<'), rowHtml);

// #606: 詳細モーダルの科目も表示言語で出る
detailRow = {
  id: 1, expenseNo: 'EX-1', engineerName: 'A', expenseDate: '2026-12-01', category: '研修費',
  amount: 100, description: 'x', status: '申請中'
};
sandbox.openExpenseDetail(1);
setImmediate(() => {
  assert.strictEqual(elements['expense-detail-category'].textContent, 'Training');
  console.log('ok');
});
