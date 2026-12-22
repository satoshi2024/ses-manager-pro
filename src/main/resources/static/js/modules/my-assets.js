/**
 * 要員マイポータル 貸与資産・アカウントモジュール (my-assets.js)
 */
$(function () {
    'use strict';

    let myAssetsCache = [];
    let focusDone = false;

    function t(key, fallback) {
        return (typeof SES !== 'undefined' && SES.i18n) ? SES.i18n.t(key, fallback) : fallback;
    }
    const lostModal = new bootstrap.Modal(document.getElementById('lostModal'));

    loadMyAssets();

    $('#btnOpenLostModal').on('click', function () {
        $('#lostForm')[0].reset();
        const sel = $('#lostAssetSelect');
        sel.empty();

        if (myAssetsCache.length === 0) {
            SES.toast.error(t('my.assets.noAssetsForReport', '現在貸与されている資産がありません。'));
            return;
        }

        const categoryLabels = { PC: t('my.assets.category.PC', 'PC'), MONITOR: t('my.assets.category.MONITOR', 'ディスプレイ'), SMARTPHONE: t('my.assets.category.SMARTPHONE', 'スマートフォン'), TABLET: t('my.assets.category.TABLET', 'タブレット'), SECURITY_KEY: t('my.assets.category.SECURITY_KEY', 'セキュリティキー'), OTHER: t('my.assets.category.OTHER', 'その他') };
        myAssetsCache.forEach(function (a) {
            sel.append(`<option value="${a.assetId}">${escapeHtml(a.assetTag)} - ${escapeHtml(a.assetName)} (${escapeHtml(categoryLabels[a.category] || t('common.label.other', 'その他'))})</option>`);
        });

        lostModal.show();
    });

    $('#lostForm').on('submit', function (e) {
        e.preventDefault();
        const incidentDetails = $('#lostIncidentDetails').val().trim();
        // #505: 空白のみの入力は確認ダイアログの前に弾く（required 属性だけでは通ってしまう）。
        if (!incidentDetails) {
            const message = t('my.assets.lostDetailsRequired', '発生日時・場所・状況詳細を入力してください');
            SES.toast.error(message);
            $('#lostIncidentDetails').focus();
            return;
        }
        const payload = {
            assetId: $('#lostAssetSelect').val(),
            incidentDetails: incidentDetails
        };

        Swal.fire({
            title: t('my.assets.lostConfirmTitle', '紛失報告を送信しますか？'),
            text: t('my.assets.lostConfirmText', '緊急アラートが管理部門に通知されます。虚偽の報告は厳禁です。'),
            icon: 'warning',
            showCancelButton: true,
            confirmButtonText: t('my.assets.lostConfirmButton', '送信する'),
            cancelButtonText: t('common.cancel', 'キャンセル'),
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
                            Swal.fire(t('my.assets.lostDoneTitle', '報告完了'), t('my.assets.lostDoneText', '紛失報告が正常に受付・通知されました。管理担当者からの指示に従ってください。'), 'success');
                            loadMyAssets();
                        } else {
                            SES.toast.error(res.message || t('my.assets.reportFailed', '報告に失敗しました。'));
                        }
                    },
                    error: function (xhr) {
                        SES.toast.error(xhr.responseJSON ? xhr.responseJSON.message : t('my.assets.reportFailed', '報告に失敗しました。'));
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
                    // 通知から開いた時（?assetId=）は対象の行を示す（#991）。
                    if (!focusDone && new URLSearchParams(window.location.search).has('assetId')) {
                        focusDone = true;
                        const index = myAssetsCache.findIndex(a => String(a.assetId) === SES.focusTarget.id('assetId'));
                        SES.focusTarget.row(index < 0 ? null : document.querySelectorAll('#myAssetTableBody tr')[index]);
                    }
                    renderAccounts(res.data.accounts || []);
                    renderLicenses(res.data.licenses || []);
                } else {
                    $('#myAssetTableBody').html('<tr><td colspan="7" class="text-center text-muted">' + escapeHtml(res.message || t('my.assets.loadFailed', '読み込みに失敗しました')) + '</td></tr>');
                    $('#myAccountTableBody').html('<tr><td colspan="4" class="text-center text-muted">' + escapeHtml(res.message || t('my.assets.loadFailed', '読み込みに失敗しました')) + '</td></tr>');
                    $('#myLicenseTableBody').html('<tr><td colspan="3" class="text-center text-muted">' + escapeHtml(res.message || t('my.assets.loadFailed', '読み込みに失敗しました')) + '</td></tr>');
                }
            },
            error: function () {
                // #503: 取得失敗時は3テーブルすべてをエラー表示にし「読み込み中...」を残さない。
                const failed = t('my.assets.loadFailed', '読み込みに失敗しました');
                $('#myAssetTableBody').html('<tr><td colspan="7" class="text-center text-muted">' + escapeHtml(failed) + '</td></tr>');
                $('#myAccountTableBody').html('<tr><td colspan="4" class="text-center text-muted">' + escapeHtml(failed) + '</td></tr>');
                $('#myLicenseTableBody').html('<tr><td colspan="3" class="text-center text-muted">' + escapeHtml(failed) + '</td></tr>');
                myAssetsCache = [];
            }
        });
    }

    function renderAssets(assets) {
        const tbody = $('#myAssetTableBody');
        tbody.empty();

        if (!assets || assets.length === 0) {
            tbody.append('<tr><td colspan="7" class="text-center py-4 text-muted">' + escapeHtml(t('my.assets.emptyAssets', '現在貸与されている端末・資産はありません')) + '</td></tr>');
            return;
        }

        assets.forEach(function (a) {
            const statusLabels = { IN_STOCK: t('my.assets.assetStatus.IN_STOCK', '保管中'), ASSIGNED: t('my.assets.assetStatus.ASSIGNED', '貸与中'), UNDER_MAINTENANCE: t('my.assets.assetStatus.UNDER_MAINTENANCE', '修理/保守中'), LOST: t('my.assets.assetStatus.LOST', '紛失報告済'), DISPOSED: t('my.assets.assetStatus.DISPOSED', '廃棄済'), RESERVED: t('my.assets.assetStatus.RESERVED', '予約済') };
            const categoryLabels = { PC: t('my.assets.category.PC', 'PC'), MONITOR: t('my.assets.category.MONITOR', 'ディスプレイ'), SMARTPHONE: t('my.assets.category.SMARTPHONE', 'スマートフォン'), TABLET: t('my.assets.category.TABLET', 'タブレット'), SECURITY_KEY: t('my.assets.category.SECURITY_KEY', 'セキュリティキー'), OTHER: t('my.assets.category.OTHER', 'その他') };
            const statusBadge = `<span class="badge ${a.status === 'ASSIGNED' ? 'bg-primary' : a.status === 'LOST' ? 'bg-danger' : 'bg-secondary'}">${escapeHtml(statusLabels[a.status] || t('common.label.other', 'その他'))}</span>`;
            const tr = $(`
                <tr>
                    <td><strong class="text-info">${escapeHtml(a.assetTag)}</strong></td>
                    <td class="fw-bold">${escapeHtml(a.assetName)}</td>
                    <td><span class="badge bg-dark border border-secondary">${escapeHtml(categoryLabels[a.category] || t('common.label.other', 'その他'))}</span></td>
                    <td class="small">${escapeHtml(a.serialNo || '-')}</td>
                    <td>${a.startDate || '-'}</td>
                    <td>${a.expectedReturnDate || '<span class="text-muted">' + escapeHtml(t('my.assets.undecided', '未定')) + '</span>'}</td>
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
            tbody.append('<tr><td colspan="4" class="text-center py-3 text-muted">' + escapeHtml(t('my.assets.emptyAccounts', '付与されている外部アカウントはありません')) + '</td></tr>');
            return;
        }

        const permissionLabels = { ADMIN: t('my.assets.permission.ADMIN', '管理者'), DEVELOPER: t('my.assets.permission.DEVELOPER', '開発者'), MEMBER: t('my.assets.permission.MEMBER', 'メンバー'), READONLY: t('my.assets.permission.READONLY', '閲覧のみ') };
        accounts.forEach(function (acc) {
            const accountStatusLabels = { ACTIVE: t('my.assets.accountStatus.ACTIVE', '有効'), PENDING_CONFIRMATION: t('my.assets.accountStatus.PENDING_CONFIRMATION', '確認待ち'), UNKNOWN: t('my.assets.accountStatus.UNKNOWN', '要確認'), EXCEPTION_HOLD: t('my.assets.accountStatus.EXCEPTION_HOLD', '保留'), SUSPENDED: t('my.assets.accountStatus.SUSPENDED', '停止中'), REVOKED: t('my.assets.accountStatus.REVOKED', '失効済') };
            const statusBadge = '<span class="badge ' + (acc.status === 'ACTIVE' ? 'bg-success' : 'bg-secondary') + '">' + escapeHtml(accountStatusLabels[acc.status] || t('common.label.other', 'その他')) + '</span>';
            const tr = $(`
                <tr>
                    <td class="prose-cell">${escapeHtml(acc.systemName || t('my.assets.unknownSystem', 'システム（名称不明）'))}</td>
                    <td class="account-identifier-cell"><strong class="text-info">${escapeHtml(acc.accountIdentifier)}</strong></td>
                    <td><span class="badge bg-dark">${escapeHtml(permissionLabels[acc.permissionLevel] || t('my.assets.permission.MEMBER', 'メンバー'))}</span></td>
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
            tbody.append('<tr><td colspan="3" class="text-center py-3 text-muted">' + escapeHtml(t('my.assets.emptyLicenses', '割り当てられている有償ライセンスはありません')) + '</td></tr>');
            return;
        }

        licenses.forEach(function (lic) {
            const licenseStatusLabels = { ACTIVE: t('my.assets.licenseStatus.ACTIVE', '有効'), RELEASED: t('my.assets.licenseStatus.RELEASED', '解除済') };
            const statusBadge = '<span class="badge ' + (lic.status === 'ACTIVE' ? 'bg-success' : 'bg-secondary') + '">' + escapeHtml(licenseStatusLabels[lic.status] || t('common.label.other', 'その他')) + '</span>';
            const tr = $(`
                <tr>
                    <td>${escapeHtml(lic.planName || t('my.assets.unknownLicense', 'ライセンス（名称不明）'))}</td>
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
