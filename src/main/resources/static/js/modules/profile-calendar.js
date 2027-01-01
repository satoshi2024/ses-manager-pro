// 自分のカレンダー接続（#1256）。設定が無いproviderのボタンは出さない。
document.addEventListener('DOMContentLoaded', () => {
    const options = () => ({
        includeCustomerName: document.getElementById('cal-include-customer').checked,
        includeEngineerName: document.getElementById('cal-include-engineer').checked,
        includeMeetingUrl: document.getElementById('cal-include-url').checked
    });
    const t = key => SES.i18n.t(key);
    const esc = v => SES.escapeHtml(v == null ? '' : String(v));
    const PROVIDER_NAMES = { GOOGLE: 'Google', MICROSOFT: 'Microsoft' };
    // SES.api が失敗をトーストで出すので、ここでは記録だけする。
    const report = e => console.error(e);
    const showFailed = id => {
        document.getElementById(id).innerHTML = '<p class="text-danger small mb-0">' + esc(t('calendar.loadFailed')) + '</p>';
    };
    // 購読URLが有効かどうかを画面に出す（#1400）。
    let subscriptionEnabled = false;
    function showSubscriptionState(enabled) {
        subscriptionEnabled = !!enabled;
        const el = document.getElementById('subscription-state');
        if (el) {
            el.textContent = t(subscriptionEnabled
                ? 'calendar.subscriptionEnabled' : 'calendar.subscriptionDisabled');
            el.className = 'small mb-2 ' + (subscriptionEnabled ? 'text-success' : 'text-muted');
        }
    }
    // OAuthの戻り（成功・失敗の理由）を画面に出す（#1408）。URLの印は消して再表示しない。
    (function showOAuthResult() {
        const params = new URLSearchParams(window.location.search);
        const error = params.get('error');
        const connected = params.get('connected');
        if (!error && !connected) return;
        const box = document.getElementById('calendar-oauth-result');
        const errorKeys = {
            config: 'calendar.errorConfig',
            denied: 'calendar.errorDenied',
            oauth: 'calendar.errorOauth',
            provider: 'calendar.errorProvider'
        };
        if (box) {
            box.textContent = error
                ? t(errorKeys[error] || 'calendar.errorOauth')
                : t('calendar.connected');
            box.className = 'alert mt-3 ' + (error ? 'alert-danger' : 'alert-success');
            box.classList.remove('d-none');
        }
        if (error) Toast.error(t(errorKeys[error] || 'calendar.errorOauth'));
        else Toast.success(t('calendar.connected'));
        window.history.replaceState(null, '', window.location.pathname);
    })();
    SES.api.get('/api/profile/calendar-connections/subscription').then(sub => {
        document.getElementById('cal-include-customer').checked = !!sub.includeCustomerName;
        document.getElementById('cal-include-engineer').checked = !!sub.includeEngineerName;
        document.getElementById('cal-include-url').checked = !!sub.includeMeetingUrl;
        showSubscriptionState(sub.enabled);
    }).catch(e => { Toast.error(t('calendar.loadFailed')); report(e); });
    // 出す項目だけの変更はURLを作り直さず保存する（#1400）。
    // 未発行・停止中は発行時の選択として保持するだけ（保存先が無い）。
    ['cal-include-customer', 'cal-include-engineer', 'cal-include-url'].forEach(id => {
        document.getElementById(id).addEventListener('change', event => {
            if (!subscriptionEnabled) return;
            const checkbox = event.currentTarget;
            SES.api.put('/api/profile/calendar-connections/subscription', options())
                .then(sub => {
                    showSubscriptionState(sub.enabled);
                    Toast.success(t('common.msg.saved'));
                })
                .catch(e => {
                    // 保存できなかった選択を画面に残さない。
                    checkbox.checked = !checkbox.checked;
                    report(e);
                });
        });
    });
    document.getElementById('btn-issue-subscription').addEventListener('click', event => {
        const btn = event.currentTarget;
        if (btn.disabled) return;
        btn.disabled = true;
        SES.api.post('/api/profile/calendar-connections/subscription', options()).then(r => {
            const box = document.getElementById('subscription-url');
            box.textContent = r.url;
            box.classList.remove('d-none');
            if (r.subscription) showSubscriptionState(r.subscription.enabled);
            else showSubscriptionState(true);
        }).catch(report).finally(() => { btn.disabled = false; });
    });
    document.getElementById('btn-disable-subscription').addEventListener('click', () => {
        SES.util.confirm(
            SES.i18n.t('calendar.subscriptionDisableConfirm',
                '購読URLを停止しますか？停止すると、今のURLではカレンダーを取得できなくなります。'),
            () => {
                SES.api.delete('/api/profile/calendar-connections/subscription').then(() => {
                    document.getElementById('subscription-url').classList.add('d-none');
                    showSubscriptionState(false);
                    Toast.success(t('common.msg.saved'));
                }).catch(report);
            },
            { confirmButtonText: SES.i18n.t('calendar.subscriptionDisable', '停止する'),
              confirmButtonColor: '#dc3545' });
    });
    function loadConnections() {
        SES.api.get('/api/profile/calendar-connections').then(rows => {
            document.getElementById('calendar-connections').innerHTML = (rows || []).map(r => `
                <div class="d-flex flex-wrap justify-content-between align-items-center gap-2 py-2 border-bottom border-secondary">
                    <div><strong>${esc(PROVIDER_NAMES[r.provider] || r.provider)}</strong>
                        <span class="badge bg-secondary ms-2">${SES.escapeHtml(SES.i18n.t('calendar.status.' + r.status, r.status))}</span>
                        ${r.lastErrorKind ? `<span class="text-warning small ms-2">${esc(t('calendar.hasError'))}</span>` : ''}
                    </div>
                    <div class="d-flex gap-2">
                        ${r.configured
                            ? `<a class="btn btn-sm btn-primary" href="/integrations/calendar/${r.provider.toLowerCase()}/authorize">${SES.escapeHtml(SES.i18n.t('calendar.connect', '接続する'))}</a>
                               <button type="button" class="btn btn-sm btn-outline-danger" data-disconnect="${r.provider}">${SES.escapeHtml(SES.i18n.t('calendar.disconnect', '接続を切る'))}</button>`
                            : `<span class="text-muted small">${SES.escapeHtml(SES.i18n.t('calendar.notConfigured', '設定されていません'))}</span>`}
                    </div>
                </div>`).join('');
            document.querySelectorAll('[data-disconnect]').forEach(btn =>
                btn.addEventListener('click', () => {
                    const providerName = PROVIDER_NAMES[btn.dataset.disconnect] || btn.dataset.disconnect;
                    SES.util.confirm(
                        SES.i18n.t('calendar.disconnectConfirm', [providerName],
                            providerName + ' との接続を切りますか？切断すると、カレンダーの同期は止まります。'),
                        () => SES.api.delete('/api/profile/calendar-connections/' + btn.dataset.disconnect)
                            .then(loadConnections).catch(report),
                        { confirmButtonText: SES.i18n.t('calendar.disconnect', '接続を切る'),
                          confirmButtonColor: '#dc3545' });
                }));
        }).catch(e => { showFailed('calendar-connections'); report(e); });
    }
    // 管理者だけに出る欄。番号・状態だけを受け取り、URL・token・メールは扱わない。
    function loadOverview() {
        if (!document.getElementById('calendar-admin-overview')) return;
        Promise.all([SES.api.get('/api/profile/calendar-connections/admin-overview'),
            SES.api.get('/api/autocomplete/assignable-users')]).then(([rows, users]) => {
            const names = {};
            (users || []).forEach(u => { names[u.id] = u.realName || u.username; });
            document.getElementById('calendar-admin-overview').innerHTML = (rows || []).map(r => `<tr>
                <td>${esc(names[r.userId] || '#' + r.userId)}</td>
                <td>${esc(PROVIDER_NAMES[r.provider] || r.provider)}</td>
                <td>${esc(t('calendar.status.' + r.status))}</td>
                <td>${r.lastErrorKind ? esc(t('calendar.hasError')) : ''}</td>
            </tr>`).join('') || `<tr><td colspan="4" class="text-center text-muted">${esc(t('common.msg.noData'))}</td></tr>`;
        }).catch(e => {
            document.getElementById('calendar-admin-overview').innerHTML =
                `<tr><td colspan="4" class="text-danger">${esc(t('calendar.loadFailed'))}</td></tr>`;
            report(e);
        });
    }
    loadConnections();
    loadOverview();
});
