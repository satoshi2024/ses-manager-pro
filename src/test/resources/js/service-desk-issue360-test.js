// #360: 社内限定（ポータル対象外）の問い合わせでは返信の既定が社内限定メモになり、
// 公開設定の返信にも「ポータル公開」とだけのバッジを付けないことを実物のJSで確かめる。
const fs = require('fs');
const vm = require('vm');
const assert = require('assert');

const messages = {};
for (const line of fs.readFileSync('src/main/resources/messages.properties', 'utf8').split(/\r?\n/)) {
  const i = line.indexOf('=');
  if (i > 0 && !line.startsWith('#')) messages[line.slice(0, i)] = line.slice(i + 1);
}
const sandbox = {
  console,
  $: () => ({ length: 0 }),
  SES: { i18n: { t: (key) => messages[key] || key } },
};
vm.createContext(sandbox);
vm.runInContext(fs.readFileSync('src/main/resources/static/js/modules/service-desk.js', 'utf8'), sandbox);

// 既定値: ポータル対象のときだけ公開返信、それ以外（値なし含む）は社内限定メモ。
assert.strictEqual(sandbox.defaultCommentVisibility(true), 'PORTAL_VISIBLE');
assert.strictEqual(sandbox.defaultCommentVisibility(false), 'INTERNAL');
assert.strictEqual(sandbox.defaultCommentVisibility(undefined), 'INTERNAL');

// バッジ: 公開設定でも対象外なら現在は顧客に非表示と分かる表示になる。
const hidden = sandbox.commentVisibilityBadge('PORTAL_VISIBLE', false);
assert(hidden.includes('現在は顧客に非表示'), hidden);
assert(!hidden.includes('>ポータル公開<'), hidden);
const visible = sandbox.commentVisibilityBadge('PORTAL_VISIBLE', true);
assert(visible.includes(messages['servicedesk.comment.portalBadge']), visible);
const internal = sandbox.commentVisibilityBadge('INTERNAL', true);
assert(internal.includes(messages['servicedesk.comment.internalBadge']), internal);
// 未知の公開範囲は公開側へ倒さない。
assert(sandbox.commentVisibilityBadge('PUBLIC', true)
  .includes(messages['servicedesk.comment.internalBadge']));
console.log('ok');
