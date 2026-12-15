const fs = require('fs');
const vm = require('vm');
const assert = require('assert');
const labels = {
  'changeRequest.field.before': '変更前', 'changeRequest.field.after': '変更後',
  'changeRequest.field.skills': 'スキル', 'changeRequest.field.skill': 'スキル',
  'changeRequest.field.skillId': 'スキルID', 'changeRequest.field.proficiency': '習熟度',
  'changeRequest.field.experienceYears': '経験年数'
};
const sandbox = {
  console,
  document: { addEventListener: () => {}, getElementById: () => null },
  SES: {
    escapeHtml: s => String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;'),
    i18n: { t: (k, fb) => labels[k] || fb || k },
    api: { get: () => Promise.resolve({}) },
    util: {}
  }
};
vm.createContext(sandbox);
vm.runInContext(fs.readFileSync('src/main/resources/static/js/modules/engineer-change-requests.js', 'utf8'), sandbox);

// #612: 解決できたスキルは名前で表示し、IDは出さない（申請内容・変更差分の両方）
const skillNames = { 3: 'Java', 13: 'React<18>' };
const payload = sandbox.renderPayloadTable(
  { skills: [{ skillId: 3, proficiency: '上級', experienceYears: 5 }] }, skillNames);
assert(payload.includes('スキル: Java'), payload);
assert(!payload.includes('スキルID: 3'), payload);
const diff = sandbox.renderDiffTable(
  { skills: [{ skillId: 13, proficiency: '中級' }, { skillId: 25, proficiency: '初級' }] }, skillNames);
assert(diff.includes('スキル: React&lt;18&gt;'), diff);
assert(!diff.includes('スキルID: 13'), diff);
// 解決できないID（マスタ削除等）は値を消さず従来どおりIDで表示する
assert(diff.includes('スキルID: 25'), diff);
// skillNames が無い旧レスポンスでも壊れない
const legacy = sandbox.renderPayloadTable({ skills: [{ skillId: 3, proficiency: '上級' }] });
assert(legacy.includes('スキルID: 3'), legacy);
console.log('ok');
