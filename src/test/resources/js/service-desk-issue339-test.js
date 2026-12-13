const fs = require('fs');
const vm = require('vm');
const assert = require('assert');
const labels = {
  'error.serviceDesk.requestNotFound': '指定されたリクエストが見つかりません',
  'servicedesk.detail.notFoundHint': '対象の問い合わせが見つかりません。一覧に戻って確認してください。',
  'servicedesk.msg.detailLoadFailed': '詳細データの取得に失敗しました',
  'common.loading': '読み込み中...'
};
// 詳細画面の要素を記録する最小のjQuery代替。loadDetailの失敗経路を実際に動かす（#339）。
const elements = new Map();
function el(selector) {
  if (!elements.has(selector)) {
    const e = {
      selector, length: 1, textValue: '読み込み中...', htmlValue: '', disabled: false, classes: new Set(),
      data: () => 99999999,
      on: () => e,
      text: function (v) { if (v === undefined) return e.textValue; e.textValue = v; return e; },
      html: function (v) { if (v === undefined) return e.htmlValue; e.htmlValue = v; return e; },
      empty: function () { e.htmlValue = ''; e.textValue = ''; return e; },
      append: function () { return e; },
      find: function () { return el(selector + ' *'); },
      replaceWith: function () { return e; },
      addClass: function (c) { e.classes.add(c); return e; },
      removeClass: function (c) { e.classes.delete(c); return e; },
      toggleClass: function (c, on) { if (on === undefined ? !e.classes.has(c) : on) e.classes.add(c); else e.classes.delete(c); return e; },
      prop: function (name, v) { if (name === 'disabled') e.disabled = v; return e; },
      val: () => ''
    };
    elements.set(selector, e);
  }
  return elements.get(selector);
}
let ajaxOptions = null;
const ajaxCalls = [];
function $(arg) {
  if (typeof arg === 'function') { arg(); return el('document'); }
  return el(arg);
}
$.ajax = (options) => { ajaxOptions = options; ajaxCalls.push(options); };
const sandbox = {
  console, $, window: {},
  SES: { i18n: { t: (k) => labels[k] || k }, csrf: { header: () => ({}) } }
};
sandbox.window = sandbox;
vm.createContext(sandbox);
vm.runInContext(fs.readFileSync('src/main/resources/static/js/modules/service-desk.js', 'utf8'), sandbox);

assert(ajaxOptions && ajaxOptions.url === '/api/service-desk/requests/99999999', '詳細APIが呼ばれること');
// 404応答を流し込む。
ajaxOptions.error({ status: 404, responseJSON: { message: '指定されたリクエストが見つかりません' } });

assert.strictEqual(el('#subjectHeader').textValue, '指定されたリクエストが見つかりません');
assert.strictEqual(el('#requestNoBadge').textValue, '-');
assert(el('#descriptionText').textValue.includes('一覧に戻って'), el('#descriptionText').textValue);
assert(el('#commentsContainer').htmlValue.includes('見つかりません'), el('#commentsContainer').htmlValue);
assert(el('#slaCardBody').htmlValue.includes('見つかりません'), el('#slaCardBody').htmlValue);
assert(!el('#subjectHeader').textValue.includes('読み込み中'), '読み込み中表示が残らないこと');
assert.strictEqual(el('#commentForm :input').disabled, true, 'コメント投稿欄が無効化されること');
assert.strictEqual(el('#statusActionButtons').htmlValue, '', '操作ボタンが残らないこと');
// 詳細エラー時は編集ボタン・編集フォームも無効化され、旧versionで保存できない（#339 L4）。
assert.strictEqual(el('#editRequestBtn').disabled, true, '編集ボタンが無効化されること');
assert.strictEqual(el('#editRequestForm :input').disabled, true, '編集フォームが無効化されること');

// 詳細取得成功で編集が有効化され、候補は顧客文脈付きで取得される。
const detailCall = ajaxCalls.find((c) => c.url === '/api/service-desk/requests/99999999');
detailCall.success({ code: 200, data: {
  id: 99999999, customerId: 42, requestNo: 'REQ-1', status: 'RECEIVED', priority: 'P1',
  category: 'SYSTEM', subject: '件名', description: '本文', version: 3,
  ownerUserId: null, ownerUserName: null, customerName: '顧客', createdAt: '2026-01-01T09:00:00',
  reopenCount: 0, comments: [], stateEvents: [], currentSlaClock: null, csatScore: null
} });
assert.strictEqual(el('#editRequestBtn').disabled, false, '取得成功で編集ボタンが有効化されること');
assert(ajaxCalls.some((c) => c.url === '/api/service-desk/requests/owner-options?customerId=42'),
  '担当者候補が顧客文脈付きで取得されること: ' + ajaxCalls.map((c) => c.url).join(','));

// 再読込失敗（同じ詳細取得のerror）で再び無効化される。
detailCall.error({ status: 500, responseJSON: { message: '取得失敗' } });
assert.strictEqual(el('#editRequestBtn').disabled, true, '再読込失敗で編集ボタンが無効化されること');
assert.strictEqual(el('#editRequestForm :input').disabled, true, '再読込失敗で編集フォームが無効化されること');
console.log('ok');
