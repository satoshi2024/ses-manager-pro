const fs = require('fs');
const vm = require('vm');
const assert = require('assert');
const elements = {};
function fakeEl(id) {
  if (!elements[id]) elements[id] = { id, innerHTML: '', textContent: '', value: '', children: [],
    appendChild(c) { this.children.push(c); }, querySelectorAll() { return []; }, addEventListener() {} };
  return elements[id];
}
let pageData = null;
const sandbox = { console,
  document: { addEventListener() {}, getElementById: fakeEl, createElement() { return { innerHTML: '' }; } },
  SES: { escapeHtml: s => String(s),
    i18n: { t: (k, fb) => Array.isArray(fb) ? fb.join('/') : (fb || k) },
    api: { get: () => Promise.resolve(pageData) },
    util: { formatCurrency: v => String(v) },
    pagination: { infoText: (total, start, end) => (total > 0 ? [total, start, end].join('/') : 'zero'), pageRange: (current, pages) => {
      if (pages <= 7) return Array.from({ length: pages }, (_, i) => i + 1);
      const keep = new Set([1, 2, pages - 1, pages, current - 1, current, current + 1]);
      const sorted = [...keep].filter(p => p >= 1 && p <= pages).sort((a, b) => a - b);
      const out = [];
      sorted.forEach((p, i) => { if (i > 0 && p - sorted[i - 1] > 1) out.push('...'); out.push(p); });
      return out;
    } } } };
vm.createContext(sandbox);
vm.runInContext(fs.readFileSync('src/main/resources/static/js/modules/expense-management.js', 'utf8'), sandbox);

async function main() {
  // 0件ではページ番号ボタンを出さない
  pageData = { current: 1, size: 10, total: 0, records: [] };
  sandbox.loadExpenses(1);
  await new Promise(r => setImmediate(r));
  assert.strictEqual(elements['expense-pagination'].innerHTML, '');
  assert.strictEqual(elements['expense-page-info'].textContent, 'zero');

  // 1ページのみでも出さない
  pageData = { current: 1, size: 10, total: 3, records: [] };
  sandbox.loadExpenses(1);
  await new Promise(r => setImmediate(r));
  assert.strictEqual(elements['expense-pagination'].innerHTML, '');

  // ページ数が多い場合は省略記号で間引く
  pageData = { current: 10, size: 10, total: 200, records: [] };
  sandbox.loadExpenses(10);
  await new Promise(r => setImmediate(r));
  const html = elements['expense-pagination'].innerHTML;
  assert(html.includes('...'), html);
  assert(html.includes('data-page="1"') && html.includes('data-page="10"') && html.includes('data-page="20"'), html);
  assert(!html.includes('data-page="5"'), html);
  console.log('ok');
}
main().catch(e => { console.error(e); process.exit(1); });
