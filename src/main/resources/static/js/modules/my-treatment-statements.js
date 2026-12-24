/**
 * 本人に交付された明示書（#1091）。
 * 雇入れ時・派遣時の待遇明示書と就業条件明示書を一覧し、PDFを開ける。
 */
(function () {
    'use strict';

    function t(key, fallback) {
        return SES.i18n.t(key, fallback);
    }

    function formatDateTime(value) {
        return value ? String(value).replace('T', ' ').substring(0, 16) : '-';
    }

    function render(items) {
        const body = document.getElementById('my-treatment-statement-body');
        if (!items || items.length === 0) {
            body.innerHTML = '<tr><td colspan="5" class="text-center py-4 text-muted">'
                + SES.escapeHtml(t('my.treatmentStatements.empty', '交付された明示書はまだありません'))
                + '</td></tr>';
            return;
        }
        body.innerHTML = items.map(function (item) {
            const typeLabel = t('doc.title.' + item.documentType, item.documentType);
            const methodLabel = item.deliveryMethod
                ? t('cpp.document.method.' + item.deliveryMethod, item.deliveryMethod) : '-';
            const confirmed = item.confirmedAt
                ? '<span class="text-success small"><i class="bi bi-check-circle"></i> '
                    + SES.escapeHtml(formatDateTime(item.confirmedAt)) + '</span>'
                : '<span class="text-muted small">'
                    + SES.escapeHtml(t('my.treatmentStatements.notConfirmed', '未確認')) + '</span>';
            return '<tr>'
                + '<td class="px-3 py-2 small">' + SES.escapeHtml(typeLabel) + '</td>'
                + '<td class="py-2 small text-muted">' + SES.escapeHtml(formatDateTime(item.deliveredAt)) + '</td>'
                + '<td class="py-2 small">' + SES.escapeHtml(methodLabel) + '</td>'
                + '<td class="py-2 small">' + confirmed + '</td>'
                + '<td class="px-3 py-2 text-end">'
                + '<button type="button" class="btn btn-sm btn-outline-info" '
                + 'onclick="MyTreatmentStatements.download(' + item.id + ')">'
                + '<i class="bi bi-file-earmark-pdf me-1"></i>'
                + SES.escapeHtml(t('my.treatmentStatements.download', '開く（PDF）')) + '</button>'
                + (item.documentType === 'LABOR_CONDITION_NOTICE' && !item.confirmedAt
                    ? ' <button type="button" class="btn btn-sm btn-outline-success" '
                        + 'onclick="MyTreatmentStatements.receipt(' + item.id + ')">'
                        + SES.escapeHtml(t('laborNotice.receipt', '受け取りました')) + '</button>'
                        + '<div class="text-muted small mt-1">'
                        + SES.escapeHtml(t('laborNotice.receiptNote',
                            '受け取りの記録であって、労働条件への同意ではありません')) + '</div>'
                    : '')
                + '</td></tr>';
        }).join('');
    }

    function load() {
        $.ajax({
            url: '/api/my/treatment-statements',
            method: 'GET',
            success: function (res) {
                if (res.code === 200) {
                    render(res.data || []);
                } else {
                    Toast.error(res.message || t('my.treatmentStatements.loadFailed', '明示書の取得に失敗しました'));
                }
            },
            error: function (err) {
                Toast.error((err.responseJSON && err.responseJSON.message)
                    || t('my.treatmentStatements.loadFailed', '明示書の取得に失敗しました'));
            }
        });
    }

    window.MyTreatmentStatements = {
        download: function (deliveryId) {
            window.open('/api/my/treatment-statements/' + deliveryId + '/download', '_blank');
        },
        receipt: function (deliveryId) {
            $.ajax({
                url: '/api/my/treatment-statements/' + deliveryId + '/receipt',
                method: 'POST',
                success: function () { load(); },
                error: function (err) {
                    Toast.error((err.responseJSON && err.responseJSON.message) || 'error');
                }
            });
        }
    };

    $(document).ready(load);
})();
