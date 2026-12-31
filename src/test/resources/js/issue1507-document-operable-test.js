// #1507: 法的ホールドと廃棄申請のボタンは、操作できる人にだけ出す。
const fs = require('fs');
const vm = require('vm');
const assert = require('assert');

const hidden = {};
const node = selector => new Proxy({}, {
  get: (_, name) => (...args) => {
    if (name === 'toggleClass' && args[0] === 'd-none') hidden[selector] = args[1];
    return node(selector);
  }
});
const $ = selector => (typeof selector === 'string' ? node(selector) : { ready() {} });
$.each = (rows, fn) => rows.forEach((row, i) => fn(i, row));
$.ajax = () => {};
const box = { console, document: {}, $, SES: { util: { getLocalDateString: () => '2026-10-01' }, i18n: { t: k => k },
    // #1673: common.js の SES.errorText と同じ作法。
    errorText: (e, fb, net) => typeof e === 'string' && e ? e : (e && (e.networkError || e.name === 'TypeError' || e.name === 'SyntaxError') ? (net || 'error.networkCheck') : ((e && e.message) || fb || 'error.processFailed')) } };
vm.createContext(box);
vm.runInContext(fs.readFileSync('src/main/resources/static/js/modules/document.js', 'utf8'), box);

for (const operable of [true, false]) {
  box.renderDetail({ id: 1, documentType: 'QUOTATION', status: 'CONFIRMED', operable, versions: [], links: [] });
  assert.strictEqual(hidden['#toggleHoldBtn'], !operable);
  assert.strictEqual(hidden['#requestDisposalBtn'], !operable);
}
// 読み込みが終わるまでも出さない
const template = fs.readFileSync('src/main/resources/templates/document/detail.html', 'utf8');
for (const id of ['toggleHoldBtn', 'requestDisposalBtn']) {
  assert(new RegExp(`class="[^"]*d-none[^"]*" id="${id}"`).test(template), id);
}
console.log('issue1507 ok');
