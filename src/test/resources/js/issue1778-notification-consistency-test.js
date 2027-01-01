/* #1778: ベルの未読件数と一覧が食い違った時、「通知はありません」のまま残さない。実行: node <this> */
const fs = require('fs');
const path = require('path');
const assert = require('assert');

const source = fs.readFileSync(path.resolve(__dirname, '../../../..',
    'src/main/resources/static/js/common.js'), 'utf8');
const start = source.indexOf('        load: async function() {', source.indexOf('    notification: {'));
const end = source.indexOf('        updateBadge:', start);
assert(start > 0 && end > start, 'SES.notification.load を取り出せること');
const loadSource = source.slice(start, end).trim().replace(/,$/, '').replace(/^load: /, '');

async function run(responses) {
    const log = [];
    const SES = {
        api: {
            get: async url => {
                log.push(url);
                const value = responses[url].shift();
                if (value instanceof Error) throw value;
                return value;
            }
        },
        notification: {
            render: list => log.push('render:' + list.length),
            renderError: () => log.push('error'),
            updateBadge: count => log.push('badge:' + count)
        }
    };
    const load = new Function('SES', 'document', 'return (' + loadSource + ');')(SES, { getElementById: () => ({}) });
    await load();
    return log.filter(entry => !entry.startsWith('/')).join(',');
}

const LIST = '/api/notifications';
const COUNT = '/api/notifications/unread-count';
(async () => {
    assert.strictEqual(await run({ [LIST]: [[1, 2]], [COUNT]: [2] }), 'render:2,badge:2');
    assert.strictEqual(await run({ [LIST]: [[]], [COUNT]: [0] }), 'render:0,badge:0');
    assert.strictEqual(await run({ [LIST]: [[], [1, 2, 3]], [COUNT]: [3] }), 'render:0,badge:3,render:3', '取り直して表示する');
    assert.strictEqual(await run({ [LIST]: [[], []], [COUNT]: [12] }), 'render:0,badge:12,error', '空のままなら再試行を案内する');
    assert.strictEqual(await run({ [LIST]: [[], new Error('x')], [COUNT]: [12] }), 'render:0,badge:12,error');
    assert.strictEqual(await run({ [LIST]: [[1]], [COUNT]: [new Error('x')] }), 'render:1', '件数の失敗で一覧を消さない（#1232）');
    assert.strictEqual(await run({ [LIST]: [new Error('x')], [COUNT]: [] }), 'error');
    console.log('ok - 通知の件数と一覧');
})().catch(error => { console.error(error); process.exit(1); });
