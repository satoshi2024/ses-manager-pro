/*
 * #302: 提案編集モーダルの選考ステータスが実際の値になり、編集時の
 * ボタン・保存トーストが「更新」になることを実物の proposal-kanban.js で確かめる。
 * 実行: node src/test/resources/js/issue302-proposal-edit-modal-test.js
 */
const fs = require('fs');
const path = require('path');
const vm = require('vm');
const assert = require('assert');

const ROOT = path.resolve(__dirname, '../../../..');
const elements = {};
function element(selector) {
    if (!elements[selector]) {
        elements[selector] = { value: '', text: '', disabled: false };
    }
    return elements[selector];
}
function wrapper(selector) {
    const el = element(selector);
    return {
        0: { reset() {} },
        length: 1,
        val(v) { if (v === undefined) return el.value; el.value = String(v); return this; },
        text(v) { if (v === undefined) return el.text; el.text = String(v); return this; },
        prop(name, v) {
            if (v === undefined) return el[name];
            el[name] = v;
            return this;
        },
        html() { return this; },
        empty() { return this; },
        append() { return this; },
        find() { return { length: 0, remove() {}, text() {}, each() {},
            filter() { return { length: 0 }; } }; },
        closest() { return { find: () => ({ text() {} }) }; }
    };
}
function jquery(arg) {
    if (typeof arg === 'function') return { ready() {}, on() {} };
    if (arg && arg.__document) return { ready() {}, on() {} };
    return wrapper(String(arg));
}
const toasts = [];
jquery.ajax = options => {
    if (options.url === '/api/proposals/303/detail') {
        options.success({ code: 200, data: {
            id: 303, engineerId: 1, projectId: 2, proposedUnitPrice: 700000,
            status: '一次面接' } });
    } else if (options.url.startsWith('/api/proposals/duplicate-check')) {
        options.success({ code: 200, data: [] });
    } else if (options.url === '/api/proposals/303' && options.method === 'PUT') {
        options.success({ code: 200, data: true });
        if (options.complete) options.complete();
    } else if (options.url === '/api/proposals/kanban/page') {
        options.success({ code: 200, data: { records: [], total: 0, current: 1, pages: 0 } });
    } else {
        throw new Error('unexpected request: ' + options.method + ' ' + options.url);
    }
    return {};
};
jquery.get = () => {};

const sandbox = {
    console,
    window: { location: { search: '' } },
    document: { __document: true, getElementById: id => ({ id }) },
    $: jquery,
    SES: {
        i18n: { t: key => key, e: (group, value) => value },
        escapeHtml: s => String(s == null ? '' : s)
    },
    Toast: { error: text => toasts.push('error:' + text), success: text => toasts.push('success:' + text) },
    Swal: { fire: () => ({ then() {} }) },
    bootstrap: { Modal: { getOrCreateInstance: () => ({ show() {}, hide() {} }) } },
    URLSearchParams
};
sandbox.globalThis = sandbox;
vm.createContext(sandbox);
vm.runInContext(
    fs.readFileSync(path.join(ROOT, 'src/main/resources/static/js/modules/proposal-kanban.js'), 'utf8')
        + '\n;globalThis.__view = viewProposalDetail;'
        + ' globalThis.__save = saveProposal;'
        + ' globalThis.__new = openNewProposalModal;',
    sandbox, { filename: 'proposal-kanban.js' });

// 一次面接の提案を開く: ステータス欄は実際の値、ボタンは「更新」。
sandbox.__view(303);
assert.strictEqual(element('#prop-status').value, '一次面接', '実際のステータスを表示する');
assert.strictEqual(element('#btn-save-proposal-label').text, 'common.update', '編集時のボタンは更新');
assert.strictEqual(element('#proposalModalLabel').text, 'kanban.proposal.modal.edit');

// 保存: トーストは「更新しました」側の文言。
element('#prop-proposedUnitPrice').value = '720000';
sandbox.__save();
assert.deepStrictEqual(toasts, ['success:js.kanban.success.update'], '更新トースト');

// 新規作成を開き直す: ステータスは書類選考中、ボタンは「登録」に戻る。
sandbox.__new();
assert.strictEqual(element('#prop-status').value, '書類選考中', '新規は書類選考中');
assert.strictEqual(element('#btn-save-proposal-label').text, 'common.register', '新規時のボタンは登録');

// テンプレート側: ステータス欄とボタン文言に JS が差し替えられる id がある。
const template = fs.readFileSync(
    path.join(ROOT, 'src/main/resources/templates/proposal/kanban.html'), 'utf8');
assert.ok(template.includes('id="prop-status"'), 'ステータス欄のid');
assert.ok(template.includes('id="btn-save-proposal-label"'), 'ボタン文言のid');

console.log('ok - 提案編集モーダルは実際のステータスと更新文言を出す');
