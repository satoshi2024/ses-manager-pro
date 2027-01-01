// 認証アプリ・回復コード・安全の設定の画面の共通部品（ENT-AUTH-D）。
// 第二要素が済むまで他のAPIは止まるため、common.js（通知polling等）には依存しない。文言は画面の data-* から受け取る。
(function () {
    'use strict';

    var STEP_UP_REQUIRED = 'STEP_UP_REQUIRED';
    var SESSION_EXPIRED = 'SESSION_EXPIRED';

    function csrfToken() {
        // CookieCsrfTokenRepository が発行する XSRF-TOKEN Cookie を X-XSRF-TOKEN ヘッダーへ複製する。
        var match = document.cookie.match(/(?:^|;\s*)XSRF-TOKEN=([^;]+)/);
        return match ? decodeURIComponent(match[1]) : '';
    }

    // API を呼ぶ。{ok, code, message, data} を返す（通信できない時は code が 0）。
    async function call(method, url, body) {
        var headers = { 'Accept': 'application/json', 'X-Requested-With': 'XMLHttpRequest', 'X-XSRF-TOKEN': csrfToken() };
        var options = { method: method, cache: 'no-store', credentials: 'same-origin', headers: headers };
        if (body !== undefined) {
            headers['Content-Type'] = 'application/json';
            options.body = JSON.stringify(body);
        }
        try {
            var response = await fetch(url, options);
            // session が切れた（確認コードの誤りの 401 ではない）。login の画面からやり直す
            if (response.status === 401 && response.headers.get('X-SES-Error-Code') === SESSION_EXPIRED) {
                window.location.href = '/login?sessionExpired';
                return new Promise(function () {});
            }
            var result = await response.json();
            return { ok: result.code === 200, code: result.code, message: result.message, data: result.data };
        } catch (error) {
            return { ok: false, code: 0, message: null, data: null };
        }
    }

    /**
     * 確認ダイアログ（#1745）。通常画面と同じ SweetAlert2 でテーマ・ボタン文言をそろえる。
     * 独立 layout（security/fragments・password/change）でも SweetAlert2 を読むため通常はそちらを使い、
     * 読めていない時だけ window.confirm に落とす（確認自体は省略しない）。
     * ボタン文言は step-up の form の data-*（画面の言語）から取る。
     */
    async function confirm(message, confirmText) {
        if (!window.Swal || typeof window.Swal.fire !== 'function') {
            return window.confirm(message);
        }
        var form = document.getElementById('step-up-form');
        var dataset = (form && form.dataset) || {};
        var dark = document.documentElement
            && document.documentElement.getAttribute('data-bs-theme') !== 'light';
        var options = {
            text: message,
            icon: 'warning',
            showCancelButton: true,
            reverseButtons: true,
            confirmButtonText: confirmText || dataset.msgConfirm || 'OK',
            cancelButtonText: dataset.msgCancel || 'Cancel',
            background: dark ? '#1a2332' : '#ffffff',
            color: dark ? '#e8eaed' : '#1e293b',
            confirmButtonColor: '#dc3545',
            cancelButtonColor: '#6c757d'
        };
        // step-up の native modal dialog が開いている間は、その中へ出さないと
        // top layer の外側が inert になって確認の窓を操作できない。
        var dialog = document.getElementById('step-up-dialog');
        if (dialog && dialog.open) {
            options.target = dialog;
        }
        try {
            var result = await window.Swal.fire(options);
            return !!(result && result.isConfirmed);
        } catch (error) {
            return window.confirm(message);
        }
    }

    // 直前の確認（step-up）が要る時は、共通の modal で確かめてから同じ操作をやり直す。取り消したら null。
    async function callWithStepUp(method, url, body) {
        var result = await call(method, url, body);
        if (result.data !== STEP_UP_REQUIRED) {
            return result;
        }
        return await stepUp() ? call(method, url, body) : null;
    }

    // 覚えた端末で入った session（確認コードを省略した login）にだけ、認証アプリを使えない時の出口を出す（#1527）。確かめられない時は出さない。
    async function offerSignOutAll(section) {
        section.classList.add('d-none');
        var status = await call('GET', '/api/security/mfa/status');
        if (status.ok && status.data && status.data.method === 'REMEMBERED_DEVICE') {
            section.classList.remove('d-none');
        }
    }

    // 全角で入力した数字・英字を半角にし、空白を除く（日本語入力のままでも確認コードを通す。#1588 B）。
    function normalizeCode(value) {
        return String(value || '').normalize('NFKC').replace(/\s/g, '');
    }

    // 確認コードの欄の共通の動き。変換中は触らず、確定した時に半角へそろえる。
    // 変換を確定する Enter では送信しない（ブラウザの既定どおり）。次の Enter で送る。
    function prepareCodeInput(input) {
        if (!input || input.dataset.codePrepared) {
            return;
        }
        input.dataset.codePrepared = 'true';
        function convert() {
            var next = input.value.normalize('NFKC');
            if (next !== input.value) {
                input.value = next;
            }
        }
        input.addEventListener('compositionend', convert);
        input.addEventListener('input', function (event) {
            if (!event.isComposing) {
                convert();
            }
        });
    }

    function stepUp() {
        var dialog = document.getElementById('step-up-dialog');
        if (!dialog || typeof dialog.showModal !== 'function') {
            return Promise.resolve(false);
        }
        var form = document.getElementById('step-up-form');
        var input = document.getElementById('step-up-code');
        var message = document.getElementById('step-up-message');
        var submit = document.getElementById('step-up-submit');
        var cancel = document.getElementById('step-up-cancel');
        var signOutAll = document.getElementById('step-up-sign-out-all');
        input.value = '';
        message.textContent = '';
        prepareCodeInput(input);
        return new Promise(function (resolve) {
            function finish(confirmed) {
                form.removeEventListener('submit', onSubmit);
                cancel.removeEventListener('click', onCancel);
                signOutAll.removeEventListener('click', onSignOutAll);
                dialog.removeEventListener('cancel', onCancel);
                input.value = '';
                dialog.close();
                resolve(confirmed);
            }
            async function onSubmit(event) {
                event.preventDefault();
                if (submit.disabled) {
                    return;
                }
                submit.disabled = true;
                var result = await call('POST', '/api/security/step-up', { code: normalizeCode(input.value) });
                submit.disabled = false;
                if (result.ok) {
                    finish(true);
                    return;
                }
                message.textContent = result.message || form.dataset.msgNetwork || '';
                input.select();
            }
            function onCancel(event) {
                event.preventDefault();
                finish(false);
            }
            // 全ての端末の省略を終えて login へ戻る。次の login は確認コードの画面を通り、回復コードを使える
            async function onSignOutAll() {
                if (!await confirm(form.dataset.msgSignOutAll || '', signOutAll.textContent.trim())) {
                    return;
                }
                signOutAll.disabled = true;
                var result = await call('POST', '/api/security/sessions/revoke-all', {});
                signOutAll.disabled = false;
                if (result.ok) {
                    window.location.href = '/login';
                    return;
                }
                message.textContent = result.message || form.dataset.msgNetwork || '';
            }
            form.addEventListener('submit', onSubmit);
            signOutAll.addEventListener('click', onSignOutAll);
            cancel.addEventListener('click', onCancel);
            dialog.addEventListener('cancel', onCancel);
            dialog.showModal();
            offerSignOutAll(document.getElementById('step-up-no-authenticator'));
            input.focus();
        });
    }

    async function copy(text, button, doneText) {
        try {
            await navigator.clipboard.writeText(text);
        } catch (error) {
            return;
        }
        var label = button.textContent;
        button.textContent = doneText || label;
        setTimeout(function () { button.textContent = label; }, 2000);
    }

    // 回復コードを表示し、保管の確認（checkbox）が付くまで完了できないようにする。
    function showRecoveryCodes(codes, onDone) {
        var panel = document.getElementById('recovery-codes-panel');
        var list = document.getElementById('recovery-codes-list');
        var saved = document.getElementById('recovery-codes-saved');
        var done = document.getElementById('recovery-codes-done');
        var copyButton = document.getElementById('recovery-codes-copy');
        list.textContent = '';
        (codes || []).forEach(function (code) {
            var item = document.createElement('li');
            item.textContent = code;
            list.appendChild(item);
        });
        saved.checked = false;
        done.disabled = true;
        saved.onchange = function () { done.disabled = !saved.checked; };
        copyButton.onclick = function () { copy((codes || []).join('\n'), copyButton, copyButton.dataset.done); };
        document.getElementById('recovery-codes-print').onclick = function () { window.print(); };
        done.onclick = function () {
            list.textContent = '';
            panel.classList.add('d-none');
            onDone();
        };
        panel.classList.remove('d-none');
        panel.scrollIntoView({ block: 'start' });
    }

    // 手入力の key を4文字ずつ区切る（読み間違えにくくする。認証アプリは空白を無視する）。
    function groupByFour(text) {
        return (text || '').replace(/(.{4})(?=.)/g, '$1 ');
    }

    window.SesSecurity = {
        confirm: confirm,
        call: call,
        callWithStepUp: callWithStepUp,
        stepUp: stepUp,
        copy: copy,
        normalizeCode: normalizeCode,
        prepareCodeInput: prepareCodeInput,
        showRecoveryCodes: showRecoveryCodes,
        groupByFour: groupByFour
    };
})();
