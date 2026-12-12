/*
 * #253: 入金管理モーダルの残高案内が二重表示にならないことを、
 * 実物の common.js（SES.i18n.t）と invoice.js（loadPayments）で確かめる。
 * 実行: node src/test/resources/js/issue253-payment-remaining-test.js
 */
const fs = require('fs');
const path = require('path');
const vm = require('vm');
const assert = require('assert');

const ROOT = path.resolve(__dirname, '../../../..');
const read = (p) => fs.readFileSync(path.join(ROOT, p), 'utf8');

const elements = {};
function el(id) {
    if (!elements[id]) {
        elements[id] = { id, value: '', textContent: '', innerHTML: '', disabled: false,
            style: {}, addEventListener: () => {}, appendChild: () => {} };
    }
    return elements[id];
}
const formFields = {};
const noop = function () {};
const jquery = function () { return { length: 0, on: noop, val: noop, find: noop }; };
jquery.ajaxSetup = noop;

const sandbox = {
    console,
    setTimeout,
    setInterval: noop,
    clearTimeout,
    window: {
        SES_MESSAGES: { 'invoice.payment.remaining': 'あと {0} 円で入金済' },
        addEventListener: noop,
        location: { search: '' }
    },
    document: {
        addEventListener: noop,
        getElementById: el,
        querySelector: (selector) => {
            if (selector === '#paymentHistoryTable tbody') return el('paymentHistoryTableBody');
            if (!formFields[selector]) formFields[selector] = el(selector);
            return formFields[selector];
        },
        querySelectorAll: () => [],
        createElement: () => ({ innerHTML: '', querySelector: () => null })
    },
    $: jquery,
    jQuery: jquery,
    bootstrap: { Modal: class { show() {} static getInstance() { return { hide() {} }; } } },
    // 一部入金: 合計 1,000,000 円に対して 521,500 円入金済み → 残高 478,500 円
    fetch: () => Promise.resolve({
        json: () => Promise.resolve({ code: 200, data: [{ id: 1, paidDate: '2026-12-01', amount: 521500, fee: 0, remarks: '' }] })
    })
};
sandbox.globalThis = sandbox;
vm.createContext(sandbox);
vm.runInContext(read('src/main/resources/static/js/common.js') + '\n;globalThis.SES = SES;', sandbox, { filename: 'common.js' });
vm.runInContext(read('src/main/resources/static/js/modules/invoice.js')
    + '\n;globalThis.__loadPayments = loadPayments;'
    + '\n;globalThis.__setPayment = function (id, total) { currentPaymentInvoiceId = id; currentPaymentInvoiceTotal = total; };',
    sandbox, { filename: 'invoice.js' });

sandbox.__setPayment(22, 1000000);
sandbox.__loadPayments();
setTimeout(() => {
    try {
        assert.strictEqual(el('paymentBalance').textContent, '￥478,500');
        assert.strictEqual(el('paymentRemaining').textContent, 'あと 478,500 円で入金済');
        console.log('ok - 残高案内が二重表示にならない');
    } catch (e) {
        console.error('FAIL - ' + e.message);
        process.exit(1);
    }
}, 50);
