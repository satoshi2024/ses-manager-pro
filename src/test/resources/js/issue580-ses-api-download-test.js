// #580: SES.api.download が存在し、共通helper SES.download へ委譲して実際に取得・保存する。
const fs = require('fs');
const vm = require('vm');
const assert = require('assert');

let fetchedUrl = null;
let clickedAnchor = null;
const sandbox = {
  console,
  URL,
  setTimeout,
  fetch: async (url) => {
    fetchedUrl = url;
    return {
      ok: true,
      redirected: false,
      url,
      headers: { get: (name) => name === 'Content-Disposition'
        ? "attachment; filename*=UTF-8''receipt%20a.pdf" : 'application/pdf' },
      blob: async () => ({})
    };
  },
  document: {
    createElement: () => {
      clickedAnchor = { href: '', download: '', clicked: false,
        click() { this.clicked = true; }, remove() {} };
      return clickedAnchor;
    },
    body: { appendChild() {} },
    getElementById: () => null,
    addEventListener() {}
  },
  $: () => {}
};
sandbox.window = sandbox;
sandbox.URL.createObjectURL = () => 'blob:fake';
sandbox.URL.revokeObjectURL = () => {};
vm.createContext(sandbox);
vm.runInContext(fs.readFileSync('src/main/resources/static/js/common.js', 'utf8'), sandbox);

(async () => {
  assert.strictEqual(typeof sandbox.SES.download, 'function');
  assert.strictEqual(typeof sandbox.SES.api.download, 'function',
    'SES.api.download is not a function (#580)');
  const ok = await sandbox.SES.api.download('/api/my/expenses/1/receipt', 'receipt.pdf');
  assert.strictEqual(ok, true);
  assert.strictEqual(fetchedUrl, '/api/my/expenses/1/receipt');
  assert(clickedAnchor && clickedAnchor.clicked, 'download anchor was not clicked');
  assert.strictEqual(clickedAnchor.download, 'receipt a.pdf');
  console.log('ok');
})().catch((e) => { console.error(e); process.exit(1); });
