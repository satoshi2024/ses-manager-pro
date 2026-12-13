// 初回ログイン時のパスワード変更画面（templates/password/change.html）。
// 変更前は他のAPIが遮断されるため、common.js（通知polling等）には依存しない。
// 変更APIは既存の PUT /api/profile/password（ApiResult形式、success code 200）を使う。
document.addEventListener('DOMContentLoaded', function () {
    var form = document.getElementById('password-change-form');
    if (!form) {
        return;
    }
    var message = document.getElementById('password-change-message');
    var submit = document.getElementById('password-change-submit');

    function showError(text) {
        message.textContent = text || form.dataset.msgNetwork || '';
    }


    form.addEventListener('submit', async function (event) {
        event.preventDefault();
        var currentPassword = document.getElementById('password-change-current').value;
        var newPassword = document.getElementById('password-change-new').value;
        var confirmPassword = document.getElementById('password-change-confirm').value;
        if (newPassword !== confirmPassword) {
            showError(form.dataset.msgMismatch);
            return;
        }
        message.textContent = '';
        submit.disabled = true;
        try {
            // 通常ログイン中の再確認（step-up）期限切れでは確認コードdialogを開いて再送する（#429）。
            // 初回変更時はサーバー側でstep-up免除のためdialogは出ない。
            var result = await window.SesSecurity.callWithStepUp('PUT', '/api/profile/password',
                    { currentPassword: currentPassword, newPassword: newPassword });
            if (result === null) {
                return; // step-upを取り消した
            }
            if (result.code === 401) {
                window.location.href = '/login?error=timeout';
                return;
            }
            if (result.ok) {
                // 遮断が解除されたので通常の振り分け（LoginSuccessHandlerと同じ /）へ進む。
                window.location.href = '/';
                return;
            }
            showError(result.message);
        } catch (error) {
            showError(null);
        } finally {
            submit.disabled = false;
        }
    });
});
