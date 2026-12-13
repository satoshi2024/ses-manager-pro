// #355: 案件中止で未完了タスクが CANCELLED になっても表示名「中止」で出し、
// 確認ダイアログも「自動免除」ではなく中止になる旨を説明することを実物のJSで確かめる。
const fs = require('fs');
const vm = require('vm');
const assert = require('assert');

// messages.properties の実文言を使う（key欠落・文言の食い違いを検出する）。
const messages = {};
for (const line of fs.readFileSync('src/main/resources/messages.properties', 'utf8').split(/\r?\n/)) {
  const i = line.indexOf('=');
  if (i > 0 && !line.startsWith('#')) messages[line.slice(0, i)] = line.slice(i + 1);
}
function t(key, fallback) {
  if (messages[key] !== undefined) return messages[key];
  return fallback !== undefined ? fallback : key;
}

const elements = {};
const documentStub = {
  getElementById: (id) => (elements[id] = elements[id] || { id, innerHTML: '', textContent: '', style: {} }),
  querySelector: () => null,
};
let swalOptions = null;
const sandbox = {
  console,
  $: () => ({ ready: () => {} }),
  document: documentStub,
  Swal: { fire: (opts) => { swalOptions = opts; return Promise.resolve({ isConfirmed: false }); } },
  SES: {
    escapeHtml: (s) => String(s == null ? '' : s).replace(/&/g, '&amp;').replace(/</g, '&lt;'),
    i18n: { t },
    toast: { success: () => {} },
    api: { post: async () => {} },
  },
};
vm.createContext(sandbox);
vm.runInContext(fs.readFileSync('src/main/resources/static/js/modules/lifecycle.js', 'utf8'), sandbox);
vm.runInContext(fs.readFileSync('src/main/resources/static/js/modules/my-lifecycle.js', 'utf8'), sandbox);

const cancelledTask = {
  id: 1, stepOrder: 1, taskName: 'タスク', taskCode: 'T1', status: 'CANCELLED',
  evidenceType: 'NONE', isBlocking: 0, dueDate: '2026-12-20',
};
sandbox.SES.lifecycle.renderTasks([cancelledTask], 'CANCELLED');
const adminHtml = elements.tasksTableBody.innerHTML;
assert(adminHtml.includes('>中止</span>'), adminHtml);
assert(!adminHtml.includes('CANCELLED'), adminHtml);

sandbox.SES.myLifecycle.renderDetailTasks([cancelledTask], 'CANCELLED');
const myHtml = elements.myTasksTableBody.innerHTML;
assert(myHtml.includes('>中止</span>'), myHtml);
assert(!myHtml.includes('CANCELLED'), myHtml);

// 中止確認ダイアログは実際の扱い（中止）と一致し、「免除」と説明しない。
sandbox.SES.lifecycle.promptCancelCase();
assert(swalOptions, 'Swal.fire が呼ばれていない');
assert(swalOptions.text.includes('中止'), swalOptions.text);
assert(!swalOptions.text.includes('免除'), swalOptions.text);
console.log('ok');
