const fs = require('fs');
const vm = require('vm');
const assert = require('assert');

// --- 共通 helper: SES.api.download が SES.download へ委譲して実際にDLする（#607 / #580 同根） ---
(async () => {
  const noop = function () {};
  const jquery = function () { return { length: 0, on: noop, val: noop, find: noop }; };
  jquery.ajaxSetup = noop;
  const anchors = [];
  const fetched = [];
  const sandbox = {
    console, setTimeout, clearTimeout, setInterval: noop,
    window: { SES_MESSAGES: {}, addEventListener: noop, location: { href: '' } },
    document: {
      addEventListener: noop, querySelectorAll: () => [], getElementById: () => null,
      createElement: () => {
        const a = { href: '', download: '', clicked: false, click() { this.clicked = true; }, remove() {} };
        anchors.push(a);
        return a;
      },
      body: { appendChild: noop }
    },
    $: jquery, jQuery: jquery,
    URL: Object.assign(function () {}, {
      createObjectURL: () => 'blob:receipt', revokeObjectURL: noop
    }),
    fetch: (url) => {
      fetched.push(url);
      return Promise.resolve({
        ok: true, redirected: false, url,
        headers: { get: (h) => h.toLowerCase() === 'content-disposition'
          ? "attachment; filename*=UTF-8''receipt.pdf" : 'application/pdf' },
        blob: () => Promise.resolve({})
      });
    }
  };
  sandbox.globalThis = sandbox;
  vm.createContext(sandbox);
  vm.runInContext(fs.readFileSync('src/main/resources/static/js/common.js', 'utf8')
    + '\n;globalThis.__SES = SES;', sandbox, { filename: 'common.js' });
  const SES = sandbox.__SES;
  assert.strictEqual(typeof SES.api.download, 'function', 'SES.api.download must exist');
  const ok = await SES.api.download('/api/documents/1/versions/2/download', 'receipt.pdf');
  assert.strictEqual(ok, true);
  assert.deepStrictEqual(fetched, ['/api/documents/1/versions/2/download']);
  assert.strictEqual(anchors.length, 1);
  assert.strictEqual(anchors[0].download, 'receipt.pdf');
  assert.strictEqual(anchors[0].clicked, true);

  // --- 一覧レイアウト: 長文でも要員名・科目・領収書ボタンが縦崩れしないクラスを持つ ---
  const elements = {};
  const fakeEl = (id) => elements[id] || (elements[id] = {
    id, innerHTML: '', textContent: '', value: '', children: [],
    appendChild(c) { this.children.push(c); }, querySelectorAll: () => [], addEventListener() {}
  });
  const sb2 = {
    console,
    document: { addEventListener() {}, getElementById: fakeEl, createElement: () => ({ innerHTML: '' }) },
    SES: {
      escapeHtml: s => String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;'),
      i18n: { t: (k, fb) => (Array.isArray(fb) ? k : (fb || k)) },
      api: { get: () => Promise.resolve({}) },
      util: { formatCurrency: v => '¥' + v },
      pagination: { infoText: (total, start, end) => (total > 0 ? [total, start, end].join('/') : 'zero'), pageRange: () => [1] }
    }
  };
  vm.createContext(sb2);
  vm.runInContext(fs.readFileSync('src/main/resources/static/js/modules/expense-management.js', 'utf8'), sb2);
  const longText = 'あ'.repeat(1000);
  sb2.renderExpenses([{
    id: 1, expenseNo: 'EX-1', engineerName: '山本 麻衣', expenseDate: '2026-12-01', category: '交通費',
    description: longText, amount: 100, status: '申請中', receiptDocumentId: 5, receiptVersionNo: 1
  }]);
  const html = elements['expense-table-body'].children[0].innerHTML;
  assert(html.includes('btn btn-sm btn-outline-info text-nowrap'), html);
  assert(html.includes('<td class="text-nowrap">山本 麻衣</td>'), html);
  assert(html.includes('text-truncate') && html.includes('max-width: 320px'), html);
  assert(html.includes('title="' + longText + '"'), 'full description stays available via title');
  console.log('ok');
})().catch(e => { console.error(e); process.exit(1); });
