/**
 * 資産棚卸し管理モジュール (asset-inventory.js)
 */
$(function () {
    'use strict';

    let currentRunId = null;
    const startModal = new bootstrap.Modal(document.getElementById('startModal'));
    const checkModal = new bootstrap.Modal(document.getElementById('checkModal'));

    loadRuns();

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
                    SES.toast.success('棚卸し計画を開始しました。');
                    loadRuns();
                    openRunDetail(res.data.id, res.data.title, res.data.status);
                } else {
                    SES.toast.error(res.message || '開始に失敗しました。');
                }
            },
            error: function (xhr) {
                SES.toast.error(xhr.responseJSON ? xhr.responseJSON.message : 'エラーが発生しました。');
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
                    SES.toast.success('照合結果を保存しました。');
                    loadRunItems(currentRunId);
                } else {
                    SES.toast.error(res.message || '保存に失敗しました。');
                }
            },
            error: function (xhr) {
                SES.toast.error(xhr.responseJSON ? xhr.responseJSON.message : 'エラーが発生しました。');
            }
        });
    });

    $('#btnCompleteRun').on('click', function () {
        if (!currentRunId) return;

        Swal.fire({
            title: '棚卸しを完了・確定しますか？',
            text: '差異件数を集計し、スナップショットを確定します。',
            icon: 'question',
            showCancelButton: true,
            confirmButtonText: '完了確定',
            cancelButtonText: 'キャンセル'
        }).then((result) => {
            if (result.isConfirmed) {
                $.ajax({
                    url: `/api/asset-inventory/runs/${currentRunId}/complete`,
                    method: 'POST',
                    headers: SES.csrf.header(),
                    success: function (res) {
                        if (res.code === 200) {
                            SES.toast.success('棚卸しが完了・確定されました。');
                            loadRuns();
                            openRunDetail(currentRunId, res.data.title, res.data.status);
                        } else {
                            SES.toast.error(res.message || '完了確定に失敗しました。');
                        }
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
            tbody.append('<tr><td colspan="10" class="text-center py-4 text-muted">棚卸し実施履歴がありません</td></tr>');
            return;
        }

        records.forEach(function (r) {
            const statusBadge = r.status === 'COMPLETED'
                ? '<span class="status-badge status-success">完了</span>'
                : '<span class="status-badge status-primary">実施中</span>';
            const tr = $(`
                <tr>
                    <td><strong class="text-info">${escapeHtml(r.inventoryCode)}</strong></td>
                    <td class="fw-bold">${escapeHtml(r.title)}</td>
                    <td>${r.targetDate || '-'}</td>
                    <td>${statusBadge}</td>
                    <td><span class="badge bg-body-secondary text-body border fw-semibold">${r.totalAssets}</span></td>
                    <td class="text-success fw-bold">${r.matchedCount}</td>
                    <td class="text-warning fw-bold">${r.discrepancyCount}</td>
                    <td class="text-danger fw-bold">${r.missingCount}</td>
                    <td><small class="text-muted">${r.completedAt ? r.completedAt.replace('T', ' ').substring(0, 16) : '-'}</small></td>
                    <td class="text-end">
                        <button class="btn btn-outline-primary btn-sm btn-open-detail" data-id="${r.id}" data-title="${escapeHtml(r.title)}" data-status="${r.status}">
                            <i class="bi bi-eye me-1"></i>照合ワークスペース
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
        $('#detailTitle').text(`棚卸し実地照合 [${title}]`);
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
        const tbody = $('#inventoryItemTableBody');
        tbody.empty();

        if (!items || items.length === 0) {
            tbody.append('<tr><td colspan="9" class="text-center py-4 text-muted">棚卸し明細がありません</td></tr>');
            return;
        }

        items.forEach(function (it) {
            const discBadge = getDiscrepancyBadge(it.discrepancyType);
            const tr = $(`
                <tr>
                    <td><strong>${escapeHtml(it.assetTag || '資産タグ不明')}</strong><div><small class="text-muted">${escapeHtml(it.assetName || '')}</small></div></td>
                    <td>${escapeHtml(assetStatusLabel(it.expectedStatus))}</td>
                    <td>${escapeHtml(it.expectedLocation || '-')}</td>
                    <td>${escapeHtml(assetStatusLabel(it.observedStatus))}</td>
                    <td>${escapeHtml(it.observedLocation || '-')}</td>
                    <td>${discBadge}</td>
                    <td>
                        <small>
                            ${it.discrepancyReason ? `<div><span class="text-warning">理由:</span> ${escapeHtml(it.discrepancyReason)}</div>` : ''}
                            ${it.resolutionAction ? `<div><span class="text-info">措置:</span> ${escapeHtml(it.resolutionAction)}</div>` : ''}
                        </small>
                    </td>
                    <td><small class="text-muted">${it.checkedAt ? it.checkedAt.replace('T', ' ').substring(0, 16) : '未確認'}</small></td>
                    <td class="text-end">
                        <button class="btn btn-outline-info btn-sm btn-item-check" data-id="${it.id}" data-type="${it.discrepancyType}" data-obs-status="${it.observedStatus || ''}" data-obs-loc="${it.observedLocation || ''}" data-reason="${escapeHtml(it.discrepancyReason || '')}" data-action="${escapeHtml(it.resolutionAction || '')}">
                            確認入力
                        </button>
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
        if (status === 'COMPLETED') return '完了';
        if (status === 'IN_PROGRESS') return '実施中';
        return status || '-';
    }

    function assetStatusLabel(status) {
        const map = {
            IN_STOCK: '保管中',
            ASSIGNED: '貸与中',
            UNDER_MAINTENANCE: '修理中',
            LOST: '所在不明・紛失',
            DISPOSED: '廃棄済',
            RESERVED: '予約済'
        };
        return map[status] || status || '-';
    }

    function getDiscrepancyBadge(type) {
        switch (type) {
            case 'MATCH':
                return '<span class="status-badge status-success">一致</span>';
            case 'DISCREPANCY':
                return '<span class="status-badge status-warning">差異あり</span>';
            case 'MISSING':
                return '<span class="status-badge status-danger">所在不明</span>';
            case 'UNREGISTERED':
                return '<span class="status-badge status-info">未登録</span>';
            default:
                return '<span class="status-badge status-secondary">未確認</span>';
        }
    }

    function escapeHtml(str) {
        if (!str) return '';
        return String(str).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;').replace(/'/g, '&#039;');
    }
});
