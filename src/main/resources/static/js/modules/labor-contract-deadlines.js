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

    let modalMode = null;
    let modalConditionId = null;

    function todayLocal() {
        const now = new Date();
        const pad = function (n) { return String(n).padStart(2, '0'); };
        return now.getFullYear() + '-' + pad(now.getMonth() + 1) + '-' + pad(now.getDate());
    }

    function openModal(mode, conditionId) {
        modalMode = mode;
        modalConditionId = conditionId;
        const decide = mode === 'decide';
        document.getElementById('labor-deadline-modal-title').textContent = decide
            ? t('laborDeadline.saveDecision', '判断を記録')
            : t('laborDeadline.applyConversion', '無期転換の申込みを記録');
        ['ld-decision-row', 'ld-reason-row', 'ld-notified-row'].forEach(function (id) {
            document.getElementById(id).classList.toggle('d-none', !decide);
        });
        document.getElementById('ld-applied-row').classList.toggle('d-none', decide);
        document.getElementById('ld-decision').value = 'UNDER_REVIEW';
        document.getElementById('ld-reason').value = '';
        document.getElementById('ld-notified-date').value = '';
        document.getElementById('ld-applied-date').value = todayLocal();
        bootstrap.Modal.getOrCreateInstance(
            document.getElementById('labor-deadline-modal')).show();
    }

    window.LaborDeadlines = {
        decide: function (conditionId) { openModal('decide', conditionId); },
        convert: function (conditionId) { openModal('convert', conditionId); },
        submit: function () {
            const decide = modalMode === 'decide';
            const body = decide
                ? {
                    laborConditionId: modalConditionId,
                    decision: document.getElementById('ld-decision').value,
                    reason: document.getElementById('ld-reason').value || null,
                    notifiedDate: document.getElementById('ld-notified-date').value || null
                }
                : {
                    laborConditionId: modalConditionId,
                    appliedDate: document.getElementById('ld-applied-date').value
                };
            $.ajax({
                url: decide ? '/api/labor-conditions/decisions'
                    : '/api/labor-conditions/conversions',
                method: 'POST',
                contentType: 'application/json',
                data: JSON.stringify(body),
                success: function (res) {
                    if (res.code === 200) {
                        bootstrap.Modal.getInstance(
                            document.getElementById('labor-deadline-modal')).hide();
                        load('');
                    } else Toast.error(res.message);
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
