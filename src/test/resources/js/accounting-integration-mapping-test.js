const fs = require('fs');
const vm = require('vm');
const assert = require('assert');

// accounting-integration.js は読み込み時に $(document).ready だけを呼ぶ。
const sandbox = {
  console,
  document: {},
  window: {},
  $: function () { return { ready: function () {} }; }
};
sandbox.window = sandbox;
vm.createContext(sandbox);
vm.runInContext(fs.readFileSync('src/main/resources/static/js/modules/accounting-integration.js', 'utf8'), sandbox);

const resolve = sandbox.AccountingIntegration.resolveInternalCodeOnTypeChange;
function expectResolved(actual, value, autoFilled) {
  assert.strictEqual(actual.value, value);
  assert.strictEqual(actual.autoFilled, autoFilled);
}
assert.strictEqual(typeof resolve, 'function');

// 新規登録: 空欄で顧客取引先へ切替えると既定値 CUST- が自動入力される
let r = resolve('', null, 'CUSTOMER_PARTNER');
expectResolved(r, 'CUST-', 'CUST-');

// #1605: 自動入力の CUST- のまま部門（既定値なし）へ切替えると空欄になる
r = resolve(r.value, r.autoFilled, 'SECTION');
expectResolved(r, '', null);

// 部門から顧客取引先へ戻すと既定値が再び入る
r = resolve(r.value, r.autoFilled, 'CUSTOMER_PARTNER');
expectResolved(r, 'CUST-', 'CUST-');

// 自動入力のまま既定値のある種別へ切替えると差し替わる
r = resolve('CUST-', 'CUST-', 'BP_PARTNER');
expectResolved(r, 'BP-', 'BP-');
r = resolve('SALES_DEFAULT', 'SALES_DEFAULT', 'COST_CENTER');
expectResolved(r, '', null);

// ユーザーが入力した値は、既定値のない種別へ切替えても消えない
r = resolve('MY-SECTION-1', null, 'SECTION');
expectResolved(r, 'MY-SECTION-1', null);
// 既定値のある種別へ切替えても手入力値は上書きされない
r = resolve('CUST-123', null, 'BP_PARTNER');
expectResolved(r, 'CUST-123', null);
// 手で打った CUST-（自動入力ではない）も消えない
r = resolve('CUST-', null, 'SECTION');
expectResolved(r, 'CUST-', null);

// 自動入力後に書き足した値（CUST-99）は手入力として残る
r = resolve('CUST-99', 'CUST-', 'SECTION');
expectResolved(r, 'CUST-99', null);

// === #1674: 種別切替で一覧から自動入力した外部ID・名称だけを消す ===
const resolveExternal = sandbox.AccountingIntegration.resolveExternalOnTypeChange;
assert.strictEqual(typeof resolveExternal, 'function');
// 一覧から選んだ値（自動入力と一致）は種別切替で空欄になる
expectResolved(resolveExternal('201', '201'), '', null);
expectResolved(resolveExternal('売上高', '売上高'), '', null);
// 手入力値・既存マッピングの値（自動入力ではない）は消えない
expectResolved(resolveExternal('201', null), '201', null);
expectResolved(resolveExternal('MY-ID', null), 'MY-ID', null);
// 自動入力後に書き換えた値は手入力として残る
expectResolved(resolveExternal('202', '201'), '202', null);
// 空欄はそのまま
expectResolved(resolveExternal('', null), '', null);
expectResolved(resolveExternal(null, '201'), '', null);

console.log('accounting-integration mapping internal code tests passed');

// === #1613: loadMappingOptions の外部ID案内文リセット・遅延応答ガード ===
function createDeferred() {
  const doneHandlers = [];
  const failHandlers = [];
  return {
    promise: {
      done(fn) { doneHandlers.push(fn); return this; },
      fail(fn) { failHandlers.push(fn); return this; }
    },
    resolve(res) { doneHandlers.forEach((fn) => fn(res)); },
    reject(err) { failHandlers.forEach((fn) => fn(err)); }
  };
}

function createMappingSandbox() {
  const MANUAL_HINT = '一覧に無い場合は下の欄へ直接入力できます。一覧から選ぶと外部システムIDと名称が入ります。';
  const UNAVAILABLE_HINT = 'freeeの一覧を取得できませんでした（未接続など）。外部システムIDを直接入力してください';
  const i18nAttrs = {
    'data-manual-entry-hint': MANUAL_HINT,
    'data-external-options-unavailable': UNAVAILABLE_HINT,
    'data-select-from-list': '一覧から選択（任意）'
  };

  function createSelect() {
    const el = {
      visible: false,
      markup: '',
      value: '',
      empty() { el.markup = ''; return el; },
      hide() { el.visible = false; return el; },
      show() { el.visible = true; return el; },
      html(v) {
        if (arguments.length === 0) return el.markup;
        el.markup = v;
        return el;
      },
      find(selector) {
        const match = /^option\[value="([\s\S]*)"\]$/.exec(selector);
        const found = Boolean(match && el.markup.includes('value="' + match[1] + '"'));
        return { length: found ? 1 : 0 };
      },
      val(v) {
        if (arguments.length === 0) return el.value;
        el.value = v;
        return el;
      }
    };
    return el;
  }

  function createValueEl(initialValue) {
    let value = initialValue;
    return {
      val(v) {
        if (arguments.length === 0) return value;
        value = v;
        return this;
      }
    };
  }

  const elements = {
    '#i18n-data': {
      length: 1,
      attr(name) { return i18nAttrs[name]; }
    },
    '#accountingCanManage': { length: 1 },
    '#modalObjectType': createValueEl(''),
    '#modalConnId': createValueEl('1'),
    '#modalInternalCode': createValueEl(''),
    '#modalExternalId': createValueEl(''),
    '#modalInternalSelect': createSelect(),
    '#modalExternalSelect': createSelect(),
    '#modalExternalHint': {
      value: MANUAL_HINT,
      text(v) {
        if (arguments.length === 0) return this.value;
        this.value = v;
        return this;
      }
    }
  };

  const requests = [];
  const $ = function (selector) {
    if (selector && typeof selector === 'object') {
      return { ready: function () {} };
    }
    return elements[selector] || { length: 0 };
  };
  $.ajax = function (options) {
    const deferred = createDeferred();
    requests.push({ url: options.url, type: options.type, deferred });
    return deferred.promise;
  };

  const sandbox = {
    console,
    document: {},
    window: {},
    CSS: { escape: (s) => String(s) },
    $
  };
  sandbox.window = sandbox;
  vm.createContext(sandbox);
  vm.runInContext(fs.readFileSync('src/main/resources/static/js/modules/accounting-integration.js', 'utf8'), sandbox);

  return {
    MANUAL_HINT,
    UNAVAILABLE_HINT,
    elements,
    requests,
    load: sandbox.AccountingIntegration.loadMappingOptions,
    lastExternalRequest() {
      return requests.filter((req) => req.url.includes('/external-options')).pop();
    },
    externalRequestCount() {
      return requests.filter((req) => req.url.includes('/external-options')).length;
    }
  };
}

// ケース1: 空種別(SECTION)選択後に別種別(TAX_SALES_10)へ切替えると開始時点で既定案内へ戻り、成功後も維持される
{
  const env = createMappingSandbox();
  env.elements['#modalObjectType'].val('SECTION');
  env.load();
  env.lastExternalRequest().deferred.resolve({ code: 200, data: [] });
  assert.strictEqual(env.elements['#modalExternalHint'].text(), env.UNAVAILABLE_HINT);
  assert.strictEqual(env.elements['#modalExternalSelect'].visible, false);

  env.elements['#modalObjectType'].val('TAX_SALES_10');
  env.elements['#modalExternalId'].val('101');
  env.load();
  // 応答前（開始時点）で既定案内に戻っていること
  assert.strictEqual(env.elements['#modalExternalHint'].text(), env.MANUAL_HINT);

  env.lastExternalRequest().deferred.resolve({
    code: 200,
    data: [{ value: '101', label: '課税売上10% (101)' }]
  });
  assert.strictEqual(env.elements['#modalExternalHint'].text(), env.MANUAL_HINT);
  assert.strictEqual(env.elements['#modalExternalSelect'].visible, true);
  assert.strictEqual(env.elements['#modalExternalSelect'].val(), '101');
}

// ケース2: .fail() 後に別種別(ACCOUNT_SALES)で取得成功すると既定案内へ戻る
{
  const env = createMappingSandbox();
  env.elements['#modalObjectType'].val('SECTION');
  env.load();
  env.lastExternalRequest().deferred.reject({ status: 500 });
  assert.strictEqual(env.elements['#modalExternalHint'].text(), env.UNAVAILABLE_HINT);

  env.elements['#modalObjectType'].val('ACCOUNT_SALES');
  env.load();
  assert.strictEqual(env.elements['#modalExternalHint'].text(), env.MANUAL_HINT);
  env.lastExternalRequest().deferred.resolve({
    code: 200,
    data: [{ value: '201', label: '売上高 (201)' }]
  });
  assert.strictEqual(env.elements['#modalExternalHint'].text(), env.MANUAL_HINT);
  assert.strictEqual(env.elements['#modalExternalSelect'].visible, true);
}

// ケース3: 同じ種別(SECTION)を再取得して候補が返った場合も既定案内へ戻る（部門作成後など）
{
  const env = createMappingSandbox();
  env.elements['#modalObjectType'].val('SECTION');
  env.load();
  env.lastExternalRequest().deferred.resolve({ code: 200, data: [] });
  assert.strictEqual(env.elements['#modalExternalHint'].text(), env.UNAVAILABLE_HINT);

  env.load();
  assert.strictEqual(env.elements['#modalExternalHint'].text(), env.MANUAL_HINT);
  env.lastExternalRequest().deferred.resolve({
    code: 200,
    data: [{ value: '301', label: '開発部 (301)' }]
  });
  assert.strictEqual(env.elements['#modalExternalHint'].text(), env.MANUAL_HINT);
  assert.strictEqual(env.elements['#modalExternalSelect'].visible, true);
}

// ケース4a: 別種別へ切替後、前の種別の遅延 .fail() が返っても最新結果を上書きしない
{
  const env = createMappingSandbox();
  env.elements['#modalObjectType'].val('SECTION');
  env.load();
  const staleFailReq = env.lastExternalRequest();

  env.elements['#modalObjectType'].val('TAX_SALES_10');
  env.load();
  const latestReq = env.lastExternalRequest();
  latestReq.deferred.resolve({
    code: 200,
    data: [{ value: '101', label: '課税売上10% (101)' }]
  });
  staleFailReq.deferred.reject({ status: 500 });

  assert.strictEqual(env.elements['#modalExternalHint'].text(), env.MANUAL_HINT);
  assert.strictEqual(env.elements['#modalExternalSelect'].visible, true);
}

// ケース4b: 同じ種別で再取得後、1回目の遅延空応答が返っても最新結果を上書きしない
{
  const env = createMappingSandbox();
  env.elements['#modalObjectType'].val('SECTION');
  env.load();
  const staleEmptyReq = env.lastExternalRequest();

  env.load();
  const latestReq = env.lastExternalRequest();
  latestReq.deferred.resolve({
    code: 200,
    data: [{ value: '301', label: '開発部 (301)' }]
  });
  staleEmptyReq.deferred.resolve({ code: 200, data: [] });

  assert.strictEqual(env.elements['#modalExternalHint'].text(), env.MANUAL_HINT);
  assert.strictEqual(env.elements['#modalExternalSelect'].visible, true);
}

// ケース5: HTTP 200 かつ res.code !== 200 の場合は候補空扱いとなりエラー案内へ切り替わる
{
  const env = createMappingSandbox();
  env.elements['#modalObjectType'].val('SECTION');
  env.load();
  env.lastExternalRequest().deferred.resolve({ code: 500, data: null });

  assert.strictEqual(env.elements['#modalExternalHint'].text(), env.UNAVAILABLE_HINT);
  assert.strictEqual(env.elements['#modalExternalSelect'].visible, false);
}

// ケース6: 非管理者または connectionId 空での呼出時も external-options を呼ばず既定案内へ戻る
{
  const env = createMappingSandbox();
  env.elements['#modalExternalHint'].text(env.UNAVAILABLE_HINT);
  env.elements['#accountingCanManage'].length = 0;
  env.elements['#modalObjectType'].val('TAX_SALES_10');
  env.load();
  assert.strictEqual(env.externalRequestCount(), 0);
  assert.strictEqual(env.elements['#modalExternalHint'].text(), env.MANUAL_HINT);

  env.elements['#accountingCanManage'].length = 1;
  env.elements['#modalConnId'].val('');
  env.elements['#modalExternalHint'].text(env.UNAVAILABLE_HINT);
  env.load();
  assert.strictEqual(env.externalRequestCount(), 0);
  assert.strictEqual(env.elements['#modalExternalHint'].text(), env.MANUAL_HINT);
}

console.log('accounting-integration mapping external hint reset tests passed');
