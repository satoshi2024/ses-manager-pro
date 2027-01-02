// システム設定画面

// マスキング表示対象キー（漏洩すると第三者に悪用されうる機微情報。サーバー側と同じキー一覧）
const MASKED_CONFIG_KEYS = ['notification.webhook-url'];

$(document).ready(function() {
    loadConfigs();
});

function loadConfigs() {
    $.get('/api/system-configs', function(res) {
        if (res.code === 200 && res.data) {
            renderConfigs(res.data);
        } else {
            Toast.error(res.message || SES.i18n.t('common.msg.fetchFail'));
        }
    }).fail(function(err) {
        if (!err || !err.status) {
            Toast.error(SES.i18n.t('common.msg.networkError'));
        }
    });
}

function formatConfigDescription(desc) {
    if (!desc) return '';
    return String(desc)
        .replace(/長期Bench/g, '長期待機')
        .replace(/Bench警告/g, '待機警告')
        .replace(/\(autoRenew=1\)/g, '（自動更新有効）')
        .replace(/\(true\/false\)/g, '（true / false）');
}

// 説明文はDBに日本語で保存されているため、systemConfig.desc.<キー> の翻訳を使う（#544）。
// 日本語でも翻訳を優先する: DBの説明には開発番号（#1023等）や列名（billing_amount）が
// 混ざっているものがあり、そのまま出すと利用者に見えてしまう（#1235）。
// 翻訳の無いキー（法人別の動的キー等）はDBの説明をそのまま表示する。保存時は表示文ではなくDBの説明を送り返す。
function configDescription(key, rawDesc) {
    const messages = window.SES_MESSAGES || {};
    const translated = messages['systemConfig.desc.' + key];
    if (translated) return translated;
    return formatConfigDescription(rawDesc);
}

// #1688: 画面を開いた時の値。保存時は変わった行だけを expectedValue 付きで送り、
// 別の管理者の変更を古い画面の値で戻さない（サーバーは競合したら409で全体を断る）。
let originalConfigValues = {};
// 伏せ字項目（Webhook URL）は値を知らないため、開いた時のfingerprintを保持し、
// 保存時に送り返して別の管理者の先行変更を409で検知させる（PR #1702 review 低2）。
let originalConfigFingerprints = {};

// 一覧APIが返す入力の規則（型・範囲・選択肢）。規則の無いキーはサーバーの検証に任せる。
let configInputRules = {};

function configFormatError(key, value) {
    const rule = configInputRules[key];
    const text = String(value == null ? '' : value).trim();
    if (!rule || text === '') return null;
    if (rule.allowed) {
        return rule.allowed.indexOf(value) !== -1 ? null
            : SES.i18n.t('error.config.invalidValue.choice', [key, rule.allowed.join(' / ')]);
    }
    const number = Number(text);
    if (!/^[+-]?(\d+\.?\d*|\.\d+)(e[+-]?\d+)?$/i.test(text)) {
        return SES.i18n.t(rule.type === 'INT' ? 'error.config.invalidValue.integer' : 'error.config.invalidValue.number', [key]);
    }
    if (rule.type === 'INT' && !Number.isInteger(number)) return SES.i18n.t('error.config.invalidValue.integer', [key]);
    const low = rule.min != null && number < Number(rule.min);
    const high = rule.max != null && number > Number(rule.max);
    if (!low && !high) return null;
    if (rule.min != null && rule.max != null) return SES.i18n.t('error.config.invalidValue.range', [key, rule.min, rule.max]);
    return low ? SES.i18n.t('error.config.invalidValue.min', [key, rule.min])
        : SES.i18n.t('error.config.invalidValue.max', [key, rule.max]);
}

function renderConfigs(configs) {
    originalConfigValues = {};
    originalConfigFingerprints = {};
    configInputRules = {};
    configs.forEach(function(c) {
        if (c.inputRule) configInputRules[c.configKey] = c.inputRule;
        originalConfigValues[c.configKey] = c.configValue != null ? String(c.configValue) : '';
        if (c.valueFingerprint != null) {
            originalConfigFingerprints[c.configKey] = String(c.valueFingerprint);
        }
    });
    const $body = $('#configTableBody');
    if (!configs.length) {
        $body.html('<tr><td colspan="3" class="text-center text-muted py-4">' + SES.i18n.t('common.msg.noData') + '</td></tr>');
        return;
    }
    let html = '';
    configs.forEach(function(c) {
        const key = escapeHtml(c.configKey);
        const val = c.configValue != null ? escapeHtml(c.configValue) : '';
        const rawDesc = c.description != null ? c.description : '';
        const displayDesc = escapeHtml(configDescription(c.configKey, rawDesc));
        const isMasked = MASKED_CONFIG_KEYS.indexOf(c.configKey) !== -1;
        const inputType = isMasked ? 'password' : 'text';
        // 単位の紛らわしいキーには画面側の注記を添える(DBのdescriptionは変更しない)。
        // 注記は .cfg-desc とは別要素に置き、保存時に説明へ混入しないようにする。
        const unitNote = unitNoteFor(c.configKey, c.configValue);
        const noteHtml = unitNote ? `<div class="text-warning-emphasis small mt-1"><i class="bi bi-info-circle me-1"></i>${escapeHtml(unitNote)}</div>` : '';
        html += `
            <tr data-key="${key}">
                <td class="text-light small"><code class="text-info">${key}</code></td>
                <td><input type="${inputType}" autocomplete="new-password" class="form-control form-control-sm bg-dark border-secondary text-light cfg-value" value="${val}" aria-label="${key}"></td>
                <td class="text-muted small"><span class="cfg-desc" data-raw-desc="${escapeHtml(rawDesc)}">${displayDesc}</span>${noteHtml}</td>
            </tr>`;
    });
    $body.html(html);
}

function saveConfigs() {
    markInvalidConfig(null);
    const configs = [];
    $('#configTableBody tr[data-key]').each(function() {
        const key = $(this).data('key');
        const value = $(this).find('.cfg-value').val();
        const original = Object.prototype.hasOwnProperty.call(originalConfigValues, key)
            ? originalConfigValues[key] : '';
        if (value === original) {
            return; // #1688: 変えていない行は送らない（他人の変更を古い値で戻さない）
        }
        const $descEl = $(this).find('.cfg-desc');
        const row = {
            configKey: key,
            configValue: value,
            // 画面を開いた時の値。サーバーは現在の値と違えば409で全体を断る
            expectedValue: original,
            // 画面側注記・表示整形を除いた元の説明のみを送る
            description: $descEl.attr('data-raw-desc') != null ? $descEl.attr('data-raw-desc') : $descEl.text()
        };
        if (Object.prototype.hasOwnProperty.call(originalConfigFingerprints, key)) {
            // 伏せ字項目は値の代わりに、開いた時のfingerprintを送る
            row.expectedValueFingerprint = originalConfigFingerprints[key];
        }
        configs.push(row);
    });

    // 形式の誤りは、確認コードを求める前に知らせる（#1844）。最終の検証はサーバーが行う
    for (const row of configs) {
        const invalid = configFormatError(row.configKey, row.configValue);
        if (invalid) {
            markInvalidConfig(invalid);
            Toast.error(invalid);
            return;
        }
    }

    $.ajax({
        url: '/api/system-configs',
        method: 'PUT',
        contentType: 'application/json',
        data: JSON.stringify(configs),
        success: function(res) {
            if (res.code === 200) {
                Toast.success(SES.i18n.t('systemConfig.msg.saveSuccess'));
                // 開いた時の値を最新の保存結果へ合わせる（次の保存で誤って競合にしない）
                loadConfigs();
            } else {
                markInvalidConfig(res.message);
                Toast.error(res.message || SES.i18n.t('common.msg.saveFail'));
            }
        },
        error: function(xhr) {
            const msg = (xhr.responseJSON && xhr.responseJSON.message) || SES.i18n.t('common.msg.saveFail');
            markInvalidConfig(msg);
            Toast.error(msg);
        }
    });
}

// #545: 検証エラーのメッセージは不正な設定キーを「キー」または "キー" で含むため、その行の入力欄を強調して表示位置へ移る。
function markInvalidConfig(message) {
    $('#configTableBody .cfg-value').removeClass('is-invalid').removeAttr('aria-invalid');
    if (!message) return;
    let first = null;
    $('#configTableBody tr[data-key]').each(function() {
        const key = String($(this).attr('data-key'));
        if (message.indexOf('「' + key + '」') !== -1 || message.indexOf('"' + key + '"') !== -1) {
            const $input = $(this).find('.cfg-value');
            $input.addClass('is-invalid').attr('aria-invalid', 'true');
            if (!first) first = $input;
        }
    });
    if (first) {
        first[0].scrollIntoView({ block: 'center' });
        first.trigger('focus');
    }
}

// 単位が紛らわしい設定キーの注記(小数/百分率)。i18n から取得。
function unitNoteFor(key, value) {
    // #1025: 抵触日の上限は既定36か月。既存値をmigrationで変えていないため、
    // 36と違う環境では注意を出す（値そのものは書き換えない）。
    if ((key === 'compliance.limitation.workplace-months'
            || key === 'compliance.limitation.organization-months')
            && String(value == null ? '' : value).trim() !== '36') {
        return SES.i18n.t('systemConfig.note.limitationMonthsNot36');
    }
    if (key === 'billing.tax-rate') return SES.i18n.t('systemConfig.note.taxRate');
    if (key === 'commission.rate') return SES.i18n.t('systemConfig.note.commissionRate');
    if (key && key.indexOf('forecast.win-rate.') === 0) return SES.i18n.t('systemConfig.note.winRate');
    return '';
}

function escapeHtml(s) {
    return String(s).replace(/[&<>"']/g, function(c) {
        return { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c];
    });
}
