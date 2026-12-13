const fs = require('fs');
const vm = require('vm');
const assert = require('assert');
const labels = {
  'changeRequest.field.before': '変更前', 'changeRequest.field.after': '変更後',
  'changeRequest.field.phone': '電話番号', 'changeRequest.field.fullName': '氏名'
};
const sandbox = {
  console,
  document: { addEventListener: () => {}, getElementById: () => null },
  SES: {
    escapeHtml: s => String(s).replace(/&/g,'&amp;').replace(/</g,'&lt;').replace(/>/g,'&gt;').replace(/"/g,'&quot;'),
    i18n: { t: (k, fb) => labels[k] || fb || k },
    api: { get: () => Promise.resolve({}) },
    util: {}
  }
};
vm.createContext(sandbox);
vm.runInContext(fs.readFileSync('src/main/resources/static/js/modules/engineer-change-requests.js', 'utf8'), sandbox);
const payload = sandbox.renderPayloadTable({ fullName: '山本 麻衣', phone: '090-0000-0000' });
assert(payload.includes('氏名') && payload.includes('山本 麻衣'), payload);
assert(!payload.includes('bg-black'), payload);
const diff = sandbox.renderDiffTable({ phone: { label: '電話番号', before: '080', after: '090' } });
assert(diff.includes('電話番号') && diff.includes('変更前') && diff.includes('080') && diff.includes('090'), diff);
assert(!diff.includes('bg-black') && !diff.includes('{"phone"'), diff);
console.log('ok');
