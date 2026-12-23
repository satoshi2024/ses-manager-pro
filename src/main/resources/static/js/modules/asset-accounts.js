/**
 * 外部アカウント・ライセンス管理モジュール (asset-accounts.js)
 */
$(function () {
    'use strict';

    const canReRequestRevoke = document.getElementById('outbox-rerequest-permission') !== null;
    // 状態コードは表示言語へ写す（#729。未知のコードは値そのもの）。
    function labelOf(prefix, code) {
        if (!code) return '-';
        const key = prefix + code;
        const label = SES.i18n.t(key, code);
        return label === key ? code : label;
    }
    const planStatusLabel = code => labelOf('asset.accounts.planStatus.', code);
    const accountStatusLabel = code => labelOf('asset.accounts.status.', code);
    const syncStatusLabel = code => labelOf('asset.accounts.syncStatus.', code);
    const assigneeTypeLabel = code => labelOf('asset.assigneeType.', code === 'ENGINEER' ? 'engineer' : code === 'USER' ? 'user' : code);
    const actorTypeLabel = code => (!code || code === '未確認')
        ? SES.i18n.t('asset.accounts.unconfirmed', '未確認') : labelOf('lifecycle.event.actorType.', code);
    const confirmationSourceLabel = code => (!code || code === '未確認')
        ? SES.i18n.t('asset.accounts.unconfirmed', '未確認') : labelOf('asset.accounts.confirmationSource.', code);
    let systemsCache = [];
    let focusDone = false;
    const accountModal = new bootstrap.Modal(document.getElementById('accountModal'));
    const planModal = new bootstrap.Modal(document.getElementById('planModal'));

    loadSystems();
    loadPlans();
    loadAccounts();

    $('#btnFilterAccounts').on('click', function () {
        loadAccounts();
    });

    // CSV出力リンクにも画面の絞り込みを反映する（#1012と同型。固定リンクだと全件出てしまう）。
    $('#filterSystemSelect, #filterStatusSelect').on('change', updateExternalAccountExportLink);

    $('#btnOpenAccountModal').on('click', function () {
        $('#accountForm')[0].reset();
        accountModal.show();
    });

    $('#btnOpenPlanModal').on('click', function () {
        $('#planForm')[0].reset();
        $('#planId').val('');
        planModal.show();
    });

    $('#accountForm').on('submit', function (e) {
        e.preventDefault();
        const payload = {
            systemId: $('#inputSystemId').val(),
            accountIdentifier: $('#inputAccountIdentifier').val().trim(),
            assigneeType: $('#inputAssigneeType').val(),
            assigneeId: $('#inputAssigneeId').val(),
            permissionLevel: $('#inputPermissionLevel').val().trim()
        };

        $.ajax({
            url: '/api/external-accounts',
            method: 'POST',
            contentType: 'application/json',
            data: JSON.stringify(payload),
            headers: SES.csrf.header(),
            success: function (res) {
                if (res.code === 200) {
                    accountModal.hide();
                    SES.toast.success(SES.i18n.t('asset.accounts.msg.accountRegistered', '外部アカウント参照を登録しました。'));
                    loadAccounts();
                } else {
                    SES.toast.error(res.message || SES.i18n.t('asset.accounts.msg.accountRegisterFailed', '登録に失敗しました。'));
                }
            },
            error: function (xhr) {
                SES.toast.error(xhr.responseJSON ? xhr.responseJSON.message : SES.i18n.t('asset.msg.error', 'エラーが発生しました。'));
            }
        });
    });

    $('#planForm').on('submit', function (e) {
        e.preventDefault();
        const id = $('#planId').val();
        const payload = {
            id: id || null,
            planCode: $('#inputPlanCode').val().trim(),
            planName: $('#inputPlanName').val().trim(),
            seatLimit: $('#inputSeatLimit').val(),
            costPerSeat: $('#inputCostPerSeat').val() || null,
            status: 'ACTIVE'
        };

        $.ajax({
            url: '/api/licenses/plans',
            method: 'POST',
            contentType: 'application/json',
            data: JSON.stringify(payload),
            headers: SES.csrf.header(),
            success: function (res) {
                if (res.code === 200) {
                    planModal.hide();
                    SES.toast.success(SES.i18n.t('asset.accounts.msg.planSaved', 'ライセンスプランを保存しました。'));
                    loadPlans();
                } else {
                    SES.toast.error(res.message || SES.i18n.t('asset.msg.saveFailed', '保存に失敗しました。'));
                }
            },
            error: function (xhr) {
                SES.toast.error(xhr.responseJSON ? xhr.responseJSON.message : SES.i18n.t('asset.msg.error', 'エラーが発生しました。'));
            }
        });
    });

    function loadSystems() {
        $.ajax({
            url: '/api/external-accounts/systems',
            method: 'GET',
            success: function (res) {
                if (res.code === 200) {
                    systemsCache = res.data;
                    const sel = $('#filterSystemSelect');
                    const modalSel = $('#inputSystemId');
                    sel.find('option:not(:first)').remove();
                    modalSel.empty();

                    res.data.forEach(function (s) {
                        sel.append(`<option value="${s.id}">${escapeHtml(s.systemName)} (${escapeHtml(s.systemCode)})</option>`);
                        modalSel.append(`<option value="${s.id}">${escapeHtml(s.systemName)} (${escapeHtml(s.systemCode)})</option>`);
                    });
                }
            }
        });
    }

    function loadPlans() {
        $.ajax({
            url: '/api/licenses/plans',
            method: 'GET',
            data: { page: 1, size: 20 },
            success: function (res) {
                if (res.code === 200) {
                    renderPlans(res.data.records);
                }
            }
        });
    }

    function renderPlans(plans) {
        const container = $('#licensePlanCards');
        container.empty();

        if (!plans || plans.length === 0) {
            container.append('<div class="col-12 text-center text-muted py-2">' + escapeHtml(SES.i18n.t('asset.accounts.plan.empty', '登録されているライセンスプランはありません')) + '</div>');
            return;
        }

        plans.forEach(function (p) {
            const usagePercent = Math.min(100, Math.round((p.allocatedCount / p.seatLimit) * 100));
            const progressColor = usagePercent >= 90 ? 'bg-danger' : usagePercent >= 75 ? 'bg-warning' : 'bg-success';

            const card = $(`
                <div class="col-md-4">
                    <div class="card bg-dark border-secondary p-3">
                        <div class="d-flex justify-content-between align-items-center mb-2">
                            <span class="fw-bold text-white">${escapeHtml(p.planName)}</span>
                            <span class="badge bg-secondary">${escapeHtml(p.planCode)}</span>
                        </div>
                        <div class="d-flex justify-content-between small text-muted mb-1">
                            <span>${escapeHtml(SES.i18n.t('asset.accounts.plan.seatUsage', [p.allocatedCount, p.seatLimit], '席数消費: {0} / {1} 席'))}</span>
                            <span>${usagePercent}%</span>
                        </div>
                        <div class="progress bg-secondary" style="height: 6px;">
                            <div class="progress-bar ${progressColor}" role="progressbar" style="width: ${usagePercent}%"></div>
                        </div>
                        <div class="d-flex justify-content-between align-items-center mt-2 small text-muted">
                            <span>${p.costPerSeat ? escapeHtml(SES.i18n.t('asset.accounts.plan.costPerSeat', [Number(p.costPerSeat).toLocaleString()], '単価: {0} 円/席')) : '-'}</span>
                            <span class="badge ${p.status === 'ACTIVE' ? 'bg-success' : 'bg-secondary'}">${escapeHtml(planStatusLabel(p.status))}</span>
                        </div>
                    </div>
                </div>
            `);
            container.append(card);
        });
    }

    // 現在の絞り込みをCSV出力リンクへ反映する。OUTBOX（失効要求の未処理一覧）は
    // exportの母集団と違うため、画面と違う内容を出さないようリンクを隠す。
    function updateExternalAccountExportLink() {
        const status = $('#filterStatusSelect').val() || '';
        const link = $('#btnExportExternalAccountsCsv');
        if (status === 'OUTBOX') {
            link.addClass('d-none');
            return;
        }
        link.removeClass('d-none');
        const params = new URLSearchParams();
        const systemId = $('#filterSystemSelect').val() || '';
        if (systemId) params.set('systemId', systemId);
        if (status) params.set('status', status);
        const query = params.toString();
        link.attr('href', '/api/external-accounts/export.csv' + (query ? '?' + query : ''));
    }

    function loadAccounts(page = 1) {
        updateExternalAccountExportLink();
        const params = {
            page: page,
            size: 50,
            systemId: $('#filterSystemSelect').val() || null,
            status: $('#filterStatusSelect').val() || null
        };

        $.ajax({
            url: params.status === 'OUTBOX' ? '/api/external-accounts/pending-revocations' : '/api/external-accounts',
            method: 'GET',
            data: params.status === 'OUTBOX' ? {} : params,
            success: function (res) {
                if (res.code === 200) {
                    const records = (Array.isArray(res.data) ? res.data : res.data.records) || [];
                    renderAccounts(records);
                    // 通知から開いた時（?accountId=）は対象の行を示す。後ろのページは順に送る（#991）。
                    if (!focusDone && new URLSearchParams(window.location.search).has('accountId')) {
                        const index = records.findIndex(x => String(x.id) === SES.focusTarget.id('accountId'));
                        if (index < 0 && res.data.pages > page) {
                            loadAccounts(page + 1);
                            return;
                        }
                        focusDone = true;
                        SES.focusTarget.row(index < 0 ? null : document.querySelectorAll('#accountTableBody tr')[index]);
                    }
                }
            }
        });
    }

    function renderAccounts(records) {
        const tbody = $('#accountTableBody');
        tbody.empty();

        if (!records || records.length === 0) {
            tbody.append('<tr><td colspan="11" class="text-center py-4 text-muted">' + escapeHtml(SES.i18n.t('asset.accounts.account.empty', '該当する外部アカウント参照はありません')) + '</td></tr>');
            return;
        }

        records.forEach(function (acc) {
            const accStatusText = accountStatusLabel(acc.status);
            const syncStatusCode = acc.externalSyncStatus || 'NONE';
            const syncStatusText = syncStatusLabel(syncStatusCode);
            const assigneeTypeText = assigneeTypeLabel(acc.assigneeType);
            const statusBadge = '<span class="badge bg-secondary">' + escapeHtml(accStatusText) + '</span>'
                + '<br><small>' + escapeHtml(syncStatusText) + '</small>';
            const sys = systemsCache.find(x => x.id === acc.systemId);
            const sysName = sys ? sys.systemName : SES.i18n.t('asset.accounts.systemUnknown', 'システム（名称不明）');
            const actorType = actorTypeLabel(acc.actorType || acc.actorTypeDisplay);
            const confirmationSource = confirmationSourceLabel(acc.confirmationSource || acc.confirmationSourceDisplay);
            const reRequestButton = canReRequestRevoke && acc.status === 'UNKNOWN'
                && /^lifecycle-resign:[0-9]+:[0-9]+:g[0-9]+$/.test(acc.idempotencyKey || '')
                ? '<button class="btn btn-outline-warning btn-sm text-nowrap btn-rerequest-revoke" data-id="' + acc.id + '">' + escapeHtml(SES.i18n.t('asset.accounts.action.reRequestRevoke', '失効要求を再登録')) + '</button>' : '';

            const tr = $(`
                <tr>
                    <td style="min-width: 140px;"><strong>${escapeHtml(sysName)}</strong></td>
                    <td><span class="text-info">${escapeHtml(acc.accountIdentifier)}</span></td>
                    <td style="min-width: 150px;">${escapeHtml(acc.assigneeName ? SES.i18n.t('asset.assigneeWithType', [acc.assigneeName, assigneeTypeText], '{0}（{1}）') : SES.i18n.t('asset.assigneeUnknown', [assigneeTypeText], '{0}（名称不明）'))}</td>
                    <td><span class="badge bg-dark">${escapeHtml(acc.permissionLevel || 'MEMBER')}</span></td>
                    <td class="text-nowrap">${statusBadge}</td>
                    <td><small class="text-muted">${acc.provisionedAt ? acc.provisionedAt.substring(0, 10) : '-'}</small></td>
                    <td><small class="text-muted">${acc.revokeRequestedBy ? escapeHtml(SES.i18n.t('asset.assigneeType.user', '社内ユーザー')) : '-'}</small></td>
                    <td><small class="text-muted">${acc.revokeConfirmedAt ? acc.revokeConfirmedAt.replace('T', ' ').substring(0, 16) : '-'}</small></td>
                    <td class="text-nowrap"><span class="badge bg-secondary">${escapeHtml(actorType)}</span></td>
                    <td class="text-nowrap"><span class="badge bg-dark">${escapeHtml(confirmationSource)}</span></td>
                    <td class="text-end text-nowrap">
                        ${reRequestButton}
                        ${acc.status !== 'REVOKED' ? `<button class="btn btn-outline-danger btn-sm text-nowrap btn-confirm-revoke" data-id="${acc.id}" data-id-str="${escapeHtml(acc.accountIdentifier)}">${escapeHtml(SES.i18n.t('asset.accounts.action.confirmRevoke', '失効確認'))}</button>` : ''}
                    </td>
                </tr>
            `);
            tbody.append(tr);
        });

        $('.btn-rerequest-revoke').on('click', function () {
            const id = $(this).data('id');
            Swal.fire({title: SES.i18n.t('asset.accounts.confirm.reRequestTitle', '失効要求を新しい世代で再登録しますか？'), icon: 'warning',
                showCancelButton: true, confirmButtonText: SES.i18n.t('asset.accounts.confirm.reRequestButton', '再登録'), cancelButtonText: SES.i18n.t('common.cancel', 'キャンセル')})
                .then(function (result) {
                    if (!result.isConfirmed) return;
                    $.ajax({url: '/api/external-accounts/' + id + '/re-request-revoke', method: 'POST',
                        headers: SES.csrf.header(), success: function (res) {
                            if (res.code === 200) { SES.toast.success(SES.i18n.t('asset.accounts.msg.reRequested', '失効要求を再登録しました。')); loadAccounts(); }
                            else SES.toast.error(res.message || SES.i18n.t('asset.accounts.msg.reRequestFailed', '再登録に失敗しました。'));
                        }, error: function (xhr) {
                            SES.toast.error(xhr.responseJSON ? xhr.responseJSON.message : SES.i18n.t('asset.accounts.msg.reRequestFailed', '再登録に失敗しました。'));
                        }});
                });
        });

        $('.btn-confirm-revoke').on('click', function () {
            const id = $(this).data('id');
            const idStr = $(this).data('id-str');
            Swal.fire({
                title: SES.i18n.t('asset.accounts.confirm.revokeTitle', '外部アカウントの失効を確認しますか？'),
                text: SES.i18n.t('asset.accounts.confirm.revokeText', [idStr], 'アカウント「{0}」が外部プロバイダ側で削除/無効化されたことを確認し、台帳ステータスを「失効済」に更新します。'),
                icon: 'warning',
                showCancelButton: true,
                confirmButtonText: SES.i18n.t('asset.accounts.confirm.revokeButton', '失効確認完了'),
                cancelButtonText: SES.i18n.t('common.cancel', 'キャンセル'),
                confirmButtonColor: '#d33'
            }).then((result) => {
                if (result.isConfirmed) {
                    $.ajax({
                        url: `/api/external-accounts/${id}/confirm-revoke`,
                        method: 'POST',
                        headers: SES.csrf.header(),
                        success: function (res) {
                            if (res.code === 200) {
                                SES.toast.success(SES.i18n.t('asset.accounts.msg.revoked', 'アカウントの失効を確認しました。'));
                                loadAccounts();
                            } else {
                                SES.toast.error(res.message || SES.i18n.t('asset.accounts.msg.revokeFailed', '失効確認に失敗しました。'));
                            }
                        }
                    });
                }
            });
        });
    }

    function escapeHtml(str) {
        if (!str) return '';
        return String(str).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;').replace(/'/g, '&#039;');
    }
});
