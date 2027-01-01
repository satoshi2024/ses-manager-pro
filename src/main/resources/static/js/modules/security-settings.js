// セキュリティ設定（templates/security/settings.html）。認証アプリの状態・回復コードの残数と作り直し・ログイン中の端末・最近のログイン。
document.addEventListener('DOMContentLoaded', function () {
    'use strict';

    var root = document.getElementById('security-settings');
    if (!root) {
        return;
    }
    var api = window.SesSecurity;
    var message = document.getElementById('security-message');
    var notice = document.getElementById('security-notice');
    var sessions = document.getElementById('security-sessions');
    var reissue = document.getElementById('security-codes-reissue');
    var others = document.getElementById('security-sessions-others');

    function showError(result) {
        notice.textContent = '';
        message.textContent = (result && result.message) || root.dataset.msgNetwork || '';
    }

    function formatTime(value) {
        var time = value ? new Date(value) : null;
        return time && !isNaN(time.getTime()) ? time.toLocaleString(root.dataset.locale || undefined) : '';
    }

    async function loadStatus() {
        var result = await api.call('GET', '/api/security/mfa/status');
        if (!result.ok || !result.data) {
            showError(result);
            return;
        }
        var status = result.data;
        // このsessionで確かめるまでは、登録の日時と回復コードの残数は返らない
        document.getElementById('security-app-state').textContent = !status.configured ? (root.dataset.appOff || '')
            : status.enabledAt ? (root.dataset.appOn || '').replace('{0}', formatTime(status.enabledAt))
                : (root.dataset.appRegistered || '');
        document.getElementById('security-codes-state').textContent = status.verified
            ? (root.dataset.codesRemaining || '').replace('{0}', status.remainingRecoveryCodes) : '';
        document.getElementById('security-reenroll').classList.toggle('d-none',
            !(status.reenrollRecommended || status.method === 'RECOVERY_CODE'));
        // 回復コードから登録し直した登録は、しばらく権限の高い操作の確認に使えない
        var restricted = document.getElementById('security-restricted');
        restricted.textContent = status.restrictedUntil
            ? (root.dataset.restricted || '').replace('{0}', formatTime(status.restrictedUntil)) : '';
        restricted.classList.toggle('d-none', !status.restrictedUntil);
        // 覚えた端末で入った人も、押すと確認コードの入力が出て続けられる
        reissue.disabled = !status.configured || (status.method !== 'TOTP' && status.method !== 'REMEMBERED_DEVICE')
            || !!status.restrictedUntil;
    }

    function formatUserAgent(ua) {
        if (!ua) {
            return '';
        }
        var os = 'Unknown OS';
        if (ua.indexOf('Windows') >= 0) os = 'Windows';
        else if (ua.indexOf('iPhone') >= 0) os = 'iPhone';
        else if (ua.indexOf('iPad') >= 0) os = 'iPad';
        else if (ua.indexOf('Mac OS X') >= 0 || ua.indexOf('Macintosh') >= 0) os = 'macOS';
        else if (ua.indexOf('Android') >= 0) os = 'Android';
        else if (ua.indexOf('Linux') >= 0) os = 'Linux';

        var browser = '';
        var m;
        if ((m = ua.match(/Edg\/(\d+)/))) browser = 'Edge ' + m[1];
        else if ((m = ua.match(/Chrome\/(\d+)/))) browser = 'Chrome ' + m[1];
        else if ((m = ua.match(/Firefox\/(\d+)/))) browser = 'Firefox ' + m[1];
        else if (ua.indexOf('Safari/') >= 0 && (m = ua.match(/Version\/(\d+)/))) browser = 'Safari ' + m[1];

        return browser ? (browser + ' / ' + os) : ua;
    }

    function sessionItem(session) {
        var item = document.createElement('li');
        item.className = 'list-group-item d-flex flex-wrap justify-content-between align-items-center gap-2';
        var text = document.createElement('div');
        var device = document.createElement('div');
        device.className = 'small fw-medium';
        var rawUa = session.userAgent || '';
        device.textContent = formatUserAgent(rawUa) || root.dataset.sessionUnknown || '';
        if (rawUa) {
            device.title = rawUa;
        }
        var last = document.createElement('div');
        last.className = 'small text-muted';
        last.textContent = (root.dataset.sessionLast || '').replace('{0}', formatTime(session.lastSeenAt));
        text.appendChild(device);
        text.appendChild(last);
        item.appendChild(text);
        if (session.current) {
            var badge = document.createElement('span');
            badge.className = 'badge text-bg-primary';
            badge.textContent = root.dataset.sessionCurrent || '';
            item.appendChild(badge);
        } else {
            var revoke = document.createElement('button');
            revoke.type = 'button';
            revoke.className = 'btn btn-outline-danger btn-sm';
            revoke.textContent = root.dataset.sessionRevoke || '';
            revoke.addEventListener('click', async function () {
                // 誤操作で別端末の作業中セッションを即断しないよう確認する（#428）
                if (!await api.confirm(root.dataset.confirmRevoke || '', revoke.textContent.trim())) {
                    return;
                }
                revoke.disabled = true;
                await finishRevoke(await api.call('DELETE', '/api/security/sessions/' + session.id));
                revoke.disabled = false;
            });
            item.appendChild(revoke);
        }
        return item;
    }

    async function loadSessions() {
        var result = await api.call('GET', '/api/security/sessions');
        if (!result.ok) {
            showError(result);
            return;
        }
        sessions.textContent = '';
        var list = result.data || [];
        list.forEach(function (session) { sessions.appendChild(sessionItem(session)); });
        if (!list.length) {
            var empty = document.createElement('li');
            empty.className = 'list-group-item small text-muted';
            empty.textContent = root.dataset.sessionsEmpty || '';
            sessions.appendChild(empty);
        }
    }

    async function loadActivity() {
        var result = await api.call('GET', '/api/security/activity');
        var list = document.getElementById('security-activity');
        list.textContent = '';
        if (!result.ok || !result.data) {
            return;
        }
        var pending = document.getElementById('security-pending-logins');
        pending.textContent = result.data.pendingLogins
            ? (root.dataset.pendingLogins || '').replace('{0}', result.data.pendingLogins) : '';
        pending.classList.toggle('d-none', !result.data.pendingLogins);
        var events = result.data.events || [];
        events.forEach(function (event) {
            var label = document.querySelector('#security-activity-labels [data-kind="' + event.kind + '"]');
            var item = document.createElement('li');
            item.className = 'list-group-item small d-flex flex-wrap justify-content-between gap-2';
            var text = document.createElement('span');
            text.textContent = label ? label.textContent : '';
            var at = document.createElement('span');
            at.className = 'text-muted';
            at.textContent = formatTime(event.at);
            item.appendChild(text);
            item.appendChild(at);
            list.appendChild(item);
        });
        if (!events.length) {
            var empty = document.createElement('li');
            empty.className = 'list-group-item small text-muted';
            empty.textContent = root.dataset.activityEmpty || '';
            list.appendChild(empty);
        }
    }

    async function finishRevoke(result) {
        if (!result.ok) {
            showError(result);
            return;
        }
        message.textContent = '';
        notice.textContent = root.dataset.doneSessions || '';
        await loadSessions();
    }

    reissue.addEventListener('click', async function () {
        if (!await api.confirm(root.dataset.confirmReissue || '', reissue.textContent.trim())) {
            return;
        }
        message.textContent = '';
        reissue.disabled = true;
        var result = await api.callWithStepUp('POST', '/api/security/mfa/recovery-codes', {});
        reissue.disabled = false;
        if (result === null) {
            return;
        }
        if (!result.ok || !result.data) {
            showError(result);
            return;
        }
        // 作り直しで他の端末のログインは切れている。一覧も読み直す
        api.showRecoveryCodes(result.data.recoveryCodes, function () {
            loadStatus();
            loadSessions();
        });
    });

    others.addEventListener('click', async function () {
        if (await api.confirm(root.dataset.confirmOthers || '', others.textContent.trim())) {
            others.disabled = true;
            // 他にログイン中の端末が無くても押せる。無くした端末の確認コードの省略を、本人が終えられるようにするため（#1527）
            await finishRevoke(await api.call('POST', '/api/security/sessions/revoke-others', {}));
            others.disabled = false;
        }
    });

    loadStatus();
    loadSessions();
    loadActivity();
});
