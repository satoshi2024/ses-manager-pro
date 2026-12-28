/*
 * #1016 契約詳細の「BP注文書」欄をロール・権限ごとに確かめる実行級テスト（Node）。
 * 実 contract-compliance.js を vm で読み込み、API応答を差し替えて表示・活性・呼出先を見る。
 */
const fs = require('fs');
const path = require('path');
const vm = require('vm');
const assert = require('assert');

const ROOT = path.resolve(__dirname, '../../../..');
const code = fs.readFileSync(
    path.join(ROOT, 'src/main/resources/static/js/modules/contract-compliance.js'), 'utf8');

function render(detail) {
    const hidden = new Set(['#cd-documents-card', '#cd-bp-order-card']);
    const disabled = new Set(['#cd-doc-generate-btn', '#cd-bp-order-issue-btn', '#cd-save-btn']);
    const rows = [];
    const requests = [];
    const chain = (sel) => new Proxy(function () {}, {
        get(_, name) {
            if (name === 'length') return 0;
            if (name === 'val') return () => '';
            if (name === 'is') return () => false;
            if (name === 'addClass') return (c) => { if (c === 'd-none') hidden.add(sel); return chain(sel); };
            if (name === 'removeClass') return (c) => { if (c === 'd-none') hidden.delete(sel); return chain(sel); };
            if (name === 'toggleClass') return (c, on) => { if (c === 'd-none') { if (on) hidden.add(sel); else hidden.delete(sel); } return chain(sel); };
            if (name === 'prop') {
                return (key, value) => {
                    if (key === 'disabled') { if (value) disabled.add(sel); else disabled.delete(sel); }
                    return chain(sel);
                };
            }
            if (name === 'append') {
                return (html) => { if (sel === '#cd-bp-order-body') rows.push(String(html)); return chain(sel); };
            }
            return () => chain(sel);
        }
    });
    const $ = (sel) => chain(sel);
    const orders = [{ id: 7, orderNo: 'PO-1', versionNo: 1, status: 'ISSUED', monthlyAmount: detail.canViewCost ? 500000 : null }];
    $.ajax = (options) => {
        requests.push(options.url);
        if (options.url.endsWith('/compliance-profile')) options.success({ code: 200, data: detail });
        if (options.url.endsWith('/bp-orders')) options.success({ code: 200, data: orders });
    };
    const sandbox = {
        console, setTimeout, $, jQuery: $,
        location: { pathname: '/contract/detail/10' },
        document: { getElementById: () => null, querySelectorAll: () => [], querySelector: () => null, addEventListener() {} },
        SES: { i18n: { t: (key, a, b) => (typeof a === 'string' ? a : b) || key, e: (g, v) => v }, escapeHtml: (s) => String(s) },
        Toast: { success() {}, error() {} },
        bootstrap: { Modal: { getOrCreateInstance: () => ({ show() {}, hide() {} }) } }
    };
    sandbox.window = sandbox;
    vm.createContext(sandbox);
    vm.runInContext(code + '\n;globalThis.__api = ContractCompliance;', sandbox, { filename: 'contract-compliance.js' });
    sandbox.__api.init();
    return {
        documents: !hidden.has('#cd-documents-card'),
        bpOrder: !hidden.has('#cd-bp-order-card'),
        issue: !hidden.has('#cd-bp-order-issue-btn') && !disabled.has('#cd-bp-order-issue-btn'),
        pdf: rows.join('').includes('downloadBpOrderPdf(7)'),
        amount: rows.join('').includes('500,000'),
        listed: requests.includes('/api/contracts/10/bp-orders'),
        documentsRequested: requests.some((url) => url.includes('compliance-documents'))
    };
}

const base = { contractId: 10, contractType: '派遣', profileExists: false, findings: [] };
const sales = render({ ...base, maskLevel: 'LIMITED', canEdit: false, canViewCost: true });
assert.deepStrictEqual(sales, { documents: false, bpOrder: true, issue: true, pdf: true, amount: true, listed: true,
    documentsRequested: false }, '営業: ' + JSON.stringify(sales));

const salesNoCost = render({ ...base, maskLevel: 'LIMITED', canEdit: false, canViewCost: false });
assert.strictEqual(salesNoCost.documents, false);
assert.strictEqual(salesNoCost.issue, false, '原価閲覧権限の無い営業に発行ボタンを出さない');
assert.strictEqual(salesNoCost.pdf, false);
assert.strictEqual(salesNoCost.amount, false);

const hr = render({ ...base, maskLevel: 'FULL', canEdit: true, canViewCost: false });
assert.ok(hr.documents && hr.bpOrder && !hr.issue && !hr.pdf, 'HR: ' + JSON.stringify(hr));

const manager = render({ ...base, maskLevel: 'MASK', canEdit: true, canViewCost: true });
assert.ok(manager.documents && manager.bpOrder && manager.issue && manager.pdf, 'マネージャー: ' + JSON.stringify(manager));

// 帳票はすべて派遣契約用なので、準委任では出さない。
const quasi = render({ ...base, contractType: '準委任', maskLevel: 'FULL', canEdit: true, canViewCost: false });
assert.ok(!quasi.documents && quasi.bpOrder, '準委任: ' + JSON.stringify(quasi));

console.log('issue1016 bp order sales: ok');
