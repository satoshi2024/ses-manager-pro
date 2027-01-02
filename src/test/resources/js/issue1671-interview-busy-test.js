/*
 * #1671: 開始前の面談で実施済・不参加が規則により disabled でも、
 * 確定・日時変更・取消が止まらないこと。通信中の二度押しは止めること。
 * 実物の interview.js から withBusy を取り出して実行する。
 * 実行: node src/test/resources/js/issue1671-interview-busy-test.js
 */
'use strict';
const fs = require('fs');
const path = require('path');
const assert = require('assert');

const ROOT = path.resolve(__dirname, '../../../..');
const js = fs.readFileSync(
    path.join(ROOT, 'src/main/resources/static/js/modules/interview.js'), 'utf8');

function extractFunction(source, name) {
    const start = source.indexOf('function ' + name + '(');
    assert.ok(start >= 0, name + ' が存在する');
    let depth = 0;
    for (let i = source.indexOf('{', start); i < source.length; i++) {
        if (source[i] === '{') depth++;
        else if (source[i] === '}' && --depth === 0) return source.slice(start, i + 1);
    }
    assert.fail(name + ' の終端が見つからない');
}

let notStartedApplied = 0;
const applyNotStarted = () => { notStartedApplied++; };
const applyMailSendable = () => {};
const current = null;
// eslint-disable-next-line no-eval
const withBusy = eval('(' + extractFunction(js, 'withBusy').replace('function withBusy', 'function') + ')');

const button = disabled => ({ disabled: !!disabled, dataset: {} });

async function main() {
    // 開始前: 確定・日時変更・取消は有効、実施済・不参加は規則で無効（非表示分も含む）。
    const confirm = button(false);
    const reschedule = button(false);
    const cancel = button(false);
    const complete = button(true);
    const noShow = button(true);
    const buttons = [confirm, reschedule, cancel, complete, noShow];

    let started = 0;
    let finish;
    const pending = withBusy(buttons, () => {
        started++;
        return new Promise(resolve => { finish = resolve; });
    });
    assert.ok(pending, '無効ボタンが混ざっていても処理が始まる');
    assert.strictEqual(started, 1);
    assert.ok(confirm.disabled && reschedule.disabled && cancel.disabled,
        '通信中は有効だった操作を止める');

    // 通信中の二度押し（別操作も含む）は始まらない。
    assert.strictEqual(withBusy(buttons, () => { started++; return Promise.resolve(); }), null);
    assert.strictEqual(started, 1, '二度押しで送信が増えない');

    finish();
    await pending;
    assert.ok(!confirm.disabled && !reschedule.disabled && !cancel.disabled,
        '完了後は有効だった操作へ戻る');
    assert.ok(complete.disabled && noShow.disabled,
        '規則で無効だった実施済・不参加は有効化しない');
    assert.ok(notStartedApplied > 0, '完了後に開始前判定を再適用する');

    // 同期例外でも busy 印と無効化を残さない。
    assert.throws(() => withBusy([confirm], () => { throw new Error('boom'); }), /boom/);
    assert.ok(!confirm.disabled && !confirm.dataset.busy, '例外後に再操作できる');

    console.log('issue1671-interview-busy-test: OK');
}

main().catch(error => { console.error(error); process.exit(1); });
