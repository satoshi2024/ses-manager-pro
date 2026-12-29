// 設定コードでの本人の設定（templates/activation/activate.html）。コードは URL の fragment から受け取ったら、履歴からすぐに消す。
// コード・パスワード・secret・回復コードは、要求の body と画面だけに置き、URL・storage・title には書かない。
document.addEventListener('DOMContentLoaded', function () {
    'use strict';

    var root = document.getElementById('activation');
    if (!root) {
        return;
    }
    var api = window.SesSecurity;
    var message = document.getElementById('activation-message');
    var codeForm = document.getElementById('activation-code-form');
    var codeInput = document.getElementById('activation-code');
    var form = document.getElementById('activation-form');
    var submit = document.getElementById('activation-submit');
    var current = document.getElementById('activation-current-password');
    var next = document.getElementById('activation-new-password');
    var again = document.getElementById('activation-new-password2');
    var confirmation = document.getElementById('activation-confirmation-code');
    var qr = document.getElementById('activation-qr');
    var secret = document.getElementById('activation-secret');
    var code = '';
    var state = null;
    api.prepareCodeInput(confirmation);

    function showError(result) {
        message.textContent = (result && result.message) || root.dataset.msgNetwork || '';
    }

    function toggle(id, shown) {
        document.getElementById(id).classList.toggle('d-none', !shown);
    }

    async function inspect() {
        message.textContent = '';
        var result = await api.call('POST', '/api/auth/activation/inspect', { code: code });
        if (!result.ok || !result.data) {
            showError(result);
            return;
        }
        state = result.data;
        document.getElementById('activation-purpose').textContent = state.purpose === 'INITIAL' ? root.dataset.titleInitial
            : state.purpose === 'PASSWORD_RESET' ? root.dataset.titlePassword
            : state.purpose === 'BREAK_GLASS_RESET' ? root.dataset.titleBreakGlass : root.dataset.titleMfa;
        document.getElementById('activation-account').textContent = state.username || '';
        toggle('activation-current', state.needsCurrentPassword);
        toggle('activation-new', state.needsNewPassword);
        toggle('activation-enroll', state.needsEnrollment);
        toggle('activation-confirm', state.needsEnrollment || state.needsConfirmationCode);
        if (state.needsEnrollment && !await prepare()) {
            return;
        }
        codeForm.classList.add('d-none');
        form.classList.remove('d-none');
    }

    async function prepare() {
        var result = await api.call('POST', '/api/auth/activation/authenticator', { code: code });
        if (!result.ok || !result.data) {
            showError(result);
            return false;
        }
        secret.textContent = api.groupByFour(result.data.secret);
        var parsed = new DOMParser().parseFromString(result.data.qrSvg || '', 'image/svg+xml');
        qr.textContent = '';
        if (parsed.documentElement && parsed.documentElement.nodeName === 'svg') {
            qr.appendChild(document.importNode(parsed.documentElement, true));
        }
        return true;
    }

    codeForm.addEventListener('submit', async function (event) {
        event.preventDefault();
        code = codeInput.value.trim();
        var button = document.getElementById('activation-code-submit');
        button.disabled = true;
        await inspect();
        button.disabled = false;
    });
    document.getElementById('activation-secret-copy').addEventListener('click', function (event) {
        api.copy(secret.textContent.replace(/ /g, ''), event.currentTarget, root.dataset.msgCopied);
    });

    form.addEventListener('submit', async function (event) {
        event.preventDefault();
        message.textContent = '';
        if (state.needsNewPassword && next.value !== again.value) {
            message.textContent = root.dataset.msgMismatch || '';
            return;
        }
        if (submit.disabled) {
            return;
        }
        submit.disabled = true;
        var result = await api.call('POST', '/api/auth/activation/complete', {
            code: code,
            currentPassword: state.needsCurrentPassword ? current.value : null,
            newPassword: state.needsNewPassword ? next.value : null,
            confirmationCode: api.normalizeCode(confirmation.value)
        });
        submit.disabled = false;
        if (!result.ok || !result.data) {
            showError(result);
            return;
        }
        code = '';
        codeInput.value = '';
        [current, next, again, confirmation].forEach(function (input) { input.value = ''; });
        secret.textContent = '';
        qr.textContent = '';
        form.classList.add('d-none');
        if (result.data.recoveryCodes && result.data.recoveryCodes.length) {
            api.showRecoveryCodes(result.data.recoveryCodes, function () { toggle('activation-done', true); });
        } else {
            toggle('activation-done', true);
        }
    });

    // 管理者から受け取った URL の fragment（server へは送られない）。読んだら、戻る操作や画面の共有で見えないように消す
    if (window.location.hash.length > 1) {
        code = window.location.hash.substring(1).trim();
        window.history.replaceState(null, '', window.location.pathname + window.location.search);
        codeInput.value = '';
        inspect();
    }
});
