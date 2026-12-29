// 認証アプリの登録（templates/mfa/setup.html）と、確認コードの入力（templates/mfa/challenge.html）。
// secret と回復コードは、応答で受け取ってこの画面に出すだけで、URL・storage・title には書かない。
document.addEventListener('DOMContentLoaded', function () {
    'use strict';

    var api = window.SesSecurity;
    var message = document.getElementById('mfa-message');

    function showMessage(root, result) {
        message.textContent = (result && result.message) || root.dataset.msgNetwork || '';
    }

    function setupPage(root) {
        var start = document.getElementById('mfa-setup-button');
        var form = document.getElementById('mfa-enable-form');
        var code = document.getElementById('mfa-enable-code');
        var submit = document.getElementById('mfa-enable-button');
        var secret = document.getElementById('mfa-secret');
        var qr = document.getElementById('mfa-qr');
        var wasConfigured = false;

        function showStep(step) {
            document.querySelectorAll('#mfa-setup-steps li').forEach(function (item) {
                if (Number(item.dataset.step) === step) {
                    item.setAttribute('aria-current', 'step');
                } else {
                    item.removeAttribute('aria-current');
                }
            });
        }

        // 登録済みで、この session でまだ確かめていない人には、先に確認の画面を案内する。
        api.call('GET', '/api/security/mfa/status').then(function (status) {
            if (!status.ok || !status.data) {
                return;
            }
            wasConfigured = status.data.configured;
            if (status.data.verified) {
                // 第二要素確認済みの任意の再登録では、元の画面へ戻れる（#427）
                document.getElementById('mfa-setup-back').classList.remove('d-none');
                if (status.data.configured) {
                    document.getElementById('mfa-already-registered').classList.remove('d-none');
                }
            }
            if (status.data.configured && !status.data.verified) {
                message.textContent = root.dataset.msgVerifyFirst || '';
                document.getElementById('mfa-setup-challenge').classList.remove('d-none');
                start.disabled = true;
            }
        });

        start.addEventListener('click', async function () {
            message.textContent = '';
            start.disabled = true;
            var result = await api.callWithStepUp('POST', '/api/security/mfa/setup', {});
            start.disabled = false;
            if (result === null) {
                return;
            }
            if (!result.ok || !result.data) {
                showMessage(root, result);
                return;
            }
            secret.textContent = api.groupByFour(result.data.secret);
            // server が作った SVG（secret の文字列は含まない図形だけ）を、文書として解析してから置く
            var parsed = new DOMParser().parseFromString(result.data.qrSvg || '', 'image/svg+xml');
            qr.textContent = '';
            if (parsed.documentElement && parsed.documentElement.nodeName === 'svg') {
                qr.appendChild(document.importNode(parsed.documentElement, true));
            }
            document.getElementById('mfa-step-1').classList.add('d-none');
            document.getElementById('mfa-step-2').classList.remove('d-none');
            showStep(2);
        });

        code.addEventListener('focus', function () { showStep(3); });
        document.getElementById('mfa-secret-copy').addEventListener('click', function (event) {
            api.copy(secret.textContent.replace(/ /g, ''), event.currentTarget, root.dataset.msgCopied);
        });

        api.prepareCodeInput(code);
        form.addEventListener('submit', async function (event) {
            event.preventDefault();
            if (submit.disabled) {
                return;
            }
            message.textContent = '';
            submit.disabled = true;
            var result = await api.callWithStepUp('POST', '/api/security/mfa/enable', { code: api.normalizeCode(code.value) });
            submit.disabled = false;
            if (result === null) {
                return;
            }
            if (!result.ok || !result.data) {
                showMessage(root, result);
                code.select();
                return;
            }
            secret.textContent = '';
            qr.textContent = '';
            document.getElementById('mfa-step-2').classList.add('d-none');
            showStep(4);
            api.showRecoveryCodes(result.data.recoveryCodes, function () {
                window.location.href = wasConfigured ? '/security/settings' : '/';
            });
        });
    }

    function challengePage(root) {
        var form = document.getElementById('mfa-verify-form');
        var appCode = document.getElementById('mfa-verify-code');
        var recoveryCode = document.getElementById('mfa-recovery-code');
        var submit = document.getElementById('mfa-verify-button');
        var useRecovery = document.getElementById('mfa-use-recovery');
        var useApp = document.getElementById('mfa-use-app');
        // 省略を選べる人の画面にだけ在る
        var remember = document.getElementById('mfa-remember-device');
        var recovery = false;

        function switchTo(recoveryMode) {
            recovery = recoveryMode;
            document.getElementById('mfa-verify-app').classList.toggle('d-none', recovery);
            document.getElementById('mfa-verify-recovery').classList.toggle('d-none', !recovery);
            useRecovery.classList.toggle('d-none', recovery);
            useApp.classList.toggle('d-none', !recovery);
            message.textContent = '';
            (recovery ? recoveryCode : appCode).focus();
        }

        useRecovery.addEventListener('click', function () { switchTo(true); });
        useApp.addEventListener('click', function () { switchTo(false); });
        api.prepareCodeInput(appCode);
        api.prepareCodeInput(recoveryCode);
        form.addEventListener('submit', async function (event) {
            event.preventDefault();
            if (submit.disabled) {
                return;
            }
            message.textContent = '';
            submit.disabled = true;
            var input = recovery ? recoveryCode : appCode;
            var body = { code: api.normalizeCode(input.value) };
            if (!recovery && remember && remember.checked) {
                body.rememberDevice = true;
            }
            var result = await api.call('POST', '/api/security/mfa/verify', body);
            submit.disabled = false;
            if (!result.ok) {
                showMessage(root, result);
                input.select();
                return;
            }
            // 回復コードで入った人には、認証アプリの登録し直しを勧める
            window.location.href = recovery ? '/security/settings' : '/';
        });
    }

    var setup = document.getElementById('mfa-setup');
    if (setup) {
        setupPage(setup);
    }
    var challenge = document.getElementById('mfa-challenge');
    if (challenge) {
        challengePage(challenge);
    }
});
