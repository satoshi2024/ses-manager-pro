const fs = require('fs');
const vm = require('vm');
const assert = require('assert');

// accounting-integration.js は読み込み時に $(document).ready だけを呼ぶ。
const sandbox = {
  console,
  document: {},
  window: {},
  $: function () { return { ready: function () {} }; }
};
sandbox.window = sandbox;
vm.createContext(sandbox);
vm.runInContext(fs.readFileSync('src/main/resources/static/js/modules/accounting-integration.js', 'utf8'), sandbox);

const resolve = sandbox.AccountingIntegration.resolveInternalCodeOnTypeChange;
function expectResolved(actual, value, autoFilled) {
  assert.strictEqual(actual.value, value);
  assert.strictEqual(actual.autoFilled, autoFilled);
}
assert.strictEqual(typeof resolve, 'function');

// 新規登録: 空欄で顧客取引先へ切替えると既定値 CUST- が自動入力される
let r = resolve('', null, 'CUSTOMER_PARTNER');
expectResolved(r, 'CUST-', 'CUST-');

// #1605: 自動入力の CUST- のまま部門（既定値なし）へ切替えると空欄になる
r = resolve(r.value, r.autoFilled, 'SECTION');
expectResolved(r, '', null);

// 部門から顧客取引先へ戻すと既定値が再び入る
r = resolve(r.value, r.autoFilled, 'CUSTOMER_PARTNER');
expectResolved(r, 'CUST-', 'CUST-');

// 自動入力のまま既定値のある種別へ切替えると差し替わる
r = resolve('CUST-', 'CUST-', 'BP_PARTNER');
expectResolved(r, 'BP-', 'BP-');
r = resolve('SALES_DEFAULT', 'SALES_DEFAULT', 'COST_CENTER');
expectResolved(r, '', null);

// ユーザーが入力した値は、既定値のない種別へ切替えても消えない
r = resolve('MY-SECTION-1', null, 'SECTION');
expectResolved(r, 'MY-SECTION-1', null);
// 既定値のある種別へ切替えても手入力値は上書きされない
r = resolve('CUST-123', null, 'BP_PARTNER');
expectResolved(r, 'CUST-123', null);
// 手で打った CUST-（自動入力ではない）も消えない
r = resolve('CUST-', null, 'SECTION');
expectResolved(r, 'CUST-', null);

// 自動入力後に書き足した値（CUST-99）は手入力として残る
r = resolve('CUST-99', 'CUST-', 'SECTION');
expectResolved(r, 'CUST-99', null);

console.log('accounting-integration mapping internal code tests passed');
