/**
 * 要員マイポータル 貸与資産・アカウントモジュール (my-assets.js)
 */
$(function () {
    'use strict';

    let myAssetsCache = [];
    const lostModal = new bootstrap.Modal(document.getElementById('lostModal'));

    loadMyAssets();

    $('#btnOpenLostModal').on('click', function () {
        $('#lostForm')[0].reset();
        const sel = $('#lostAssetSelect');
        sel.empty();

        if (myAssetsCache.length === 0) {
            SES.toast.error('現在貸与されている資産がありません。');
            return;
        }

        myAssetsCache.forEach(function (a) {
            sel.append(`<option value="${a.assetId}">${escapeHtml(a.assetTag)} - ${escapeHtml(a.assetName)} (${escapeHtml(a.category)})</option>`);
        });

        lostModal.show();
    });

    $('#lostForm').on('submit', function (e) {
        e.preventDefault();
        const payload = {
            assetId: $('#lostAssetSelect').val(),
            incidentDetails: $('#lostIncidentDetails').val().trim()
        };

        Swal.fire({
            title: '紛失報告を送信しますか？',
            text: '緊急アラートが管理部門に通知されます。虚偽の報告は厳禁です。',
            icon: 'warning',
            showCancelButton: true,
            confirmButtonText: '送信する',
            cancelButtonText: 'キャンセル',
            confirmButtonColor: '#d33'
        }).then((result) => {
            if (result.isConfirmed) {
                $.ajax({
                    url: '/api/my/assets/report-lost',
                    method: 'POST',
                    contentType: 'application/json',
                    data: JSON.stringify(payload),
                    headers: SES.csrf.header(),
                    success: function (res) {
                        if (res.code === 200) {
                            lostModal.hide();
                            Swal.fire('報告完了', '紛失報告が正常に受付・通知されました。管理担当者からの指示に従ってください。', 'success');
                            loadMyAssets();
                        } else {
                            SES.toast.error(res.message || '報告に失敗しました。');
                        }
                    },
                    error: function (xhr) {
                        SES.toast.error(xhr.responseJSON ? xhr.responseJSON.message : 'エラーが発生しました。');
                    }
                });
            }
        });
    });

    function loadMyAssets() {
        $.ajax({
            url: '/api/my/assets',
            method: 'GET',
            success: function (res) {
                if (res.code === 200) {
                    myAssetsCache = res.data.assets || [];
                    renderAssets(myAssetsCache);
                    renderAccounts(res.data.accounts || []);
                    renderLicenses(res.data.licenses || []);
                }
            },
            error: function () {
                $('#myAssetTableBody').html('<tr><td colspan="7" class="text-center text-muted">読み込みに失敗しました</td></tr>');
            }
        });
    }

    function renderAssets(assets) {
        const tbody = $('#myAssetTableBody');
        tbody.empty();

        if (!assets || assets.length === 0) {
            tbody.append('<tr><td colspan="7" class="text-center py-4 text-muted">現在貸与されている端末・資産はありません</td></tr>');
            return;
        }

        assets.forEach(function (a) {
            const statusLabels = { IN_STOCK: '保管中', ASSIGNED: '貸与中', UNDER_MAINTENANCE: '修理/保守中', LOST: '紛失報告済', DISPOSED: '廃棄済', RESERVED: '予約済' };
            const categoryLabels = { PC: 'PC', MONITOR: 'ディスプレイ', SMARTPHONE: 'スマートフォン', TABLET: 'タブレット', SECURITY_KEY: 'セキュリティキー', OTHER: 'その他' };
            const statusBadge = `<span class="badge ${a.status === 'ASSIGNED' ? 'bg-primary' : a.status === 'LOST' ? 'bg-danger' : 'bg-secondary'}">${escapeHtml(statusLabels[a.status] || 'その他')}</span>`;
            const tr = $(`
                <tr>
                    <td><strong class="text-info">${escapeHtml(a.assetTag)}</strong></td>
                    <td class="fw-bold">${escapeHtml(a.assetName)}</td>
                    <td><span class="badge bg-dark border border-secondary">${escapeHtml(categoryLabels[a.category] || a.category || '-')}</span></td>
                    <td class="small">${escapeHtml(a.serialNo || '-')}</td>
                    <td>${a.startDate || '-'}</td>
                    <td>${a.expectedReturnDate || '<span class="text-muted">未定</span>'}</td>
                    <td>${statusBadge}</td>
                </tr>
            `);
            tbody.append(tr);
        });
    }

    function renderAccounts(accounts) {
        const tbody = $('#myAccountTableBody');
        tbody.empty();

        if (!accounts || accounts.length === 0) {
            tbody.append('<tr><td colspan="4" class="text-center py-3 text-muted">付与されている外部アカウントはありません</td></tr>');
            return;
        }

        accounts.forEach(function (acc) {
            const accountStatusLabels = { ACTIVE: '有効', PENDING_CONFIRMATION: '確認待ち', UNKNOWN: '要確認', EXCEPTION_HOLD: '保留', SUSPENDED: '停止中', REVOKED: '失効済' };
            const statusBadge = '<span class="badge ' + (acc.status === 'ACTIVE' ? 'bg-success' : 'bg-secondary') + '">' + escapeHtml(accountStatusLabels[acc.status] || 'その他') + '</span>';
            const tr = $(`
                <tr>
                    <td>${escapeHtml(acc.systemName || 'システム（名称不明）')}</td>
                    <td><strong class="text-info">${escapeHtml(acc.accountIdentifier)}</strong></td>
                    <td><span class="badge bg-dark">${escapeHtml(acc.permissionLevel || 'MEMBER')}</span></td>
                    <td>${statusBadge}</td>
                </tr>
            `);
            tbody.append(tr);
        });
    }

    function renderLicenses(licenses) {
        const tbody = $('#myLicenseTableBody');
        tbody.empty();

        if (!licenses || licenses.length === 0) {
            tbody.append('<tr><td colspan="3" class="text-center py-3 text-muted">割り当てられている有償ライセンスはありません</td></tr>');
            return;
        }

        licenses.forEach(function (lic) {
            const licenseStatusLabels = { ACTIVE: '有効', RELEASED: '解除済' };
            const statusBadge = '<span class="badge ' + (lic.status === 'ACTIVE' ? 'bg-success' : 'bg-secondary') + '">' + escapeHtml(licenseStatusLabels[lic.status] || 'その他') + '</span>';
            const tr = $(`
                <tr>
                    <td>${escapeHtml(lic.planName || 'ライセンス（名称不明）')}</td>
                    <td>${lic.assignedDate || '-'}</td>
                    <td>${statusBadge}</td>
                </tr>
            `);
            tbody.append(tr);
        });
    }

    function escapeHtml(str) {
        if (!str) return '';
        return String(str).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;').replace(/'/g, '&#039;');
    }
});
