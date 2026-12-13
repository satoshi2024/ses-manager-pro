// #320: SES.util.consumeNewActionParam の挙動を common.js から抽出して検証する
const fs = require('fs');
const src = fs.readFileSync('src/main/resources/static/js/common.js', 'utf8');
const start = src.indexOf('consumeNewActionParam: function() {');
if (start < 0) { console.error('consumeNewActionParam not found'); process.exit(1); }
const end = src.indexOf('\n        },', start);
const fnText = src.slice(start, end).replace('consumeNewActionParam: ', 'consumeNewActionParam = ') + '}';
let consumeNewActionParam;
let captured = null;
global.window = {
  location: { search: '?action=new&status=Bench', pathname: '/engineer/list', hash: '' },
  history: { replaceState: (a, b, url) => { captured = url; } }
};
eval(fnText);
function assertEq(actual, expected, label) {
  if (actual !== expected) { console.error(label + ': expected ' + expected + ' got ' + actual); process.exit(1); }
}
assertEq(consumeNewActionParam(), true, 'action=new');
assertEq(captured, '/engineer/list?status=Bench', 'action param stripped, others kept');
window.location.search = '?status=Bench';
assertEq(consumeNewActionParam(), false, 'no action');
window.location.search = '?action=edit';
assertEq(consumeNewActionParam(), false, 'action=edit');
console.log('quick-add new action ok');
