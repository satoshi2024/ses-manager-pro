/**
 * 資産棚卸し管理モジュール (asset-inventory.js)
 */
$(function () {
    'use strict';

    let currentRunId = null;
    let currentRunStatus = null;
    let currentItems = [];
    const startModal = new bootstrap.Modal(document.getElementById('startModal'));
    const checkModal = new bootstrap.Modal(document.getElementById('checkModal'));

    // 棚卸しは管理者・HR・マネージャーのみ（#1194）。営業には案内だけ出し、403になるAPIを呼ばない。
    if (document.getElementById('asset-inventory-view-permission') !== null) {
        loadRuns();
    }

    $('#btnOpenStartModal').on('click', function () {
        $('#startForm')[0].reset();
        $('#startDate').val(SES.util.getLocalDateString());
        startModal.show();
    });

    $('#startForm').on('submit', function (e) {
        e.preventDefault();
        const payload = {
            inventoryCode: $('#startCode').val().trim(),
            title: $('#startTitle').val().trim(),
            targetDate: $('#startDate').val()
        };

        $.ajax({
            url: '/api/asset-inventory/runs',
            method: 'POST',
            contentType: 'application/json',
            data: JSON.stringify(payload),
            headers: SES.csrf.header(),
            success: function (res) {
                if (res.code === 200) {
                    startModal.hide();
                    SES.toast.success(SES.i18n.t('asset.inventory.msg.started'));
                    loadRuns();
                    openRunDetail(res.data.id, res.data.title, res.data.status);
                } else {
                    SES.toast.error(res.message || SES.i18n.t('asset.inventory.msg.startFailed'));
                }
            },
            error: function (xhr) {
                SES.toast.error(xhr.responseJSON ? xhr.responseJSON.message : SES.i18n.t('asset.msg.error'));
            }
        });
    });

    $('#checkForm').on('submit', function (e) {
        e.preventDefault();
        const itemId = $('#checkItemId').val();
        const payload = {
            observedStatus: $('#checkObservedStatus').val(),
            observedLocation: $('#checkObservedLocation').val().trim(),
            discrepancyType: $('#checkDiscrepancyType').val(),
            discrepancyReason: $('#checkDiscrepancyReason').val().trim(),
            resolutionAction: $('#checkResolutionAction').val().trim()
        };

        $.ajax({
            url: `/api/asset-inventory/items/${itemId}/check`,
            method: 'POST',
            contentType: 'application/json',
            data: JSON.stringify(payload),
            headers: SES.csrf.header(),
            success: function (res) {
                if (res.code === 200) {
                    checkModal.hide();
                    SES.toast.success(SES.i18n.t('asset.inventory.msg.checkSaved'));
                    loadRunItems(currentRunId);
                } else {
                    SES.toast.error(res.message || SES.i18n.t('error.saveFailed'));
                }
            },
            error: function (xhr) {
                SES.toast.error(xhr.responseJSON ? xhr.responseJSON.message : SES.i18n.t('asset.msg.error'));
            }
        });
    });

    $('#btnCompleteRun').on('click', function () {
        if (!currentRunId) return;
        // 未確認が残る棚卸しは確定させない（#1159。件数を出して止める）。
        const unchecked = currentItems.filter(it => !it.discrepancyType || it.discrepancyType === 'UNCHECKED').length;
        if (unchecked > 0) {
            Swal.fire({
                title: SES.i18n.t('asset.inventory.confirm.uncheckedTitle', [unchecked], '未確認の明細が {0} 件あります'),
                text: SES.i18n.t('asset.inventory.confirm.uncheckedText', '未確認のままでは完了・確定できません。すべての明細を確認してください。'),
                icon: 'warning',
                confirmButtonText: SES.i18n.t('common.cancel')
            });
            return;
        }

        Swal.fire({
            title: SES.i18n.t('asset.inventory.confirm.completeTitle'),
            text: SES.i18n.t('asset.inventory.confirm.completeText'),
            icon: 'question',
            showCancelButton: true,
            confirmButtonText: SES.i18n.t('asset.inventory.confirm.completeButton'),
            cancelButtonText: SES.i18n.t('common.cancel')
        }).then((result) => {
            if (result.isConfirmed) {
                $.ajax({
                    url: `/api/asset-inventory/runs/${currentRunId}/complete`,
                    method: 'POST',
                    headers: SES.csrf.header(),
                    success: function (res) {
                        if (res.code === 200) {
                            SES.toast.success(SES.i18n.t('asset.inventory.msg.completed'));
                            loadRuns();
                            openRunDetail(currentRunId, res.data.title, res.data.status);
                        } else {
                            SES.toast.error(res.message || SES.i18n.t('asset.inventory.msg.completeFailed'));
                        }
                    },
                    error: function (xhr) {
                        SES.toast.error(xhr.responseJSON ? xhr.responseJSON.message : SES.i18n.t('asset.inventory.msg.completeFailed'));
                    }
                });
            }
        });
    });

    $('#btnCloseDetail').on('click', function () {
        $('#detailCard').addClass('d-none');
        currentRunId = null;
    });

    function loadRuns() {
        $.ajax({
            url: '/api/asset-inventory/runs',
            method: 'GET',
            success: function (res) {
                if (res.code === 200) {
                    renderRunsTable(res.data.records);
                }
            }
        });
    }

    function renderRunsTable(records) {
        const tbody = $('#inventoryRunTableBody');
        tbody.empty();

        if (!records || records.length === 0) {
            tbody.append('<tr><td colspan="10" class="text-center py-4 text-muted">' + escapeHtml(SES.i18n.t('asset.inventory.emptyHistory')) + '</td></tr>');
            return;
        }

        records.forEach(function (r) {
            const statusBadge = r.status === 'COMPLETED'
                ? '<span class="status-badge status-success">' + escapeHtml(SES.i18n.t('asset.inventory.runStatus.COMPLETED')) + '</span>'
                : '<span class="status-badge status-primary">' + escapeHtml(SES.i18n.t('asset.inventory.runStatus.IN_PROGRESS')) + '</span>';
            const tr = $(`
                <tr>
                    <td><strong class="text-info">${escapeHtml(r.inventoryCode)}</strong></td>
                    <td class="fw-bold">${escapeHtml(r.title)}</td>
                    <td>${r.targetDate || '-'}</td>
                    <td>${statusBadge}</td>
                    <td class="text-end tabular-nums"><span class="badge bg-body-secondary text-body border fw-semibold">${r.totalAssets}</span></td>
                    <td class="text-success fw-bold text-end tabular-nums">${r.matchedCount}</td>
                    <td class="text-warning fw-bold text-end tabular-nums">${r.discrepancyCount}</td>
                    <td class="text-danger fw-bold text-end tabular-nums">${r.missingCount}</td>
                    <td><small class="text-muted">${r.completedAt ? r.completedAt.replace('T', ' ').substring(0, 16) : '-'}</small></td>
                    <td class="text-end">
                        <button class="btn btn-outline-primary btn-sm btn-open-detail" data-id="${r.id}" data-title="${escapeHtml(r.title)}" data-status="${r.status}">
                            <i class="bi bi-eye me-1"></i>${escapeHtml(SES.i18n.t('asset.inventory.openWorkspace'))}
                        </button>
                    </td>
                </tr>
            `);
            tbody.append(tr);
        });

        $('.btn-open-detail').on('click', function () {
            const id = $(this).data('id');
            const title = $(this).data('title');
            const status = $(this).data('status');
            openRunDetail(id, title, status);
        });
    }

    function openRunDetail(id, title, status) {
        currentRunId = id;
        currentRunStatus = status;
        $('#detailTitle').text(SES.i18n.t('asset.inventory.detailTitleWithName', [title]));
        $('#detailStatus').text(runStatusLabel(status)).removeClass('bg-primary bg-success').addClass(status === 'COMPLETED' ? 'bg-success' : 'bg-primary');
        $('#btnCompleteRun').prop('disabled', status === 'COMPLETED');
        $('#detailCard').removeClass('d-none');
        loadRunItems(id);
    }

    function loadRunItems(runId) {
        $.ajax({
            url: `/api/asset-inventory/runs/${runId}/items`,
            method: 'GET',
            success: function (res) {
                if (res.code === 200) {
                    renderItemsTable(res.data);
                }
            }
        });
    }

    function renderItemsTable(items) {
        currentItems = items || [];
        const tbody = $('#inventoryItemTableBody');
        tbody.empty();

        if (!items || items.length === 0) {
            tbody.append('<tr><td colspan="9" class="text-center py-4 text-muted">' + escapeHtml(SES.i18n.t('asset.inventory.emptyItems')) + '</td></tr>');
            return;
        }

        items.forEach(function (it) {
            const discBadge = getDiscrepancyBadge(it.discrepancyType);
            const tr = $(`
                <tr>
                    <td><strong>${escapeHtml(it.assetTag || SES.i18n.t('asset.inventory.tagUnknown'))}</strong><div><small class="text-muted">${escapeHtml(it.assetName || '')}</small></div></td>
                    <td>${escapeHtml(assetStatusLabel(it.expectedStatus))}</td>
                    <td>${escapeHtml(it.expectedLocation || '-')}</td>
                    <td>${escapeHtml(assetStatusLabel(it.observedStatus))}</td>
                    <td>${escapeHtml(it.observedLocation || '-')}</td>
                    <td>${discBadge}</td>
                    <td>
                        <small>
                            ${it.discrepancyReason ? `<div><span class="text-warning">${escapeHtml(SES.i18n.t('asset.inventory.reasonLabel'))}</span> ${escapeHtml(it.discrepancyReason)}</div>` : ''}
                            ${it.resolutionAction ? `<div><span class="text-info">${escapeHtml(SES.i18n.t('asset.inventory.actionLabel'))}</span> ${escapeHtml(it.resolutionAction)}</div>` : ''}
                        </small>
                    </td>
                    <td><small class="text-muted">${it.checkedAt ? it.checkedAt.replace('T', ' ').substring(0, 16) : escapeHtml(SES.i18n.t('asset.inventory.notChecked'))}</small></td>
                    <td class="text-end">
                        ${currentRunStatus === 'COMPLETED' ? '' : `<button class="btn btn-outline-info btn-sm btn-item-check" data-id="${it.id}" data-type="${it.discrepancyType}" data-obs-status="${it.observedStatus || ''}" data-obs-loc="${it.observedLocation || ''}" data-reason="${escapeHtml(it.discrepancyReason || '')}" data-action="${escapeHtml(it.resolutionAction || '')}">
                            ${escapeHtml(SES.i18n.t('asset.inventory.checkInput'))}
                        </button>`}
                    </td>
                </tr>
            `);
            tbody.append(tr);
        });

        $('.btn-item-check').on('click', function () {
            $('#checkItemId').val($(this).data('id'));
            $('#checkObservedStatus').val($(this).data('obs-status') || 'IN_STOCK');
            $('#checkObservedLocation').val($(this).data('obs-loc'));
            $('#checkDiscrepancyType').val($(this).data('type') === 'UNCHECKED' ? 'MATCH' : $(this).data('type'));
            $('#checkDiscrepancyReason').val($(this).data('reason'));
            $('#checkResolutionAction').val($(this).data('action'));
            checkModal.show();
        });
    }

    function runStatusLabel(status) {
        const keys = { COMPLETED: 'asset.inventory.runStatus.COMPLETED', IN_PROGRESS: 'asset.inventory.runStatus.IN_PROGRESS' };
        return keys[status] ? SES.i18n.t(keys[status]) : (status || '-');
    }

    function assetStatusLabel(status) {
        const keys = {
            IN_STOCK: 'asset.inventory.observedStatus.IN_STOCK',
            ASSIGNED: 'asset.inventory.observedStatus.ASSIGNED',
            UNDER_MAINTENANCE: 'asset.inventory.observedStatus.UNDER_MAINTENANCE',
            LOST: 'asset.inventory.observedStatus.LOST',
            DISPOSED: 'asset.inventory.observedStatus.DISPOSED',
            RESERVED: 'asset.inventory.observedStatus.RESERVED'
        };
        return keys[status] ? SES.i18n.t(keys[status]) : (status || '-');
    }

    function getDiscrepancyBadge(type) {
        switch (type) {
            case 'MATCH':
                return '<span class="status-badge status-success">' + escapeHtml(SES.i18n.t('asset.inventory.discrepancyBadge.MATCH')) + '</span>';
            case 'DISCREPANCY':
                return '<span class="status-badge status-warning">' + escapeHtml(SES.i18n.t('asset.inventory.discrepancyBadge.DISCREPANCY')) + '</span>';
            case 'MISSING':
                return '<span class="status-badge status-danger">' + escapeHtml(SES.i18n.t('asset.inventory.discrepancyBadge.MISSING')) + '</span>';
            case 'UNREGISTERED':
                return '<span class="status-badge status-info">' + escapeHtml(SES.i18n.t('asset.inventory.discrepancyBadge.UNREGISTERED')) + '</span>';
            default:
                return '<span class="status-badge status-secondary">' + escapeHtml(SES.i18n.t('asset.inventory.discrepancyBadge.UNCHECKED')) + '</span>';
        }
    }

    function escapeHtml(str) {
        if (!str) return '';
        return String(str).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;').replace(/'/g, '&#039;');
    }
});
