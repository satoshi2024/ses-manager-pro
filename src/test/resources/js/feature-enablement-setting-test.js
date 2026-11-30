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

const NAMES = ['settingKind', 'settingText', 'periodText', 'codeList', 'visibleSinceText', 'toJstInput', 'changePeriodOrText',
    'confirmSetting'];
const scope = new Function('env', 'with (env) {\n const PERIOD_KINDS = ["DAYS", "DURATION", "TEXT"]; const REASON_MAX = 500;\n'
    + NAMES.map(functionSource).join('\n') + '\nreturn {' + NAMES.join(', ') + '};\n}');

const KINDS = {'nf07.dsar.due-days': 'DAYS', 'nf07.dsar.package-max-age': 'DURATION', 'nf07.dsar.identity-rule-ref': 'TEXT'};

function harness() {
    const h = {fields: {}, dialogs: [], previews: [], messages: []};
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
        previewSetting: (key, value) => h.previews.push([key, value]),
        request: () => ({then: () => ({catch: () => ({then: () => {}})})}),
        API: '', Toast: {}, reloadViews: () => {}
    });
    return h;
}

/** 入力の dialog を開き、欄の値を入れて「次へ」を押した結果（進めなければ null）。 */
function submit(setting, fields) {
    const h = harness();
    h.api.changePeriodOrText(setting);
    h.fields = fields;
    const result = h.dialogs[0].preConfirm();
    if (result === false) {
        assert.ok(h.messages.length > 0, '進めない時は理由を出す');
        return null;
    }
    h.confirmed({isConfirmed: true, value: result});
    return h.previews[0];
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
    '数値でない入力を「未設定に戻す」と取り違えない（P3-7）': function () {
        const setting = {key: 'nf07.dsar.due-days', kind: 'DAYS', value: '30', set: true};
        assert.strictEqual(submit(setting, {'#feSettingValue': {value: '', validity: {badInput: true}}}), null);
        assert.strictEqual(submit(setting, {'#feSettingValue': {value: '', validity: {badInput: false}}}), null);
        assert.deepStrictEqual(submit(setting, {'#feSettingValue': {value: '31', validity: {}}}), ['nf07.dsar.due-days', '31']);
    },
    '未設定に戻すのは印を付けた時だけ（P3-7・8）': function () {
        const setting = {key: 'nf07.dsar.package-max-age', kind: 'DURATION', value: 'PT1H30M', set: true};
        assert.strictEqual(submit(setting, {'#feSettingValue': {value: '', validity: {}}, '#feSettingUnit': {value: ''}}), null,
            '画面で編集できない書き方の値を、そのまま進めても消さない');
        assert.deepStrictEqual(submit(setting, {'#feSettingValue': {value: '', validity: {}}, '#feSettingUnit': {value: ''},
            '#feSettingClear': {checked: true}}), ['nf07.dsar.package-max-age', null]);
        assert.deepStrictEqual(submit(setting, {'#feSettingValue': {value: '12', validity: {}}, '#feSettingUnit': {value: 'h'},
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
    }
};

let failed = 0;
Object.keys(tests).forEach(function (name) {
    try {
        tests[name]();
        console.log('ok   ' + name);
    } catch (e) {
        failed++;
        console.log('FAIL ' + name + '\n     ' + (e && e.message));
    }
});
process.exit(failed ? 1 : 0);
