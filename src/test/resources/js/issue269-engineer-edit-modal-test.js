/*
 * #269 既存要員の編集時もモーダル見出しが「要員登録」・ボタンが「新規作成」のまま
 * になる不具合の実行級回帰テスト（Node）。実 engineer.js を vm で読み込む。
 */
const fs = require('fs');
const path = require('path');
const vm = require('vm');
const assert = require('assert');

const ROOT = path.resolve(__dirname, '../../../..');
const code = fs.readFileSync(
    path.join(ROOT, 'src/main/resources/static/js/modules/engineer.js'), 'utf8');
const template = fs.readFileSync(
    path.join(ROOT, 'src/main/resources/templates/engineer/list.html'), 'utf8');

function main() {
    // テンプレート側に切替対象の要素があること
    assert.ok(template.includes('id="engineerModalTitle"'), '見出しのidが無い');
    assert.ok(template.includes('id="engineerSaveLabel"'), '保存ボタンのidが無い');

    const values = { '#eng-id': '' };
    const texts = {};
    const handlers = {};
    let readyFn = null;

    const chain = (sel) => ({
        ready(fn) { readyFn = fn; return this; },
        on(event, fn) { handlers[sel + '|' + event] = fn; return this; },
        val(v) {
            if (v === undefined) return values[sel] || '';
            values[sel] = v; return this;
        },
        text(v) {
            if (v === undefined) return texts[sel] || '';
            texts[sel] = v; return this;
        },
        html() { return this; },
        empty() { return this; },
        append() { return this; },
        prop() { return this; },
        addClass() { return this; },
        removeClass() { return this; },
        toggleClass() { return this; },
        // #268 現在値optionの掃除（新規表示時）で使う。optionは持たないスタブなので空を返す
        find() { return { length: 0, filter: () => ({ length: 0 }), remove() {} }; }
    });
    const $ = (sel) => chain(sel);
    $.ajax = () => {};
    $.get = () => ({ done() { return this; } });

    const sandbox = {
        console, setTimeout, URLSearchParams,
        window: { location: { search: '' } },
        document: {},
        $,
        SES: { listState: { page: () => 1 }, i18n: { t: (key) => key, e: (g, v) => v }, escapeHtml: (s) => String(s), util: { consumeNewActionParam: () => false } },
        Toast: { success() {}, error() {} },
        Swal: { fire: () => Promise.resolve({ isConfirmed: false }) },
        bootstrap: { Modal: { getOrCreateInstance: () => ({ show() {}, hide() {} }) } }
    };
    sandbox.globalThis = sandbox;
    vm.createContext(sandbox);
    vm.runInContext(code, sandbox, { filename: 'engineer.js' });

    assert.ok(readyFn, 'ready ハンドラが登録されていない');
    readyFn();
    const showHandler = handlers['#engineerModal|show.bs.modal'];
    assert.ok(showHandler, 'show.bs.modal ハンドラが無い');

    // 新規登録: 要員登録 / 新規作成
    values['#eng-id'] = '';
    showHandler();
    assert.strictEqual(texts['#engineerModalTitle'], 'engineer.new');
    assert.strictEqual(texts['#engineerSaveLabel'], 'common.create');

    // 編集（id あり）: 要員編集 / 更新
    values['#eng-id'] = '307';
    showHandler();
    assert.strictEqual(texts['#engineerModalTitle'], 'engineer.edit');
    assert.strictEqual(texts['#engineerSaveLabel'], 'common.update');

    // 編集後に新規を開き直したら戻る
    values['#eng-id'] = '';
    showHandler();
    assert.strictEqual(texts['#engineerModalTitle'], 'engineer.new');
    assert.strictEqual(texts['#engineerSaveLabel'], 'common.create');

    console.log('issue269 engineer edit modal: ok');
}

main();
