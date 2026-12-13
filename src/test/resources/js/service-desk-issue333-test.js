const fs = require('fs');
const vm = require('vm');
const assert = require('assert');
const labels = { 'servicedesk.detail.unassigned': '未割当' };
const sandbox = { console, $: () => ({ length: 0 }), SES: { i18n: { t: (k) => labels[k] || k } } };
vm.createContext(sandbox);
vm.runInContext(fs.readFileSync('src/main/resources/static/js/modules/service-desk.js', 'utf8'), sandbox);

const options = [
  { id: 11, username: 'sales1', realName: '営業一郎', role: '営業' },
  { id: 12, username: 'mgr1', realName: '管理花子', role: 'マネージャー' }
];
// 未割当が先頭、候補は氏名（役割）で表示される（#333）。
let list = sandbox.ownerOptionList(options, null, null);
assert.strictEqual(list.map((o) => o.label).join('|'), '未割当|営業一郎 (営業)|管理花子 (マネージャー)');
assert.strictEqual(list[0].selected, true);
// 現在担当者が選択状態になる。
list = sandbox.ownerOptionList(options, 12, '管理花子');
assert.strictEqual(list.find((o) => o.value === '12').selected, true);
assert.strictEqual(list[0].selected, false);
// 候補に無い現在担当者（無効化済み等）も現在値として残る。
list = sandbox.ownerOptionList(options, 99, '退職した担当');
const current = list.find((o) => o.value === '99');
assert(current && current.selected && current.label === '退職した担当', JSON.stringify(list));
console.log('ok');
