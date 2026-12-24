/** 雇用契約の期限（#1259）。90・60・30日以内、予告が要る人、無期転換が近い人で絞る。 */
(function () {
    'use strict';
    function t(key, fallback) { return SES.i18n.t(key, fallback); }
    function esc(v) { return SES.escapeHtml(v == null ? '' : String(v)); }

    function load(filter) {
        $.ajax({
            url: '/api/labor-conditions/deadlines' + (filter ? '?' + filter : ''),
            method: 'GET',
            success: function (res) {
                if (res.code === 200) render(res.data || []);
                else Toast.error(res.message);
            },
            error: function (xhr) {
                Toast.error((xhr.responseJSON && xhr.responseJSON.message) || 'error');
            }
        });
    }

    function render(items) {
        const body = document.getElementById('labor-deadline-body');
        if (!items.length) {
            body.innerHTML = '<tr><td colspan="7" class="text-center py-4 text-muted">'
                + esc(t('laborDeadline.empty', '対象者はいません')) + '</td></tr>';
            return;
        }
        body.innerHTML = items.map(function (item) {
            const overdue = item.overdue
                ? ' <span class="badge bg-danger">' + esc(t('laborDeadline.overdue', '期限を過ぎています')) + '</span>' : '';
            const decision = item.decision
                ? esc(t('laborDeadline.decision.' + item.decision, item.decision)) : '-';
            const conversion = item.conversionApplicable
                ? esc(item.conversionEligibleFrom || '') : '-';
            const cooling = item.coolingNeedsConfirmation
                ? '<span class="badge bg-warning text-dark">'
                    + esc(t('laborDeadline.coolingNeedsConfirmation', '確認が必要')) + '</span>' : '-';
            return '<tr' + (item.overdue ? ' class="table-danger"' : '') + '>'
                + '<td class="px-3 py-2 small"><a href="/engineer/detail?id=' + item.engineerId + '">'
                + esc(item.engineerName) + '</a>' + overdue + '</td>'
                + '<td class="py-2 small">' + esc(item.contractEndDate || '-') + '</td>'
                + '<td class="py-2 small">' + decision + '</td>'
                + '<td class="py-2 small">' + esc(item.nonRenewalNoticeDeadline || '-') + '</td>'
                + '<td class="py-2 small">' + conversion + '</td>'
                + '<td class="py-2 small">' + cooling + '</td>'
                + '<td class="px-3 py-2 text-end">'
                + '<button type="button" class="btn btn-sm btn-outline-info py-0 px-2" '
                + 'onclick="LaborDeadlines.decide(' + item.laborConditionId + ')">'
                + esc(t('laborDeadline.saveDecision', '判断を記録')) + '</button> '
                + (item.conversionApplicable
                    ? '<button type="button" class="btn btn-sm btn-outline-success py-0 px-2" '
                        + 'onclick="LaborDeadlines.convert(' + item.laborConditionId + ')">'
                        + esc(t('laborDeadline.applyConversion', '無期転換の申込みを記録')) + '</button>' : '')
                + '</td></tr>';
        }).join('');
    }

    window.LaborDeadlines = {
        decide: function (conditionId) {
            const decision = window.prompt(
                t('laborDeadline.colDecision', '判断') + ' (RENEW/NOT_RENEW/UNDER_REVIEW)',
                'UNDER_REVIEW');
            if (!decision) return;
            $.ajax({
                url: '/api/labor-conditions/decisions',
                method: 'POST',
                contentType: 'application/json',
                data: JSON.stringify({ laborConditionId: conditionId, decision: decision }),
                success: function (res) {
                    if (res.code === 200) load(''); else Toast.error(res.message);
                },
                error: function (xhr) {
                    Toast.error((xhr.responseJSON && xhr.responseJSON.message) || 'error');
                }
            });
        },
        convert: function (conditionId) {
            const appliedDate = window.prompt('appliedDate (yyyy-MM-dd)',
                new Date().toISOString().substring(0, 10));
            if (!appliedDate) return;
            $.ajax({
                url: '/api/labor-conditions/conversions',
                method: 'POST',
                contentType: 'application/json',
                data: JSON.stringify({ laborConditionId: conditionId, appliedDate: appliedDate }),
                success: function (res) {
                    if (res.code === 200) load(''); else Toast.error(res.message);
                },
                error: function (xhr) {
                    Toast.error((xhr.responseJSON && xhr.responseJSON.message) || 'error');
                }
            });
        }
    };

    $(document).ready(function () {
        document.querySelectorAll('#labor-deadline-filters button').forEach(function (button) {
            button.addEventListener('click', function () {
                load(button.getAttribute('data-filter'));
            });
        });
        load('');
    });
})();
