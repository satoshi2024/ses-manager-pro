// #1444 派遣コンプライアンス管理: 権限取得が失敗しても
// 「権限情報読み込み中...」が残らず、失敗表示＋再試行に切り替わること
const fs = require('fs');
const vm = require('vm');
const assert = require('assert');

const messages = {
  'compliance.gate.capabilityLoading': '権限情報読み込み中...',
  'compliance.gate.capabilityLoadFailed': '権限情報の取得に失敗しました',
  'common.listRetry': 'もう一度',
  'js.common.error_network': '通信エラーが発生しました',
  'js.common.error_fetch': 'データの取得に失敗しました'
};

let noteHtml = '<span class="badge bg-secondary">権限情報読み込み中...</span>';
let retryButton = null;
let ajaxOpts = null;
let ajaxCalls = 0;
let toastErrors = [];

const noteEl = {
  html(value) {
    if (value === undefined) return noteHtml;
    noteHtml = value;
    retryButton = noteHtml.includes('data-ses-list-retry') ? {} : null;
    return this;
  },
  find() { return retryButton ? [retryButton] : []; },
  toggle() { return this; },
  hide() { return this; }
};

const sandbox = {
  console,
  document: {},
  Toast: { error: m => toastErrors.push(m) },
  SES: {
    i18n: { t: (key, fallback) => messages[key] || fallback || key },
    escapeHtml: s => String(s),
    listLoadError: {
      buttonHtml: () => '<button type="button" data-ses-list-retry>もう一度</button>'
    }
  }
};
sandbox.window = sandbox;
// 画面の他要素は chainable な空スタブで受ける（本テストの対象は権限バッジのみ）
const chainStub = new Proxy(function () {}, {
  get(target, prop) {
    if (prop === 'length') return 0;
    if (prop === Symbol.iterator) return function* () {};
    return chainStub;
  },
  apply() { return chainStub; }
});
sandbox.$ = function (arg) {
  if (arg === sandbox.document) return { ready() {} };
  if (arg === '#gateCapabilityNote') return noteEl;
  return chainStub;
};
sandbox.$.ajax = function (opts) { ajaxOpts = opts; ajaxCalls++; };
vm.createContext(sandbox);
vm.runInContext(
  fs.readFileSync('src/main/resources/static/js/modules/compliance-gate.js', 'utf8'), sandbox);

// --- 500（error）で読み込み中バッジが失敗表示＋再試行へ切り替わる
sandbox.loadCapabilities();
assert.strictEqual(ajaxCalls, 1);
assert(noteHtml.includes('権限情報読み込み中...'), 'loading badge while fetching');
ajaxOpts.error({ status: 500, responseJSON: { message: 'server error' } });
assert(!noteHtml.includes('権限情報読み込み中...'), 'loading badge must not remain after 500');
assert(noteHtml.includes('権限情報の取得に失敗しました'), 'failure badge after 500');
assert(noteHtml.includes('data-ses-list-retry'), 'retry button after 500');
assert(retryButton && typeof retryButton._sesRetry === 'function', 'retry bound');

// --- 再試行で読み込み中に戻り、通信切断（abort/status 0）でも失敗表示になる
retryButton._sesRetry();
assert.strictEqual(ajaxCalls, 2, 'retry refetches capabilities');
assert(noteHtml.includes('権限情報読み込み中...'), 'loading badge again on retry');
ajaxOpts.error({ status: 0, statusText: 'abort' });
assert(!noteHtml.includes('権限情報読み込み中...'), 'loading badge must not remain after abort');
assert(noteHtml.includes('権限情報の取得に失敗しました'), 'failure badge after abort');

// --- HTTP 200 でも code !== 200 は失敗表示になる
sandbox.loadCapabilities();
ajaxOpts.success({ code: 500, message: 'ng' });
assert(!noteHtml.includes('権限情報読み込み中...'), 'loading badge must not remain on code !== 200');
assert(noteHtml.includes('権限情報の取得に失敗しました'), 'failure badge on code !== 200');

// --- 共通の読み込み表示差し替え（#1232）も権限バッジ文言を対象に含む
const common = fs.readFileSync('src/main/resources/static/js/common.js', 'utf8');
assert(common.includes("'compliance.gate.capabilityLoading'"),
  'common loadingTexts includes capabilityLoading');

console.log('issue1444 compliance gate capability ok');
