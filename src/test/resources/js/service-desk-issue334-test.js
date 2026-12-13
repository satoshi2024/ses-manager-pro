const fs = require('fs');
const vm = require('vm');
const assert = require('assert');
const sandbox = { console, $: () => ({ length: 0 }), SES: { i18n: { t: (k) => k } } };
vm.createContext(sandbox);
vm.runInContext(fs.readFileSync('src/main/resources/static/js/modules/service-desk.js', 'utf8'), sandbox);
// API（ServiceRequestDto）が返す contractNo を表示する（#334）。
assert.strictEqual(sandbox.relatedContractLabel({ contractId: 302, contractNo: 'C-202701-0106' }), 'C-202701-0106');
assert.strictEqual(sandbox.relatedContractLabel({ contractId: null, contractNo: null }), '-');
assert.strictEqual(sandbox.relatedContractLabel(null), '-');
console.log('ok');
