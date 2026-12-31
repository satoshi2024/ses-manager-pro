/*
 * #1673: 切断中の休暇申請で英語の「Failed to fetch」だけが出ないこと。
 * SES.errorText と SES.api の例外文言が画面の言語になり、休暇申請画面が
 * 送信できたか確認できない案内（leave.networkError）を使うことを実物のJSで確かめる。
 * 応答喪失でも起きるため「送信されていない」と断定しない。
 * 実行: node src/test/resources/js/issue1673-network-error-text-test.js
 */
'use strict';
const fs = require('fs');
const path = require('path');
const vm = require('vm');
const assert = require('assert');

const ROOT = path.resolve(__dirname, '../../../..');
const read = rel => fs.readFileSync(path.join(ROOT, rel), 'utf8');

function loadCommon(fetchStub) {
    const sandbox = {
        console,
        URLSearchParams,
        setTimeout,
        fetch: fetchStub,
        document: {
            addEventListener() {}, createElement: () => ({}), body: {},
            getElementById: () => null, querySelector: () => null,
            querySelectorAll: () => [], cookie: ''
        },
        SES_MESSAGES: {
            'error.networkCheck': '通信エラーが発生しました。ネットワーク接続を確認してください。',
            'error.processFailed': '処理に失敗しました。',
            'error.http.403': 'アクセス権限がありません。',
            'error.server': 'サーバーエラーが発生しました',
            'error.sessionExpiredRelogin': 'セッションが切れました。再ログインしてください。',
            'error.my.notLinked': 'ログインアカウントに要員が紐付いていません',
            'my.notLinked.guide': '管理者へ紐付けを依頼してください'
        },
        $: () => ({})
    };
    sandbox.window = sandbox;
    vm.createContext(sandbox);
    vm.runInContext(read('src/main/resources/static/js/common.js'), sandbox,
        { filename: 'common.js' });
    const toasts = [];
    sandbox.SES.toast.error = message => toasts.push(message);
    return { sandbox, toasts };
}

async function main() {
    // ---- SES.errorText: 生の英語を出さない ----
    const { sandbox } = loadCommon(async () => { throw new TypeError('Failed to fetch'); });
    const errorText = sandbox.SES.errorText;
    assert.strictEqual(errorText(new TypeError('Failed to fetch'), 'fallback'),
        '通信エラーが発生しました。ネットワーク接続を確認してください。');
    assert.strictEqual(errorText(new TypeError('Failed to fetch'), 'fallback', '送信可否不明案内'),
        '送信可否不明案内', '通信失敗時の専用文言を優先する');
    assert.strictEqual(errorText(new SyntaxError('Unexpected token < in JSON'), 'fallback'),
        '通信エラーが発生しました。ネットワーク接続を確認してください。');
    assert.strictEqual(errorText(new Error('サーバーの理由'), 'fallback'), 'サーバーの理由',
        'サーバーの文言はそのまま出す');
    assert.strictEqual(errorText('サーバーの理由', 'fallback'), 'サーバーの理由');
    assert.strictEqual(errorText(null, 'fallback'), 'fallback');
    assert.strictEqual(errorText(new Error(''), 'fallback'), 'fallback');

    // ---- SES.api: fetch失敗の例外文言も画面の言語 ----
    await assert.rejects(sandbox.SES.api.post('/api/my/leave', {}), error =>
        error.networkError === true
        && error.message === '通信エラーが発生しました。ネットワーク接続を確認してください。');

    // ---- SES.api: 403・500・401 の例外文言も画面の言語 ----
    const response = (status, message) => ({
        status, redirected: false, url: '/api/x',
        headers: { get: () => 'application/json' },
        json: async () => ({ code: status, message, data: null })
    });
    const forbidden = loadCommon(async () => response(403, 'このactionへのアクセス権限がありません'));
    await assert.rejects(forbidden.sandbox.SES.api.get('/api/x'), error =>
        error.status === 403 && error.message === 'アクセス権限がありません。');
    const server = loadCommon(async () => response(500, null));
    await assert.rejects(server.sandbox.SES.api.get('/api/x'), error =>
        error.status === 500 && error.message === 'サーバーエラーが発生しました');
    const unauthorized = loadCommon(async () => response(401, null));
    unauthorized.sandbox.SES.pwa = { sessionExpired() {} };
    unauthorized.sandbox.location = { href: '' };
    await assert.rejects(unauthorized.sandbox.SES.api.get('/api/x'), error =>
        error.status === 401
        && error.message === 'セッションが切れました。再ログインしてください。');

    // ---- 休暇申請画面: 申請等の通信失敗は送信可否不明案内、生の error.message を出さない ----
    const leaveMy = read('src/main/resources/static/js/modules/leave-my.js');
    assert.ok(leaveMy.includes("t('leave.networkError'"), '送信可否不明案内のkeyを使う');
    assert.ok(leaveMy.includes('送信できたか確認できません。一覧を確認してください'),
        '未送信と断定せず一覧確認を案内する');
    assert.ok(!leaveMy.includes('送信されていません'), '未送信と断定しない');
    assert.strictEqual((leaveMy.match(/catch\(showSubmitError\)/g) || []).length, 4,
        '申請・取消・取下げ・再提出の全入口で送信可否不明案内を使う');
    assert.ok(!leaveMy.includes('error.message'), '生の例外文言を出さない');

    // ---- 4言語bundleに leave.networkError がある ----
    for (const bundle of ['messages.properties', 'messages_en.properties',
            'messages_zh_CN.properties', 'messages_ko.properties']) {
        const line = read('src/main/resources/' + bundle).split('\n')
            .find(l => l.startsWith('leave.networkError='));
        assert.ok(line, bundle + ' に leave.networkError がある');
        assert.ok(!/送信されていません|has not been submitted|제출되지 않았습니다|尚未提交/.test(line),
            bundle + ' は未送信と断定しない: ' + line);
    }

    console.log('issue1673-network-error-text-test: OK');
}

main().catch(error => {
    console.error(error);
    process.exit(1);
});
