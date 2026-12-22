// 利用者管理の「緊急の手続」tab（templates/user/list.html。ENT-BREAKGLASS-UI B1・B2）。
// 一覧・起票・承認・終了と、緊急の口座の登録し直しの申請・承認。規則（起票者と別の承認者・期限・状態の遷移・許可できる操作）は
// server が決め、この画面は結果と文言を出すだけ。変更の要求は、server が求めたら直前の確認（step-up）をしてやり直す。
(function () {
    'use strict';

    const PAGE_SIZE = 10;
    const MAX_ACTIONS = 20;
    // 起票で選べる画面（緊急の口座に使わせる業務の画面）。利用者・権限・個人情報は server が拒むため出さない
    const RESOURCES = [
        { key: 'dashboard', label: 'menu.dashboard', verbs: ['view'] },
        { key: 'engineer', label: 'menu.engineer', verbs: ['view', 'create', 'update', 'delete'] },
        { key: 'customer', label: 'menu.customer', verbs: ['view', 'create', 'update', 'delete'] },
        { key: 'project', label: 'menu.project', verbs: ['view', 'create', 'update', 'delete'] },
        { key: 'proposal', label: 'menu.proposal', verbs: ['view', 'create', 'update', 'delete'] },
        { key: 'contract', label: 'menu.contract', verbs: ['view', 'create', 'update', 'delete'] },
        { key: 'work-record', label: 'menu.workRecord', verbs: ['view', 'create', 'update', 'delete'] },
        { key: 'invoice', label: 'menu.invoice', verbs: ['view', 'create', 'update', 'delete'] }
    ];
    const VERBS = ['view', 'create', 'update', 'delete'];
    // 一覧の「許可した操作」の表示（配備の設定による緊急の入口の固定の範囲を含む）。知らない key はそのまま出す
    const RESOURCE_LABELS = {
        dashboard: 'menu.dashboard', engineer: 'menu.engineer', customer: 'menu.customer', project: 'menu.project',
        proposal: 'menu.proposal', contract: 'menu.contract', 'work-record': 'menu.workRecord', invoice: 'menu.invoice',
        user: 'menu.user', permission: 'breakGlass.resource.permission', 'identity-provider': 'user.sso.tab'
    };
    const VERB_LABELS = {
        view: 'breakGlass.verb.view', create: 'breakGlass.verb.create', update: 'breakGlass.verb.update',
        delete: 'breakGlass.verb.delete', manage: 'breakGlass.verb.manage'
    };
    const STATUS_LABELS = {
        PENDING: 'breakGlass.status.pending', ACTIVE: 'breakGlass.status.active', EXPIRED: 'breakGlass.status.expired',
        ISSUED: 'breakGlass.status.issued', CLOSED: 'breakGlass.status.closed'
    };
    const STATUS_BADGES = {
        PENDING: 'status-warning', ACTIVE: 'status-danger', EXPIRED: 'status-secondary', ISSUED: 'status-success',
        CLOSED: 'status-secondary'
    };
    // 登録し直しで出した設定コードの今の状態（server が発行の行から決める。決められない時は「口座の安全」へ案内する）
    const CODE_STATE_LABELS = {
        UNUSED: 'breakGlass.list.codeUnused', USED: 'breakGlass.list.codeUsed', REVOKED: 'breakGlass.list.codeRevoked',
        REPLACED: 'breakGlass.list.codeReplaced', EXPIRED: 'breakGlass.list.codeExpired'
    };
    const KIND_LABELS = {
        NORMAL: 'breakGlass.kind.normal', EMERGENCY: 'breakGlass.kind.emergency', ACCOUNT_RESET: 'breakGlass.kind.accountReset'
    };

    let page = 1;
    let loaded = false;

    function api() {
        return window.SesSecurity;
    }

    function time(value) {
        const parsed = value ? new Date(value) : null;
        return parsed && !isNaN(parsed.getTime()) ? parsed.toLocaleString(SES.i18n.lang) : '';
    }

    function message(result) {
        return (result && result.message) || SES.i18n.t('common.msg.networkError');
    }

    function actionLabel(action) {
        if (action === 'mfa.reset') {
            return SES.i18n.t('user.mfaReset.title');
        }
        const dot = action.indexOf('.');
        const resource = dot > 0 ? RESOURCE_LABELS[action.substring(0, dot)] : null;
        const verb = dot > 0 ? VERB_LABELS[action.substring(dot + 1)] : null;
        return resource && verb ? SES.i18n.t('breakGlass.actionLabel', [SES.i18n.t(resource), SES.i18n.t(verb)]) : action;
    }

    // ---------------------------------------------------------------- 一覧

    async function load(target) {
        page = target || page;
        $('#break-glass-message').text('');
        const result = await api().call('GET', '/api/security/break-glass/incidents?current=' + page + '&size=' + PAGE_SIZE);
        if (!result.ok || !result.data) {
            $('#break-glass-message').text(message(result));
            return;
        }
        loaded = true;
        render(result.data.records || []);
        const total = Number(result.data.total || 0);
        $('#break-glass-total').text(SES.i18n.t('breakGlass.list.total', [total]));
        SES.pagination.render('break-glass-pages', Number(result.data.current || 1), Math.max(1, Math.ceil(total / PAGE_SIZE)), load);
    }

    function person(name, id) {
        return name || (id ? '#' + id : '-');
    }

    function render(records) {
        const body = $('#break-glass-body').empty();
        if (records.length === 0) {
            body.append($('<tr></tr>').append($('<td colspan="7" class="text-center text-muted py-4"></td>')
                .text(SES.i18n.t('breakGlass.list.empty'))));
            return;
        }
        records.forEach(function (row) {
            const tr = $('<tr></tr>');
            const state = $('<td class="ps-4"></td>');
            const kind = SES.i18n.t(KIND_LABELS[row.kind] || KIND_LABELS.NORMAL);
            $('<div class="small text-muted"></div>').text(row.kind === 'ACCOUNT_RESET'
                ? kind + ': ' + person(row.targetName, row.targetUserId) : kind).appendTo(state);
            $('<span class="status-badge"></span>').addClass(STATUS_BADGES[row.status] || 'status-secondary')
                .text(STATUS_LABELS[row.status] ? SES.i18n.t(STATUS_LABELS[row.status]) : row.status).appendTo(state);
            tr.append(state);
            const requested = $('<td></td>').text(person(row.requestedByName, row.requestedBy));
            $('<div class="small text-muted"></div>').text(time(row.createdAt)).appendTo(requested);
            tr.append(requested);
            const approved = $('<td></td>').text(row.approvedBy ? person(row.approvedByName, row.approvedBy) : '-');
            if (row.approvedAt) {
                $('<div class="small text-muted"></div>').text(time(row.approvedAt)).appendTo(approved);
            }
            if (row.closedAt) {
                $('<div class="small text-muted"></div>').text(SES.i18n.t('breakGlass.list.closedBy',
                    [row.closedBy ? person(row.closedByName, row.closedBy) : SES.i18n.t('breakGlass.list.system'), time(row.closedAt)]))
                    .appendTo(approved);
            }
            tr.append(approved);
            const reason = $('<td class="text-break" style="max-width: 280px;"></td>').text(row.reason || '');
            $('<div class="small text-muted"></div>').text(SES.i18n.t('breakGlass.list.correlation', [row.correlationId || '-']))
                .appendTo(reason);
            tr.append(reason);
            const until = $('<td class="small"></td>');
            if (row.status === 'ISSUED' && row.codeExpiresAt) {
                // 発行済みの行は、申請の承認の期限ではなく、出した設定コードの期限を出す
                until.text(SES.i18n.t('breakGlass.list.codeExpires', [time(row.codeExpiresAt)]));
                $('<div class="text-muted"></div>').attr('data-code-state', row.codeState || 'UNKNOWN')
                    .text(SES.i18n.t(CODE_STATE_LABELS[row.codeState] || 'breakGlass.list.codeUnknown')).appendTo(until);
            } else {
                until.text(time(row.enabledUntil));
            }
            tr.append(until);
            const actions = $('<td class="small"></td>');
            if (row.kind === 'ACCOUNT_RESET') {
                actions.text(SES.i18n.t('breakGlass.list.noLogin'));
            } else {
                (row.allowedActions || []).forEach(function (action) {
                    $('<div></div>').text(actionLabel(action)).appendTo(actions);
                });
            }
            tr.append(actions);
            tr.append(buttons(row));
            body.append(tr);
        });
    }

    function buttons(row) {
        const cell = $('<td class="text-end pe-4"></td>');
        const group = $('<div class="d-flex flex-wrap justify-content-end gap-1"></div>').appendTo(cell);
        if (row.status === 'PENDING' && row.kind !== 'EMERGENCY') {
            if (row.requestedByMe) {
                $('<span class="small text-muted"></span>').text(SES.i18n.t('breakGlass.list.waitingOther')).appendTo(group);
            } else {
                $('<button type="button" class="btn btn-outline-warning btn-sm"></button>')
                    .text(SES.i18n.t('breakGlass.approve.button'))
                    .on('click', function () { approve(row); }).appendTo(group);
            }
        }
        if (row.closable) {
            $('<button type="button" class="btn btn-outline-danger btn-sm"></button>')
                .text(SES.i18n.t(row.kind === 'ACCOUNT_RESET' ? 'breakGlass.cancel.button' : 'breakGlass.close.button'))
                .on('click', function () { close(row); }).appendTo(group);
        }
        return cell;
    }

    async function confirm(title, text, confirmText) {
        const answer = await Swal.fire({
            title: title, text: text, icon: 'warning', showCancelButton: true,
            confirmButtonText: confirmText, cancelButtonText: SES.i18n.t('common.btn.cancel')
        });
        return answer.isConfirmed;
    }

    async function approve(row) {
        if (row.kind === 'ACCOUNT_RESET') {
            if (!await confirm(SES.i18n.t('breakGlass.approve.resetTitle'), SES.i18n.t('breakGlass.approve.resetText'),
                SES.i18n.t('breakGlass.approve.button'))) {
                return;
            }
            const result = await api().callWithStepUp('POST', '/api/security/break-glass/account-resets/' + row.id + '/approve');
            if (result === null) {
                return;
            }
            if (!result.ok || !result.data || !result.data.code) {
                Toast.error(message(result));
                return;
            }
            showIssued(result.data);
            load();
            return;
        }
        if (!await confirm(SES.i18n.t('breakGlass.approve.title'), SES.i18n.t('breakGlass.approve.text'),
            SES.i18n.t('breakGlass.approve.button'))) {
            return;
        }
        const result = await api().callWithStepUp('POST', '/api/security/break-glass/incidents/' + row.id + '/approve');
        if (result === null) {
            return;
        }
        if (!result.ok) {
            Toast.error(message(result));
            return;
        }
        Toast.success(SES.i18n.t('breakGlass.approve.done'));
        load();
    }

    async function close(row) {
        const text = row.kind === 'ACCOUNT_RESET' ? SES.i18n.t('breakGlass.cancel.text')
            : row.kind === 'EMERGENCY' ? SES.i18n.t('breakGlass.close.emergencyText') : SES.i18n.t('breakGlass.close.text');
        const title = SES.i18n.t(row.kind === 'ACCOUNT_RESET' ? 'breakGlass.cancel.title' : 'breakGlass.close.title');
        if (!await confirm(title, text, SES.i18n.t(row.kind === 'ACCOUNT_RESET' ? 'breakGlass.cancel.button' : 'breakGlass.close.button'))) {
            return;
        }
        const result = await api().callWithStepUp('POST', '/api/security/break-glass/incidents/' + row.id + '/close');
        if (result === null) {
            return;
        }
        if (!result.ok) {
            Toast.error(message(result));
            return;
        }
        Toast.success(SES.i18n.t('breakGlass.close.done'));
        load();
    }

    // ---------------------------------------------------------------- 起票

    function buildActionOptions() {
        const body = $('#break-glass-action-options').empty();
        RESOURCES.forEach(function (resource) {
            const tr = $('<tr></tr>');
            tr.append($('<td class="small"></td>').text(SES.i18n.t(resource.label)));
            VERBS.forEach(function (verb) {
                const td = $('<td class="text-center"></td>');
                if (resource.verbs.indexOf(verb) >= 0) {
                    const action = resource.key + '.' + verb;
                    $('<input type="checkbox" class="form-check-input break-glass-action">').val(action)
                        .attr('aria-label', actionLabel(action))
                        .prop('checked', action === 'dashboard.view').on('change', countActions).appendTo(td);
                }
                tr.append(td);
            });
            body.append(tr);
        });
        countActions();
    }

    function selectedActions() {
        return $('.break-glass-action:checked').map(function () { return this.value; }).get();
    }

    function countActions() {
        $('#break-glass-action-count').text(SES.i18n.t('breakGlass.field.actionsCount', [selectedActions().length, MAX_ACTIONS]));
    }

    function openCreate() {
        $('#break-glass-reason, #break-glass-correlation').val('');
        $('#break-glass-duration').val('60');
        $('#break-glass-outage').prop('checked', false);
        $('#break-glass-create-message').text('');
        buildActionOptions();
        bootstrap.Modal.getOrCreateInstance(document.getElementById('breakGlassIncidentModal')).show();
    }

    async function submitCreate() {
        const out = $('#break-glass-create-message').text('');
        const reason = $.trim($('#break-glass-reason').val());
        const correlation = $.trim($('#break-glass-correlation').val());
        const duration = Number($('#break-glass-duration').val());
        const actions = selectedActions();
        if (!reason || !correlation) {
            out.text(SES.i18n.t('breakGlass.create.required'));
            return;
        }
        if (!Number.isInteger(duration) || duration < 1 || duration > 120) {
            out.text(SES.i18n.t('breakGlass.create.durationInvalid'));
            return;
        }
        if (actions.length < 1 || actions.length > MAX_ACTIONS) {
            out.text(SES.i18n.t('breakGlass.create.actionsInvalid', [MAX_ACTIONS]));
            return;
        }
        if (!$('#break-glass-outage').is(':checked')) {
            out.text(SES.i18n.t('breakGlass.create.outageRequired'));
            return;
        }
        $('#break-glass-create-submit').prop('disabled', true);
        const result = await api().callWithStepUp('POST', '/api/security/break-glass/incidents', {
            reason: reason, idpOutageConfirmed: true, durationMinutes: duration, correlationId: correlation, allowedActions: actions
        });
        $('#break-glass-create-submit').prop('disabled', false);
        if (result === null) {
            return;
        }
        if (!result.ok) {
            out.text(message(result));
            return;
        }
        bootstrap.Modal.getInstance(document.getElementById('breakGlassIncidentModal')).hide();
        Toast.success(SES.i18n.t('breakGlass.create.done'));
        load(1);
    }

    // ---------------------------------------------------------------- 緊急の口座の登録し直し

    function resetAvailable() {
        return $('#break-glass-reset-card').attr('data-available') === 'true';
    }

    async function loadTargets() {
        if (!resetAvailable()) {
            return;
        }
        const select = $('#break-glass-reset-target').empty();
        const result = await api().call('GET', '/api/security/break-glass/account-resets/targets');
        if (!result.ok || !result.data) {
            $('#break-glass-reset-message').text(message(result));
            return;
        }
        const accounts = result.data.accounts || [];
        accounts.forEach(function (account) {
            $('<option></option>').val(account.userId)
                .text(account.name ? account.name + ' (' + account.username + ')' : account.username).appendTo(select);
        });
        $('#break-glass-reset-submit').prop('disabled', accounts.length === 0 || !result.data.available);
        $('#break-glass-reset-message').text(accounts.length === 0 ? SES.i18n.t('breakGlass.reset.noTarget') : '');
    }

    async function submitReset(event) {
        event.preventDefault();
        const out = $('#break-glass-reset-message').text('');
        const target = Number($('#break-glass-reset-target').val());
        const reason = $.trim($('#break-glass-reset-reason').val());
        const correlation = $.trim($('#break-glass-reset-correlation').val());
        if (!target || !reason || !correlation) {
            out.text(SES.i18n.t('breakGlass.create.required'));
            return;
        }
        if (!await confirm(SES.i18n.t('breakGlass.reset.confirmTitle'), SES.i18n.t('breakGlass.reset.confirmText'),
            SES.i18n.t('breakGlass.reset.submit'))) {
            return;
        }
        const result = await api().callWithStepUp('POST', '/api/security/break-glass/account-resets',
            { targetUserId: target, reason: reason, correlationId: correlation });
        if (result === null) {
            return;
        }
        if (!result.ok) {
            out.text(message(result));
            return;
        }
        $('#break-glass-reset-reason, #break-glass-reset-correlation').val('');
        Toast.success(SES.i18n.t('breakGlass.reset.requested'));
        load(1);
    }

    function showIssued(issued) {
        $('#break-glass-reset-code').text(issued.code);
        $('#break-glass-reset-url').text(window.location.origin + issued.path);
        $('#break-glass-reset-issued').removeClass('d-none');
        document.getElementById('break-glass-reset-issued').scrollIntoView({ block: 'center' });
    }

    function clearIssued() {
        $('#break-glass-reset-code, #break-glass-reset-url').text('');
        $('#break-glass-reset-issued').addClass('d-none');
    }

    $(function () {
        if (!document.getElementById('break-glass-pane')) {
            return;
        }
        $('#break-glass-tab').on('shown.bs.tab', function () {
            if (!loaded) {
                load(1);
                loadTargets();
            }
        });
        // tab を離れたら、出した設定コードを画面から消す（もう表示できない）
        $('#break-glass-tab').on('hidden.bs.tab', clearIssued);
        $('#break-glass-refresh').on('click', function () { load(); });
        $('#break-glass-create').on('click', openCreate);
        $('#break-glass-create-submit').on('click', submitCreate);
        $('#break-glass-reset-form').on('submit', submitReset);
        $('#break-glass-reset-copy-code').on('click', function () {
            api().copy($('#break-glass-reset-code').text(), this, SES.i18n.t('mfaSetup.copied'));
        });
        $('#break-glass-reset-copy-url').on('click', function () {
            api().copy($('#break-glass-reset-url').text(), this, SES.i18n.t('mfaSetup.copied'));
        });
    });
})();
