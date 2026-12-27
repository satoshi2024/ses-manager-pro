// 結合テストR6 労働条件カードの回帰（#1322・#1325・#1326・#1330・#1333・#1336・#1341）。
// 実JSを vm で読み込み、ajax は捕捉して任意の順序で応答させる。
const fs = require('fs');
const vm = require('vm');
const assert = require('assert');

const MESSAGES = {
  'laborCondition.revertDraftCreated':
    'この版の終了後（{0}〜）に有効な労働条件が無くなるため、元の条件に戻す復帰版の下書きを自動作成しました。内容を確認して確定してください。',
  'laborCondition.revertDraftExists':
    'この版の終了後（{0}〜）に有効な労働条件が無くなります。既にある下書きを確認して確定してください。',
  'laborCondition.termType': '期間の定め',
  'laborCondition.contractStartDate': '契約開始日',
  'laborCondition.continuousStartDate': '通算開始日',
  'laborCondition.salaryRaiseFlag': '昇給の有無',
  'laborCondition.laborDifference': '労働条件と食い違う項目があります',
  'laborCondition.missingForConfirm': '確定に足りない項目: {0}件（{1}）',
  'laborCondition.modalTitleFor': '労働条件（{0}）',
  'laborCondition.createForOffer': '労働条件を作る'
};

// common.js の SES.i18n.t と同じ規則（{0} がある文では第2引数は差し込み値、
// 配列＋末尾文字列なら末尾が予備の文）。
function i18nT(key, ...args) {
  let msg = MESSAGES[key] || null;
  let fallback = null;
  if (args.length >= 2 && typeof args[args.length - 1] === 'string'
      && (Array.isArray(args[0]) || (args[0] !== null && typeof args[0] === 'object'))) {
    fallback = args.pop();
  } else if (args.length >= 1 && typeof args[args.length - 1] === 'string') {
    if (!(msg && /\{(\d+|[a-zA-Z_][a-zA-Z0-9_]*)\}/.test(msg))) fallback = args.pop();
  }
  if (!msg) msg = fallback || key;
  if (args.length === 0) return msg;
  if (Array.isArray(args[0])) args = args[0];
  args.forEach((v, i) => { msg = msg.replace('{' + i + '}', String(v)); });
  return msg;
}

function makeSandbox() {
  const elements = {};
  const jq = {};
  const ajaxCalls = [];
  const readyCallbacks = [];
  const toasts = [];
  const swalCalls = [];
  let swalConfirmed = true;
  let allowanceRows = [];

  function element(id) {
    if (!elements[id]) {
      elements[id] = {
        id, value: '', tagName: 'INPUT', options: [], dataset: {},
        innerHTML: '', checked: false, scrolled: 0,
        getAttribute(name) { return name === 'data-target-type' ? 'engineer' : null; },
        addEventListener() {},
        appendChild() {},
        insertAdjacentHTML() {},
        scrollIntoView() { this.scrolled++; }
      };
    }
    return elements[id];
  }
  function jqStub(selector) {
    if (!jq[selector]) {
      jq[selector] = {
        selector, length: 0, htmlValue: null, textValue: null, toggles: [],
        prop() { return this; },
        toggleClass(cls, on) { this.toggles.push([cls, on]); return this; },
        text(v) { if (v === undefined) return this.textValue; this.textValue = v; return this; },
        html(v) { if (v === undefined) return this.htmlValue; this.htmlValue = v; return this; },
        val(v) { if (v === undefined) return ''; return this; },
        attr() { return this; },
        empty() { return this; },
        append() { return this; },
        on() { return this; },
        removeClass() { return this; },
        addClass() { return this; }
      };
    }
    return jq[selector];
  }
  const documentStub = {
    getElementById: element,
    querySelectorAll(sel) { return sel === '.lc-allowance-row' ? allowanceRows : []; },
    createElement() { return { value: '', textContent: '' }; }
  };
  const $ = arg => (arg === documentStub
    ? { ready(fn) { readyCallbacks.push(fn); } }
    : jqStub(String(arg)));
  $.ajax = options => { ajaxCalls.push(options); };
  $.get = () => {};

  const sandbox = {
    console, $, document: documentStub, URLSearchParams,
    bootstrap: { Modal: {
      getInstance: () => ({ hide() {} }),
      getOrCreateInstance: () => ({ show() {} })
    } },
    Toast: {
      success() {}, error(m) { toasts.push(['error', m]); },
      info(m) { toasts.push(['info', m]); }
    },
    SES: {
        menu: { can: () => true },
      escapeHtml: s => String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;'),
      i18n: { t: i18nT }
    },
    Swal: {
      fire(options) {
        swalCalls.push(options);
        return Promise.resolve({ isConfirmed: swalConfirmed });
      }
    }
  };
  sandbox.window = sandbox;
  sandbox.location = { search: '?id=10' };
  sandbox.confirm = () => true;
  vm.createContext(sandbox);
  return {
    sandbox, element, jqStub, ajaxCalls, readyCallbacks, toasts, swalCalls,
    setSwalConfirmed(v) { swalConfirmed = v; },
    setAllowanceRows(rows) { allowanceRows = rows; },
    run(file) {
      vm.runInContext(fs.readFileSync(
        'src/main/resources/static/js/modules/' + file, 'utf8'), sandbox);
    },
    runReady() { readyCallbacks.splice(0).forEach(fn => fn()); },
    respond(urlPart, data) {
      const idx = ajaxCalls.findIndex(c => c.url.includes(urlPart));
      assert.ok(idx >= 0, 'ajax not found: ' + urlPart
        + ' / calls=' + ajaxCalls.map(c => c.url).join(','));
      const call = ajaxCalls.splice(idx, 1)[0];
      call.success({ code: 200, data });
      return call;
    }
  };
}

const item = {
  id: 5, version: 2, previousId: 7, status: 'DRAFT', revisionReason: 'CHANGE',
  effectiveFrom: '2027-04-01', effectiveTo: null, termType: 'INDEFINITE',
  contractStartDate: '2026-04-01', contractEndDate: null,
  workplaceInitial: 'あ'.repeat(200), jobInitial: '開発',
  workStartTime: '09:00', workEndTime: '18:00', allowances: [],
  changedFields: ['wageAmount']
};

async function main() {
  // ===== #1333 読み込み完了前の判定 + #1341 ボタン配置 =====
  {
    const env = makeSandbox();
    env.run('labor-condition.js');
    env.run('candidate.js');
    env.runReady(); // 労働条件一覧の ajax が飛ぶ（まだ応答しない）
    assert.strictEqual(env.sandbox.LaborConditionCard.isLoaded(), false);
    // 内定候補者の詳細が先に表示されても、案内はまだ出ない。
    env.sandbox.renderCandidateDetail({
      version: 1, currentStage: '内定', name: '候補者', convertedEngineerId: null
    });
    assert.deepStrictEqual(env.toasts, [], '読み込み前に案内を出さない');
    // 確定済みの労働条件がある一覧が返れば、案内は出ない。
    env.respond('/api/labor-conditions?engineerId=',
      { canEdit: true, currentId: 5, items: [{ ...item, status: 'CONFIRMED' }],
        dispatchDifferences: [] });
    assert.strictEqual(env.sandbox.LaborConditionCard.isLoaded(), true);
    assert.strictEqual(env.sandbox.LaborConditionCard.hasConditions(), true);
    assert.deepStrictEqual(env.toasts, [], '労働条件がある時は案内を出さない');
    // #1473: 左の文に最低幅を確保し、ボタンは下の行へ回せる（縮まない固定にしない）。
    const html = env.jqStub('#labor-condition-list').htmlValue;
    assert.ok(!html.includes('flex-shrink-0'), 'ボタン側を縮まない固定にしない');
    assert.ok(html.includes('flex:1 1 240px'), '左の文に最低幅がある');
    assert.ok(html.includes('flex-wrap'), '収まらなければボタンが下の行へ回る');
    assert.ok(html.includes('text-nowrap'), 'ボタンの字が折り返さない');
    assert.ok(html.includes('min-width:0'), '左の文が縮んで折り返す');
    assert.ok(html.includes('text-break'), '長い就業場所が折り返す');
  }
  {
    // 労働条件が無い時は、読み込み完了後に案内が出る。
    const env = makeSandbox();
    env.run('labor-condition.js');
    env.run('candidate.js');
    env.runReady();
    env.sandbox.renderCandidateDetail({
      version: 1, currentStage: '内定', name: '候補者', convertedEngineerId: null
    });
    assert.deepStrictEqual(env.toasts, []);
    env.respond('/api/labor-conditions?engineerId=',
      { canEdit: true, items: [], dispatchDifferences: [] });
    assert.deepStrictEqual(env.toasts, [['info', '労働条件を作る']]);
    assert.strictEqual(env.element('labor-condition-card').scrolled, 1);
  }

  // ===== #1326 割増率の初期値と注意 + #1325 手当行 + #1321 previousId =====
  {
    const env = makeSandbox();
    env.run('labor-condition.js');
    env.runReady();
    env.respond('/api/labor-conditions?engineerId=',
      { canEdit: true, items: [item], dispatchDifferences: [] });
    const card = env.sandbox.LaborConditionCard;
    card.openNew();
    assert.strictEqual(env.element('lc-overtimePremiumRate').value, '25');
    assert.strictEqual(env.element('lc-holidayPremiumRate').value, '35',
      '休日割増率の初期値35');
    assert.strictEqual(env.element('lc-lateNightPremiumRate').value, '25',
      '深夜割増率の初期値25');
    const warning = env.jqStub('#lc-premium-warning');
    const lastToggle = () => warning.toggles[warning.toggles.length - 1];
    assert.deepStrictEqual(lastToggle(), ['d-none', true], '初期値では注意なし');
    env.element('lc-holidayPremiumRate').value = '10';
    card.checkPremium();
    assert.deepStrictEqual(lastToggle(), ['d-none', false], '休日を下げたら注意');
    env.element('lc-holidayPremiumRate').value = '35';
    env.element('lc-lateNightPremiumRate').value = '0';
    card.checkPremium();
    assert.deepStrictEqual(lastToggle(), ['d-none', false], '深夜を下げたら注意');
    env.element('lc-lateNightPremiumRate').value = '25';
    env.element('lc-overtimePremiumRate').value = '20';
    card.checkPremium();
    assert.deepStrictEqual(lastToggle(), ['d-none', false], '時間外を下げたら注意');

    // 編集保存: previousId を送り、名前なし手当（額あり）は捨てずに送る。
    card.openEdit(5);
    const row = values => ({
      querySelector(cls) { return { value: values[cls] || '' }; }
    });
    env.setAllowanceRows([
      row({ '.lc-allowance-name': '', '.lc-allowance-amount': '30000',
            '.lc-allowance-method': '名前なし' }),
      row({}) // 完全に空の行は除く
    ]);
    card.save();
    const put = env.ajaxCalls.find(c => c.method === 'PUT');
    assert.ok(put, 'PUT が飛ぶ');
    const body = JSON.parse(put.data);
    assert.strictEqual(body.previousId, 7, '編集保存で previousId を送る');
    assert.strictEqual(body.allowances.length, 1, '空行だけ除く');
    assert.strictEqual(body.allowances[0].name, '', '名前なし手当を捨てない');
    assert.strictEqual(body.allowances[0].amount, 30000);
  }

  // ===== #1336 確認ダイアログ + #1322 復帰版警告の2重化 =====
  {
    const env = makeSandbox();
    env.run('labor-condition.js');
    env.runReady();
    env.respond('/api/labor-conditions?engineerId=',
      { canEdit: true, items: [item], dispatchDifferences: [] });
    const card = env.sandbox.LaborConditionCard;

    // キャンセルしたら確定も削除もしない。
    env.setSwalConfirmed(false);
    card.confirm(5);
    card.remove(5);
    await new Promise(r => setImmediate(r));
    assert.strictEqual(env.swalCalls.length, 2, '確定・削除とも確認が出る');
    assert.ok(env.swalCalls[0].text.includes('変えられません'));
    assert.ok(!env.ajaxCalls.some(c => c.url.includes('/confirm')),
      'キャンセルで確定APIを呼ばない');
    assert.ok(!env.ajaxCalls.some(c => c.method === 'DELETE'),
      'キャンセルで削除APIを呼ばない');

    // 確認したら確定し、復帰版の警告は1重で日付入り。
    env.setSwalConfirmed(true);
    card.confirm(5);
    await new Promise(r => setImmediate(r));
    env.respond('/confirm', {
      revertDraftId: 9, revertDraftCreated: true,
      revertDraftEffectiveFrom: '2027-07-01'
    });
    const warning = env.swalCalls[env.swalCalls.length - 1];
    assert.strictEqual(warning.text,
      'この版の終了後（2027-07-01〜）に有効な労働条件が無くなるため、'
      + '元の条件に戻す復帰版の下書きを自動作成しました。内容を確認して確定してください。',
      '警告文が2重にならない');

    card.remove(5);
    await new Promise(r => setImmediate(r));
    assert.ok(env.ajaxCalls.some(c => c.method === 'DELETE'),
      '確認後に削除APIを呼ぶ');
  }

  // ===== #1450 法人の名前 + #1453 失敗表示 + #1462 区切り・必須・題 =====
  {
    const env = makeSandbox();
    env.run('labor-condition.js');
    env.runReady();
    env.ajaxCalls.splice(0)[0].error({ responseJSON: null });
    const failedHtml = env.jqStub('#labor-condition-list').htmlValue;
    assert.ok(failedHtml.includes('読み込めませんでした') && failedHtml.includes('reload()'),
      '失敗は理由と「もう一度」を出す');
    assert.ok(!failedHtml.includes('まだ登録されていません'), '失敗を「無い」と言わない');

    env.sandbox.LaborConditionCard.reload();
    env.respond('/api/labor-conditions?engineerId=',
      { canEdit: true, items: [item], dispatchDifferences: [] });
    env.jqStub('#det-name').textValue = '架空 太郎';
    const select = env.element('lc-legalEntityId');
    select.tagName = 'SELECT';
    const originalCreate = env.sandbox.document.createElement;
    env.sandbox.document.createElement = () => ({ ...originalCreate(), dataset: {} });
    select.appendChild = option => { select.options.push(option); };
    env.sandbox.LaborConditionCard.openEdit(5); // 法人なしの版
    const lastHidden = id => {
      const toggles = env.jqStub(id).toggles.filter(x => x[0] === 'd-none');
      return toggles[toggles.length - 1][1];
    };
    assert.strictEqual(env.jqStub('#lc-modal-title').textValue, '労働条件（{0}）'.replace('{0}', '架空 太郎'));
    assert.strictEqual(lastHidden('#lc-field-contractEndDate'), true, '無期では契約終了日を出さない');
    assert.strictEqual(lastHidden('#lc-section-renewal'), true, '欄が無い区切りは見出しも出さない');
    assert.strictEqual(lastHidden('#lc-req-contractConclusionDate'), true, '変更の版では締結日は必須でない');
    const fields = env.element('lc-fields').innerHTML;
    assert.strictEqual((fields.match(/id="lc-section-/g) || []).length, 7, '区切りの見出し');

    env.ajaxCalls.length = 0;
    env.sandbox.LaborConditionCard.openNew();
    assert.ok(env.jqStub('#lc-missing').textValue.startsWith('確定に足りない項目: 6件'),
      env.jqStub('#lc-missing').textValue);

    // 更新の上限を新しく付けた・短くした版は、説明した日もサーバーが必須にする。
    const tightened = (previousLimit, limit) => {
      const e = makeSandbox();
      e.run('labor-condition.js');
      e.runReady();
      const fixed = { ...item, termType: 'FIXED_TERM', contractEndDate: '2028-03-31' };
      e.respond('/api/labor-conditions?engineerId=', { canEdit: true, dispatchDifferences: [],
        items: [{ ...fixed, ...limit }, { ...fixed, id: 7, previousId: null, ...previousLimit }] });
      e.sandbox.LaborConditionCard.openEdit(5);
      return !e.jqStub('#lc-missing').textValue.startsWith('確定に必須の項目は');
    };
    const count = n => ({ renewalLimitType: 'COUNT', renewalLimitValue: n });
    assert.strictEqual(tightened({}, count(3)), true, '新しい上限は説明した日が必須');
    assert.strictEqual(tightened(count(5), count(3)), true, '短くした上限も必須');
    assert.strictEqual(tightened(count(3), count(3)), false, '変えなければ必須でない');
    assert.strictEqual(tightened({}, { ...count(3), renewalLimitExplanationDate: '2027-03-01' }), false, '入れれば足りる');

    const withEntity = makeSandbox();
    withEntity.sandbox.document.createElement = () => ({ value: '', textContent: '', dataset: {} });
    const s2 = withEntity.element('lc-legalEntityId');
    s2.tagName = 'SELECT';
    s2.appendChild = option => { option.value = String(option.value); s2.options.push(option); };
    withEntity.run('labor-condition.js');
    withEntity.runReady();
    withEntity.respond('/api/labor-conditions?engineerId=',
      { canEdit: true, items: [{ ...item, legalEntityId: 3 }], dispatchDifferences: [] });
    withEntity.sandbox.LaborConditionCard.openEdit(5);
    assert.strictEqual(s2.options[0].textContent, '読み込み中...', '名前が届くまで番号を出さない');
    withEntity.respond('legal-entities', [{ id: 3, name: '架空商事' }]);
    assert.deepStrictEqual(s2.options.map(o => o.textContent), ['架空商事'], '重複させず名前にする');
  }

  // ===== #1330 派遣の雇用条件カードの項目名 =====
  {
    const env = makeSandbox();
    env.run('engineer-dispatch-employment.js');
    env.runReady();
    env.respond('/dispatch-employment',
      { canEdit: true, employmentType: '契約社員', items: [] });
    env.respond('/api/labor-conditions?engineerId=', {
      dispatchDifferences: ['termType', 'contractStartDate',
        'continuousStartDate', 'salaryRaiseFlag']
    });
    const text = env.jqStub('#dispatch-employment-labor-difference').textValue;
    assert.strictEqual(text,
      '労働条件と食い違う項目があります: 期間の定め、契約開始日、通算開始日、昇給の有無');
    assert.ok(!text.includes('termType'), '英字コードを出さない');
  }

  console.log('labor-condition-card-test: all assertions passed');
}

main().catch(e => { console.error(e); process.exit(1); });
