const fs = require('fs');
const vm = require('vm');
const assert = require('assert');
const labels = {
  'changeRequest.field.before': '変更前', 'changeRequest.field.after': '変更後',
  'changeRequest.field.phone': '電話番号', 'changeRequest.field.fullName': '氏名',
  'changeRequest.field.skills': 'スキル', 'changeRequest.field.careers': '職務経歴',
  'changeRequest.field.skillId': 'スキルID', 'changeRequest.field.proficiency': '習熟度',
  'changeRequest.field.experienceYears': '経験年数',
  'changeRequest.field.periodFrom': '期間（開始）', 'changeRequest.field.periodTo': '期間（終了）',
  'changeRequest.field.projectName': 'プロジェクト名', 'changeRequest.field.techStack': '使用技術'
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
// skill diff は {skills:[...]} 形式（before/after 無し）。after 側に項目整形で表示され、JSON生表示にならない。
const skillDiff = sandbox.renderDiffTable({
  skills: [
    { skillId: 3, proficiency: '上級', experienceYears: 5 },
    { skillId: 7, proficiency: '<script>alert(1)</script>', experienceYears: 2 }
  ]
});
assert(skillDiff.includes('スキル') && skillDiff.includes('変更前') && skillDiff.includes('変更後'), skillDiff);
assert(skillDiff.includes('スキルID: 3') && skillDiff.includes('習熟度: 上級') && skillDiff.includes('経験年数: 5'), skillDiff);
assert(skillDiff.includes('スキルID: 7'), skillDiff);
assert(!skillDiff.includes('{"skillId"') && !skillDiff.includes('[object Object]'), skillDiff);
assert(!skillDiff.includes('<script>') && skillDiff.includes('&lt;script&gt;'), skillDiff);
// career diff は {careers:[...]} 形式。空項目は省かれ、値が escape される。
const careerDiff = sandbox.renderDiffTable({
  careers: [{ periodFrom: '2024-04-01', periodTo: null, projectName: '基幹<刷新>', techStack: 'Java, Spring' }]
});
assert(careerDiff.includes('職務経歴') && careerDiff.includes('プロジェクト名: 基幹&lt;刷新&gt;'), careerDiff);
assert(careerDiff.includes('期間（開始）: 2024-04-01') && careerDiff.includes('使用技術: Java, Spring'), careerDiff);
assert(!careerDiff.includes('期間（終了）') && !careerDiff.includes('{"periodFrom"'), careerDiff);
// payload 側の skills 配列も JSON生表示でなく項目一覧になる。
const skillPayload = sandbox.renderPayloadTable({ skills: [{ skillId: 3, proficiency: '中級', experienceYears: 3 }] });
assert(skillPayload.includes('スキル') && skillPayload.includes('スキルID: 3') && skillPayload.includes('習熟度: 中級'), skillPayload);
assert(!skillPayload.includes('{"skillId"'), skillPayload);
console.log('ok');
