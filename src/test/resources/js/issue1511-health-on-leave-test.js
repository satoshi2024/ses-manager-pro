// #1511: 健康管理の対象者・計画の下見・ストレスチェックの対象者に「休職中」の印を出す。
const fs = require('fs');
const vm = require('vm');
const assert = require('assert');

const rendered = {};
const chain = selector => new Proxy({}, {
  get: (_, name) => (...args) => {
    if (name === 'html' && args.length) rendered[selector] = args[0];
    return chain(selector);
  }
});
let responses = {};
const $ = selector => (typeof selector === 'function' ? undefined : chain(String(selector)));
$.get = url => {
  const request = { fail: () => request, done(fn) { fn({ code: 200, data: responses[url] }); return request; } };
  return request;
};
const box = { console, document: { getElementById: () => null, querySelector: () => null, querySelectorAll: () => [] },
  SES: { i18n: { t: key => key }, escapeHtml: s => String(s).replace(/</g, '&lt;'), util: {} }, Toast: {}, jQuery: $ };
box.window = box;
box.addEventListener = () => {};
vm.createContext(box);
const code = fs.readFileSync('src/main/resources/static/js/modules/health.js', 'utf8');
const start = code.lastIndexOf('    $(function () {');
vm.runInContext(code.slice(0, start)
  + 'window.page = { loadWorkerList: loadWorkerList, workerReasons: workerReasons, loadStressDetail: loadStressDetail };\n'
  + code.slice(start), box);
const page = box.page;
const BADGE = 'engineer.onLeave.badge';
const row = (html, name) => html.split('<tr>').find(part => part.includes(name));
const worker = (id, name, onLeave) => ({ worker: { id, displayName: name, workerType: 'ENGINEER' }, onLeave,
  checkupEligibility: 'ELIGIBLE', stressEligibility: 'ELIGIBLE', specificEligibility: 'INELIGIBLE', checkupReason: 'X' });
const workers = [worker(1, '休職者', true), worker(2, '在籍者', false)];

// 計画の下見（対象・対象外とも同じ部品）
let html = page.workerReasons('対象', workers, 'checkupReason', []);
assert(row(html, '休職者').includes(BADGE) && !row(html, '在籍者').includes(BADGE), html);

// ストレスチェックの対象者
responses['/api/stress-checks/5'] = { round: { id: 5 }, targets: [{ workerId: 1 }, { workerId: 2 }],
  workerNames: { 1: '休職者', 2: '在籍者' }, onLeaveWorkerIds: [1], missingSteps: [] };
try { page.loadStressDetail(5); } catch (e) { /* 表の後の入力欄の組み立ては対象外 */ }
html = Object.values(rendered).find(value => String(value).includes('休職者'));
assert(html && row(html, '休職者').includes(BADGE) && !row(html, '在籍者').includes(BADGE), html);

// 対象者の一覧
delete rendered['#healthDetail'];
responses['/api/health-workers'] = workers;
try { page.loadWorkerList([]); } catch (e) { /* 表の後の入力欄の組み立ては対象外 */ }
html = Object.values(rendered).filter(value => String(value).includes('data-edit-worker'))[0];
assert(html && row(html, '休職者').includes(BADGE) && !row(html, '在籍者').includes(BADGE), html);
console.log('issue1511 ok');
