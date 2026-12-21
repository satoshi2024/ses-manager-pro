// 利用者管理の「口座の安全」（templates/user/list.html。ENT-AUTH-E A2・B2・D1）。設定コードの発行・取消しと、ログインの停止の解除。
// 対象が管理者の操作は、server が確認（step-up）と理由を求める。設定コードは発行の応答だけで受け取り、この画面に1回だけ出す。
(function () {
    'use strict';

    const PURPOSES = ['INITIAL', 'PASSWORD_RESET', 'MFA_RESET'];
    let userId = null;
    let state = null;

    function api() {
        return window.SesSecurity;
    }

    function time(value) {
        const parsed = value ? new Date(value) : null;
        return parsed && !isNaN(parsed.getTime()) ? parsed.toLocaleString(SES.i18n.lang) : '';
    }

    function reason() {
        return $.trim($('#account-security-reason').val());
    }

    function showError(result) {
        $('#account-security-message').text((result && result.message) || SES.i18n.t('common.msg.networkError'));
    }

    function resetIssued() {
        $('#account-security-code, #account-security-url').text('');
        $('#account-security-issued').addClass('d-none');
    }

    async function load() {
        const target = userId;
        const result = await api().call('GET', '/api/users/' + target + '/security');
        if (target !== userId) {
            return;
        }
        if (!result.ok || !result.data) {
            showError(result);
            return;
        }
        state = result.data;
        const lines = [state.managed ? (state.enrolled ? SES.i18n.t('user.security.enrolled') : SES.i18n.t('user.security.notEnrolled'))
            : SES.i18n.t('user.security.notManaged')];
        if (state.loginStoppedUntil) {
            lines.push(SES.i18n.t('user.security.loginStopped').replace('{0}', time(state.loginStoppedUntil)));
        }
        if (state.confirmationStoppedUntil) {
            lines.push(SES.i18n.t('user.security.confirmationStopped').replace('{0}', time(state.confirmationStoppedUntil)));
        }
        $('#account-security-state').text(lines.join(' '));
        const list = $('#account-security-activations').empty();
        (state.activations || []).forEach(function (activation) {
            const item = $('<li class="list-group-item d-flex justify-content-between align-items-center gap-2"></li>');
            $('<span class="small"></span>').text(SES.i18n.t('user.security.active')
                .replace('{0}', SES.i18n.t('user.security.purposeName.' + activation.purpose)).replace('{1}', time(activation.expiresAt)))
                .appendTo(item);
            $('<button type="button" class="btn btn-outline-danger btn-sm"></button>').text(SES.i18n.t('user.security.revoke'))
                .on('click', function () { revoke(activation.purpose); }).appendTo(item);
            list.append(item);
        });
        PURPOSES.forEach(function (purpose) {
            const allowed = state.managed && (purpose === 'INITIAL' ? !state.enrolled : true);
            $('#account-security-issue-' + purpose).prop('disabled', !allowed);
        });
        $('#account-security-release').prop('disabled', !(state.loginStoppedUntil || state.confirmationStoppedUntil));
    }

    async function issue(purpose) {
        $('#account-security-message').text('');
        resetIssued();
        // 待つ間に別の利用者を開いたら、前の利用者のコードを今の名前の下に出さない（前の利用者で開き直して再発行する）
        const target = userId;
        const result = await api().callWithStepUp('POST', '/api/users/' + target + '/security/activation',
            { purpose: purpose, reason: reason() || null });
        if (result === null || target !== userId) {
            return;
        }
        if (!result.ok || !result.data || !result.data.code) {
            showError(result);
            return;
        }
        $('#account-security-code').text(result.data.code);
        $('#account-security-url').text(window.location.origin + result.data.path);
        $('#account-security-issued').removeClass('d-none');
        load();
    }

    async function revoke(purpose) {
        const target = userId;
        const result = await api().callWithStepUp('DELETE', '/api/users/' + target + '/security/activation?purpose=' + purpose);
        if (result !== null && target === userId) {
            resetIssued();
            if (!result.ok) {
                showError(result);
            }
            load();
        }
    }

    async function release() {
        $('#account-security-message').text('');
        if (!reason()) {
            $('#account-security-message').text(SES.i18n.t('error.adminOperation.reasonRequired'));
            return;
        }
        const target = userId;
        const result = await api().callWithStepUp('POST', '/api/users/' + target + '/security/login-stop/release', { reason: reason() });
        if (result === null || target !== userId) {
            return;
        }
        if (!result.ok) {
            showError(result);
            return;
        }
        Toast.success(SES.i18n.t('user.security.released'));
        load();
    }

    // 送信元（場所）の合計による停止の解除。特定の利用者に結び付かない
    async function releaseSources() {
        $('#account-security-message').text('');
        if (!reason()) {
            $('#account-security-message').text(SES.i18n.t('error.adminOperation.reasonRequired'));
            return;
        }
        const result = await api().callWithStepUp('POST', '/api/users/login-sources/release', { reason: reason() });
        if (result === null) {
            return;
        }
        if (!result.ok) {
            showError(result);
            return;
        }
        Toast.success(SES.i18n.t('user.security.sourcesReleased'));
    }

    window.openAccountSecurity = function (id, username) {
        userId = id;
        state = null;
        $('#account-security-target').text(username);
        $('#account-security-message, #account-security-state').text('');
        $('#account-security-reason').val('');
        $('#account-security-activations').empty();
        resetIssued();
        bootstrap.Modal.getOrCreateInstance(document.getElementById('accountSecurityModal')).show();
        load();
    };

    // 対象が管理者の作成・role の変更・有効化・権限 group の変更: server が求めたら、確認と理由を入れて同じ操作をやり直す。
    // send(reason) は通信の promise を返す。取り消したら何もしない。
    window.adminOperation = async function (send) {
        let operationReason = null;
        for (let attempt = 0; attempt < 4; attempt++) {
            try {
                return await send(operationReason);
            } catch (xhr) {
                const data = xhr && xhr.responseJSON ? xhr.responseJSON.data : null;
                if (data === 'STEP_UP_REQUIRED') {
                    if (!await api().stepUp()) {
                        return null;
                    }
                } else if (data === 'OPERATION_REASON_REQUIRED') {
                    const input = await Swal.fire({
                        // Bootstrap の modal は、外へ出た focus を奪い返す。開いている modal の中に出さないと、理由を入力できない
                        target: document.querySelector('.modal.show') || document.body,
                        title: SES.i18n.t('user.security.reasonTitle'), input: 'textarea', inputAttributes: { maxlength: 200 },
                        showCancelButton: true, confirmButtonText: SES.i18n.t('common.btn.save'),
                        cancelButtonText: SES.i18n.t('common.btn.cancel'),
                        inputValidator: function (value) { return value && value.trim() ? null : SES.i18n.t('error.adminOperation.reasonRequired'); }
                    });
                    if (!input.isConfirmed) {
                        return null;
                    }
                    operationReason = input.value.trim();
                } else {
                    throw xhr;
                }
            }
        }
        return null;
    };

    $(function () {
        PURPOSES.forEach(function (purpose) {
            $('#account-security-issue-' + purpose).on('click', function () { issue(purpose); });
        });
        $('#account-security-release').on('click', release);
        $('#account-security-release-sources').on('click', releaseSources);
        $('#account-security-copy-code').on('click', function () {
            api().copy($('#account-security-code').text(), this, SES.i18n.t('mfaSetup.copied'));
        });
        $('#account-security-copy-url').on('click', function () {
            api().copy($('#account-security-url').text(), this, SES.i18n.t('mfaSetup.copied'));
        });
        // 閉じたら、発行したコードを画面から消す（もう表示できない）
        $('#accountSecurityModal').on('hidden.bs.modal', resetIssued);
    });
})();
