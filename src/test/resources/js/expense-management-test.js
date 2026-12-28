const fs = require('fs');
const vm = require('vm');
const assert = require('assert');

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
let modalShown = false;
const sandbox = {
  console,
  document: {
    addEventListener() {},
    getElementById: fakeEl,
    createElement() { return { innerHTML: '' }; }
  },
  bootstrap: { Modal: { getOrCreateInstance() { return { show() { modalShown = true; } }; } } },
  SES: {
    escapeHtml: s => String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;'),
    i18n: { t: (k, fb) => (Array.isArray(fb) ? k : (fb || k)) },
    api: { get: () => Promise.resolve(detailRow) },
    util: { formatCurrency: v => '¥' + Number(v).toLocaleString('ja-JP') },
    pagination: { infoText: (total, start, end) => (total > 0 ? [total, start, end].join('/') : 'zero'), pageRange: (current, pages) => {
      if (pages <= 7) return Array.from({ length: pages }, (_, i) => i + 1);
      const keep = new Set([1, 2, pages - 1, pages, current - 1, current, current + 1]);
      const sorted = [...keep].filter(p => p >= 1 && p <= pages).sort((a, b) => a - b);
      const out = [];
      sorted.forEach((p, i) => { if (i > 0 && p - sorted[i - 1] > 1) out.push('...'); out.push(p); });
      return out;
    } }
  }
};
vm.createContext(sandbox);
vm.runInContext(fs.readFileSync('src/main/resources/static/js/modules/expense-management.js', 'utf8'), sandbox);

// #395: 一覧に理由・内容と詳細ボタンが出る（HTMLはescapeされる）
sandbox.renderExpenses([{
  id: 11, expenseNo: 'EXP-1', engineerName: '山田', expenseDate: '2026-08-01', category: '交通費',
  description: '顧客<訪問>', amount: 1200, status: '申請中', approvalStatus: 'in_review', approvalRequestId: 99
}]);
const rowHtml = elements['expense-table-body'].children[0].innerHTML;
assert(rowHtml.includes('顧客&lt;訪問&gt;'), rowHtml);
assert(rowHtml.includes('data-action="detail"') && rowHtml.includes('data-id="11"'), rowHtml);

// #395: 詳細モーダルに申請内容・関連顧客/案件・支払日時・関連承認リンクが出る
detailRow = {
  id: 11, expenseNo: 'EXP-1', engineerName: '山田', expenseDate: '2026-08-01', category: '交通費',
  amount: 1200, description: '顧客訪問', customerName: '顧客A', projectName: '案件B',
  status: '支払済', approvalStatus: 'approved', approvalRequestId: 99, approvalViewable: true,
  paidAt: '2026-08-20T10:30:00', createdAt: '2026-08-02T09:00:00'
};
sandbox.openExpenseDetail(11);
setImmediate(() => {
  assert.strictEqual(elements['expense-detail-engineer'].textContent, '山田');
  assert.strictEqual(elements['expense-detail-description'].textContent, '顧客訪問');
  assert.strictEqual(elements['expense-detail-customer'].textContent, '顧客A');
  assert.strictEqual(elements['expense-detail-project'].textContent, '案件B');
  assert.strictEqual(elements['expense-detail-paid-at'].textContent, '2026-08-20 10:30');
  assert(elements['expense-detail-approval'].innerHTML.includes('/approval/requests/99'),
    elements['expense-detail-approval'].innerHTML);
  assert(modalShown);
  // #1506: 承認詳細を開けない人・判定が無い応答では関連承認は「-」。状態は従来どおり出る。
  detailRow = { ...detailRow, status: '申請中', approvalStatus: 'rejected', approvalViewable: false };
  sandbox.openExpenseDetail(11);
  setImmediate(() => {
    assert.strictEqual(elements['expense-detail-approval'].innerHTML, '-');
    assert.strictEqual(elements['expense-detail-status'].textContent, '却下');
    const { approvalViewable, ...unset } = detailRow;
    detailRow = unset;
    elements['expense-detail-approval'].innerHTML = '';
    sandbox.openExpenseDetail(11);
    setImmediate(() => {
      assert.strictEqual(elements['expense-detail-approval'].innerHTML, '-');
      console.log('ok');
    });
  });
});
