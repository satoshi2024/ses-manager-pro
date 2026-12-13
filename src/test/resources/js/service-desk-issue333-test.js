const fs = require('fs');
const vm = require('vm');
const assert = require('assert');
const labels = { 'servicedesk.detail.unassigned': '未割当', 'servicedesk.status.reopened': '再オープン' };
const sandbox = { console, $: () => ({ length: 0 }), SES: { i18n: { t: (k) => labels[k] || k } } };
vm.createContext(sandbox);
vm.runInContext(fs.readFileSync('src/main/resources/static/js/modules/service-desk.js', 'utf8'), sandbox);

// 候補APIはusernameを返さない（#333 L1）。氏名が無い場合はID表示に倒す。
const options = [
  { id: 11, realName: '営業一郎', role: '営業' },
  { id: 12, realName: '管理花子', role: 'マネージャー' },
  { id: 13, realName: null, role: '営業' }
];
// 未割当が先頭、候補は氏名（役割）で表示される（#333）。
let list = sandbox.ownerOptionList(options, null, null);
assert.strictEqual(list.map((o) => o.label).join('|'), '未割当|営業一郎 (営業)|管理花子 (マネージャー)|13 (営業)');
assert.strictEqual(list[0].selected, true);
// 現在担当者が選択状態になる。
list = sandbox.ownerOptionList(options, 12, '管理花子');
assert.strictEqual(list.find((o) => o.value === '12').selected, true);
assert.strictEqual(list[0].selected, false);
// 候補に無い現在担当者（無効化済み等）も現在値として残る。
list = sandbox.ownerOptionList(options, 99, '退職した担当');
const current = list.find((o) => o.value === '99');
assert(current && current.selected && current.label === '退職した担当', JSON.stringify(list));

// 起票時（preserveCurrent=false）は候補に無い選択を保持せず未割当に戻す（顧客文脈で絞られた場合）。
list = sandbox.ownerOptionList(options, 99, '候補外の担当', false);
assert(!list.find((o) => o.value === '99'), JSON.stringify(list));
assert.strictEqual(list[0].selected, true);
// REOPENEDバッジは内部コードではなく表示名で出す（既存key servicedesk.status.reopened）。
const badge = sandbox.getStatusBadge('REOPENED');
assert(badge.includes('再オープン') && !badge.includes('REOPENED'), badge);
console.log('ok');
