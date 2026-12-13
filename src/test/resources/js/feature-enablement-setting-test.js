/*
 * ENT-FE-C3b: 機能の開放の設定の入力と表示（feature-enablement.js の関数を原文から取り出して呼ぶ）。
 * 実行: node src/test/resources/js/feature-enablement-setting-test.js
 */
'use strict';
const fs = require('fs');
const path = require('path');
const assert = require('assert');

const source = fs.readFileSync(path.join(__dirname, '../../../main/resources/static/js/modules/feature-enablement.js'), 'utf8');

/** 関数の宣言を原文のまま取り出す（字下げ4つの閉じ括弧まで）。 */
function functionSource(name) {
    const start = source.indexOf('    function ' + name + '(');
    assert.ok(start >= 0, name + ' が見つかりません');
    return source.substring(start, source.indexOf('\n    }\n', start) + 7);
}

const NAMES = ['settingKind', 'settingText', 'periodText', 'codeList', 'visibleSinceText', 'toJstInput', 'changeSetting',
    'changePeriodOrText', 'previewSettingInDialog', 'showDialogFailure', 'confirmSetting', 'eventDetail', 'partText', 'settingChange',
    'settingChangeText', 'failure', 'failed', 'executeOpen'];
const scope = new Function('env', 'with (env) {\n const PERIOD_KINDS = ["DAYS", "DURATION", "TEXT"]; const REASON_MAX = 500;\n'
    + NAMES.map(functionSource).join('\n') + '\nreturn {' + NAMES.join(', ') + '};\n}');

const KINDS = {'nf02-customer-portal.visible-since': 'DATETIME', 'nf07.dsar.due-days': 'DAYS', 'nf07.dsar.package-max-age': 'DURATION', 'nf07.dsar.identity-rule-ref': 'TEXT'};

function harness() {
    const h = {fields: {}, dialogs: [], previews: [], messages: [], errors: [], reopened: [], opening: null,
        ajaxCalls: [], ajaxResult: null, ajaxFailure: null, confirmedSettings: []};
    const element = function (selector) {
        const field = h.fields[selector] || {};
        return {val: () => field.value, prop: (name) => field[name], length: h.fields[selector] ? 1 : 0, 0: field, get: () => field};
    };
    h.api = scope({
        t: function (key) { return [key].concat(Array.prototype.slice.call(arguments, 1)).join('|'); },
        esc: function (text) { return String(text); },
        $: element,
        document: {getElementById: (id) => h.fields['#' + id] || null},
        state: {settings: Object.keys(KINDS).map((key) => ({key: key, kind: KINDS[key]}))},
        dialog: function (options) { h.dialogs.push(options); return {then: function (f) { h.confirmed = f; }}; },
        Swal: {showValidationMessage: (text) => h.messages.push(text)},
        changeCodeList: () => {},
        confirmSetting: (key, preview) => h.confirmedSettings.push([key, preview]),
        request: () => ({then: () => ({catch: () => ({then: () => {}})})}),
        ajax: (method, url, body, handledByScreen) => {
            h.ajaxCalls.push([method, url, body, handledByScreen]);
            if (h.opening) return Promise.reject(h.opening);
            return h.ajaxFailure ? Promise.reject(h.ajaxFailure) : Promise.resolve(h.ajaxResult);
        },
        openUnit: (key, notice) => h.reopened.push([key, notice]),
        unitName: (key) => key,
        API: '', Toast: {error: (text) => h.errors.push(text), success: () => {}}, reloadViews: () => {}
    });
    return h;
}

/** 入力の dialog を開き、欄の値を入れて「次へ」を押した結果（進めなければ null。進めば preview の問い合わせの [key, value]）。 */
async function submit(setting, fields) {
    const h = harness();
    h.ajaxResult = {direction: 'WIDEN', before: null, after: 'x', version: 0};
    h.api.changePeriodOrText(setting);
    h.fields = fields;
    const result = await h.dialogs[0].preConfirm();
    if (result === false) {
        assert.ok(h.messages.length > 0, '進めない時は理由を出す');
        return null;
    }
    h.confirmed({isConfirmed: true, value: result});
    const call = h.ajaxCalls[0];
    return [decodeURIComponent(call[1].split('/')[2]), call[2].value];
}

const tests = {
    '手順書の名称は数字だけでも日数や時間数として表示しない（P3-6）': function () {
        const api = harness().api;
        assert.strictEqual(api.settingText('nf07.dsar.identity-rule-ref', '2026'), '2026');
        assert.strictEqual(api.settingText('nf07.dsar.identity-rule-ref', '2026h'), '2026h');
        assert.strictEqual(api.settingText('nf07.dsar.due-days', '30'), 'featureEnablement.setting.days|30');
        assert.strictEqual(api.settingText('nf07.dsar.package-max-age', '30'), 'featureEnablement.setting.days|30');
        assert.strictEqual(api.settingText('nf07.dsar.package-max-age', '12h'), 'featureEnablement.setting.hours|12');
        assert.strictEqual(api.settingText('nf07.dsar.due-days', '12h'), '12h');
    },
    '数値でない入力を「未設定に戻す」と取り違えない（P3-7）': async function () {
        const setting = {key: 'nf07.dsar.due-days', kind: 'DAYS', value: '30', set: true};
        assert.strictEqual(await submit(setting, {'#feSettingValue': {value: '', validity: {badInput: true}}}), null);
        assert.strictEqual(await submit(setting, {'#feSettingValue': {value: '', validity: {badInput: false}}}), null);
        assert.deepStrictEqual(await submit(setting, {'#feSettingValue': {value: '31', validity: {}}}), ['nf07.dsar.due-days', '31']);
    },
    '未設定に戻すのは印を付けた時だけ（P3-7・8）': async function () {
        const setting = {key: 'nf07.dsar.package-max-age', kind: 'DURATION', value: 'PT1H30M', set: true};
        assert.strictEqual(await submit(setting, {'#feSettingValue': {value: '', validity: {}}, '#feSettingUnit': {value: ''}}), null,
            '画面で編集できない書き方の値を、そのまま進めても消さない');
        assert.deepStrictEqual(await submit(setting, {'#feSettingValue': {value: '', validity: {}}, '#feSettingUnit': {value: ''},
            '#feSettingClear': {checked: true}}), ['nf07.dsar.package-max-age', null]);
        assert.deepStrictEqual(await submit(setting, {'#feSettingValue': {value: '12', validity: {}}, '#feSettingUnit': {value: 'h'},
            '#feSettingClear': {checked: false}}), ['nf07.dsar.package-max-age', '12h']);
        const h = harness();
        h.api.changePeriodOrText(setting);
        assert.ok(h.dialogs[0].html.indexOf('id="feSettingClear"') >= 0, '設定済みなら印を出す');
        const unset = harness();
        unset.api.changePeriodOrText({key: 'nf07.dsar.due-days', kind: 'DAYS', value: null, set: false});
        assert.ok(unset.dialogs[0].html.indexOf('id="feSettingClear"') < 0, '未設定なら印を出さない');
    },
    '初めての設定と未設定に戻す変更は、長くする変更の警告を出さない（P3-7）': function () {
        const shown = function (direction) {
            const h = harness();
            h.api.confirmSetting('nf07.dsar.due-days', {direction: direction, before: null, after: '30', version: 0});
            return h.dialogs[0];
        };
        assert.ok(shown('SET').html.indexOf('featureEnablement.settingSet') >= 0);
        assert.ok(shown('SET').html.indexOf('settingWiden') < 0 && shown('SET').html.indexOf('settingNarrow') < 0);
        assert.ok(shown('CLEAR').html.indexOf('featureEnablement.settingClear') >= 0);
        assert.ok(shown('CLEAR').html.indexOf('settingWiden') < 0 && shown('CLEAR').html.indexOf('settingNarrow') < 0);
        assert.ok(shown('WIDEN').html.indexOf('settingWiden.nf07.dsar.due-days') >= 0);
        assert.ok(shown('NARROW').html.indexOf('settingNarrow.nf07.dsar.due-days') >= 0);
        ['SET', 'CLEAR', 'WIDEN'].forEach((direction) => assert.strictEqual(shown(direction).icon, 'warning', direction));
    },
    '手順書の名称は初めての設定と未設定に戻す変更でも進行中の請求の警告を出す（c3b P3-1）': function () {
        const warning = 'featureEnablement.settingInProgress.nf07.dsar.identity-rule-ref';
        const shown = function (key, direction) {
            const h = harness();
            h.api.confirmSetting(key, {direction: direction, before: null, after: null, version: 0});
            return h.dialogs[0].html;
        };
        ['SET', 'CLEAR'].forEach((direction) => {
            assert.ok(shown('nf07.dsar.identity-rule-ref', direction).indexOf(warning) >= 0, direction);
            assert.ok(shown('nf07.dsar.due-days', direction).indexOf('settingInProgress') < 0, direction);
        });
        assert.ok(shown('nf07.dsar.identity-rule-ref', 'WIDEN').indexOf('settingWiden.nf07.dsar.identity-rule-ref') >= 0);
    },
    '設定の変更の履歴は以前の書き方の行も読める（c2 P3-18）': function () {
        const api = harness().api;
        const key = 'nf02-customer-portal.visible-since';
        const shown = 'featureEnablement.setting.jst|2026-11-01 09:00';
        assert.strictEqual(api.settingChangeText(key, 'before=-;after=2026-11-01T09:00:00+09:00'),
            'featureEnablement.setting.unset → ' + shown);
        assert.strictEqual(api.settingChangeText(key, 'before=2026-11-01T09:00:00+09:00;after=-'),
            shown + ' → featureEnablement.setting.unset');
        assert.strictEqual(api.settingChangeText(key, '{"before":null,"after":"2026-11-01T09:00:00+09:00"}'),
            'featureEnablement.setting.unset → ' + shown);
        assert.strictEqual(api.settingChangeText(key, 'broken'), '-');
    },
    '開く操作の失敗は log に同じ番号の行がある時だけ番号を出す（c12b P3-8）': async function () {
        const shown = async function (status, body) {
            const h = harness();
            h.opening = h.api.failure({status: status, responseJSON: body, getResponseHeader: () => 'corr-1'});
            h.api.executeOpen('NF04', {version: 0, operationFingerprint: 'f'}, '理由');
            await new Promise((resolve) => setImmediate(resolve));
            return h.errors;
        };
        const reference = ' featureEnablement.reference|corr-1';
        assert.deepStrictEqual(await shown(400, {code: 400, message: '使えない文字'}), ['使えない文字']);
        assert.deepStrictEqual(await shown(403, {code: 403, message: '権限'}), ['権限']);
        assert.deepStrictEqual(await shown(409, {code: 409, message: '総スイッチ'}), ['総スイッチ' + reference]);
        assert.deepStrictEqual(await shown(500, {code: 500, message: 'エラー'}), ['エラー' + reference]);
    },
    '不正な値では dialog を閉じず欄の下に理由を出し入力を残す（#383）': async function () {
        const cases = [
            [{key: 'nf07.dsar.due-days', kind: 'DAYS', value: '30', set: true}, '400',
                '日数は、1から 366 までの整数で入力してください'],
            [{key: 'nf07.dsar.identity-rule-ref', kind: 'TEXT', value: '手順書 第1版', set: true}, 'TBD',
                '手順書の名称と版は、4文字から 64文字までの1行の文で入力してください']];
        for (const [setting, entered, message] of cases) {
            const h = harness();
            h.ajaxFailure = {code: 400, message: message};
            h.api.changePeriodOrText(setting);
            h.fields = {'#feSettingValue': {value: entered}};
            const result = await h.dialogs[0].preConfirm();
            assert.strictEqual(result, false, 'false で Swal は閉じない: ' + entered);
            assert.deepStrictEqual(h.messages, [message], '項目別の理由を dialog の中に出す');
            assert.strictEqual(h.fields['#feSettingValue'].value, entered, '入力した値を残す');
            assert.deepStrictEqual(h.errors, [], 'トーストは出さない');
            assert.strictEqual(h.ajaxCalls[0][3], true, '共通トースト抑止の印を付ける');
            assert.strictEqual(h.ajaxCalls[0][2].value, entered);
        }
        // 日時の設定も同じ（同画面の横掃）
        const h = harness();
        h.ajaxFailure = {code: 400, message: '日時の形が正しくありません'};
        h.api.changeSetting('nf02-customer-portal.visible-since');
        h.fields = {'#feSettingValue': {value: '2026-13-01T00:00'}};
        assert.strictEqual(await h.dialogs[0].preConfirm(), false);
        assert.deepStrictEqual(h.messages, ['日時の形が正しくありません']);
        assert.strictEqual(h.fields['#feSettingValue'].value, '2026-13-01T00:00');
    },
    '正しい値では確認の dialog へ進み、実行の失敗でも理由の入力を残す（#383）': async function () {
        const h = harness();
        h.ajaxResult = {direction: 'WIDEN', before: '30', after: '31', version: 1};
        h.api.changePeriodOrText({key: 'nf07.dsar.due-days', kind: 'DAYS', value: '30', set: true});
        h.fields = {'#feSettingValue': {value: '31'}};
        const preview = await h.dialogs[0].preConfirm();
        assert.strictEqual(preview.after, '31');
        h.confirmed({isConfirmed: true, value: preview});
        assert.strictEqual(h.dialogs.length, 2, '確認の dialog が開く');
        h.fields = {'#feSettingReason': {value: '延ばす理由'}, '#feSettingAck': {checked: true}};
        h.ajaxFailure = {code: 409, message: '他の管理者が先に変えました'};
        assert.strictEqual(await h.dialogs[1].preConfirm(), false, '実行の失敗でも閉じない');
        assert.deepStrictEqual(h.messages, ['他の管理者が先に変えました']);
        assert.strictEqual(h.fields['#feSettingReason'].value, '延ばす理由', '理由の入力を残す');
        h.ajaxFailure = null;
        assert.strictEqual(await h.dialogs[1].preConfirm(), '延ばす理由', '直して実行できれば進む');
    }
};

(async function () {
    let failed = 0;
    for (const name of Object.keys(tests)) {
        try {
            await tests[name]();
            console.log('ok   ' + name);
        } catch (e) {
            failed++;
            console.log('FAIL ' + name + '\n     ' + (e && e.message));
        }
    }
    process.exit(failed ? 1 : 0);
})();
