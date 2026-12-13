const fs = require('fs');
const vm = require('vm');
const assert = require('assert');
const labels = {
  'servicedesk.status.received': '受付',
  'servicedesk.status.inProgress': '対応中',
  'servicedesk.status.closed': '終了',
  'servicedesk.priority.p2': '中 (P2)',
  'servicedesk.priority.p0': '緊急 (P0)'
};
const sandbox = {
  console,
  $: () => ({ length: 0 }),
  SES: { i18n: { t: (k) => labels[k] || k } }
};
vm.createContext(sandbox);
vm.runInContext(fs.readFileSync('src/main/resources/static/js/modules/service-desk.js', 'utf8'), sandbox);

// 詳細見出しの置換を2回繰り返してもidが残り、2回目も新しい値へ差し替わること（#332）。
let heading = '<span class="badge" id="statusBadge">ステータス</span>';
heading = heading.replace(/<span[^>]*id="statusBadge"[^>]*>.*?<\/span>/,
  sandbox.getStatusBadge('RECEIVED', 'statusBadge'));
assert(heading.includes('id="statusBadge"') && heading.includes('受付'), heading);
heading = heading.replace(/<span[^>]*id="statusBadge"[^>]*>.*?<\/span>/,
  sandbox.getStatusBadge('CLOSED', 'statusBadge'));
assert(heading.includes('id="statusBadge"') && heading.includes('終了') && !heading.includes('受付'), heading);

// 優先度バッジも同じ置換方式のためidを保持する。
const prio = sandbox.getPriorityBadge('P0', 'priorityBadge');
assert(prio.includes('id="priorityBadge"') && prio.includes('緊急'), prio);
// 一覧用（id無し）ではid属性を付けない。
assert(!sandbox.getStatusBadge('RECEIVED').includes('id='), sandbox.getStatusBadge('RECEIVED'));
console.log('ok');
