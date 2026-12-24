/**
 * 労働条件カード（#1257〜#1258）。要員詳細と候補者詳細で共用する。
 * 編集は管理者・HR、マネージャーは参照のみ（賃金等はAPI応答に含まれない）、
 * 営業にはカード自体を出さない。確定した版は変えられず、新しい版を作る。
 */
(function () {
    'use strict';
    let targetType = null;
    let targetId = null;
    let canEdit = false;
    let itemsById = {};
    let editingId = null;
    let editingVersion = null;
    let noticeConditionId = null;

    const FIELDS = ['revisionReason', 'contractConclusionDate', 'termType', 'effectiveFrom',
        'effectiveTo', 'contractStartDate', 'contractEndDate', 'workplaceInitial', 'workplaceScope',
        'jobInitial', 'jobScope', 'workStartTime', 'workEndTime', 'breakMinutes',
        'weeklyScheduledHours', 'workStyle', 'wageType', 'wageAmount', 'overtimePremiumRate',
        'renewalType', 'renewalCriteria', 'renewalLimitType', 'renewalLimitValue',
        'renewalLimitExplanationDate', 'holidaysDetail', 'leaveDetail', 'wageClosingDay',
        'wagePaymentDay', 'wagePaymentMethod'];

    function t(key, fallback) { return SES.i18n.t(key, fallback); }
    function esc(v) { return SES.escapeHtml(v == null ? '' : String(v)); }

    function load() {
        const card = document.getElementById('labor-condition-card');
        if (!card) return;
        targetType = card.getAttribute('data-target-type');
        targetId = new URLSearchParams(window.location.search).get('id');
        if (!targetId) return;
        const param = targetType === 'candidate' ? 'candidateId' : 'engineerId';
        $.ajax({
            url: '/api/labor-conditions?' + param + '=' + encodeURIComponent(targetId),
            method: 'GET',
            success: function (res) {
                if (res.code === 200 && res.data) render(res.data);
                else renderError(res.message);
            },
            error: function (xhr) {
                renderError(xhr.responseJSON && xhr.responseJSON.message);
            }
        });
    }

    function renderError(message) {
        $('#labor-condition-list').html(
            '<li class="list-group-item bg-transparent text-muted small py-3 text-center">'
            + esc(message || t('laborCondition.empty', '労働条件はまだ登録されていません')) + '</li>');
    }

    function render(data) {
        canEdit = data.canEdit === true;
        $('#labor-condition-add').prop('disabled', !canEdit);
        $('#labor-condition-readonly').toggleClass('d-none', canEdit);
        const diffs = data.dispatchDifferences || [];
        $('#labor-condition-difference')
            .toggleClass('d-none', diffs.length === 0)
            .text(diffs.length ? t('laborCondition.dispatchDifference',
                '派遣の雇用条件と食い違う項目があります') + ': ' + diffs.join(', ') : '');
        const items = data.items || [];
        itemsById = {};
        if (!items.length) {
            $('#labor-condition-list').html(
                '<li class="list-group-item bg-transparent text-muted small py-3 text-center">'
                + esc(t('laborCondition.empty', '労働条件はまだ登録されていません')) + '</li>');
            return;
        }
        $('#labor-condition-list').html(items.map(function (item) {
            itemsById[item.id] = item;
            const current = data.currentId === item.id
                ? ' <span class="badge bg-success">' + esc(t('laborCondition.current', '現在の版')) + '</span>' : '';
            const status = item.status === 'CONFIRMED'
                ? '<span class="badge bg-primary">' + esc(t('laborCondition.confirmed', '確定')) + '</span>'
                : '<span class="badge bg-secondary">' + esc(t('laborCondition.draft', '下書き')) + '</span>';
            const notice = item.status === 'CONFIRMED' && item.revisionReason !== 'MIGRATION'
                ? (item.noticeDelivered
                    ? ' <span class="badge bg-success">' + esc(t('laborCondition.noticeDelivered', '通知書交付済み')) + '</span>'
                    : ' <span class="badge bg-warning text-dark">' + esc(t('laborCondition.noticeUndelivered', '通知書未交付')) + '</span>')
                : '';
            const changed = (item.changedFields && item.changedFields.length)
                ? '<div class="text-muted small">' + esc(t('laborCondition.changedFields', '前の版との違い'))
                    + ': ' + esc(item.changedFields.join(', ')) + '</div>' : '';
            let buttons = '';
            if (canEdit) {
                if (item.status === 'DRAFT') {
                    buttons += btn('LaborConditionCard.openEdit(' + item.id + ')', t('laborCondition.edit', '編集'))
                        + btn('LaborConditionCard.confirm(' + item.id + ')', t('laborCondition.confirm', '確定する'))
                        + btn('LaborConditionCard.remove(' + item.id + ')', t('laborCondition.delete', '削除'));
                } else {
                    buttons += btn('LaborConditionCard.copy(' + item.id + ')', t('laborCondition.copy', '新しい版を作る'));
                    if (item.revisionReason !== 'MIGRATION') {
                        buttons += btn('LaborConditionCard.openNotice(' + item.id + ')',
                            t('laborNotice.generate', '通知書を作って渡す'));
                    }
                }
            }
            return '<li class="list-group-item bg-transparent text-light py-3">'
                + '<div class="d-flex justify-content-between align-items-start gap-2"><div>'
                + status + current + notice
                + ' <span class="fw-bold">' + esc(t('laborCondition.reason.' + item.revisionReason, item.revisionReason)) + '</span>'
                + ' <span class="text-muted small">' + esc(item.effectiveFrom || '-') + ' 〜 ' + esc(item.effectiveTo || '-') + '</span>'
                + '<div class="small">' + esc(t('laborCondition.term.' + item.termType, item.termType || ''))
                + ' ' + esc(item.contractStartDate || '-') + ' 〜 ' + esc(item.contractEndDate || '-') + '</div>'
                + '<div class="small text-muted">' + esc(item.workplaceInitial || '') + ' / ' + esc(item.jobInitial || '')
                + ' / ' + esc(item.workStartTime || '') + '〜' + esc(item.workEndTime || '') + '</div>'
                + changed + '</div><div class="d-flex flex-wrap gap-1 justify-content-end">' + buttons + '</div></div></li>';
        }).join(''));
    }

    function btn(onclick, label) {
        return '<button type="button" class="btn btn-sm btn-outline-info py-0 px-2" onclick="'
            + onclick + '">' + esc(label) + '</button>';
    }

    function fillForm(item) {
        FIELDS.forEach(function (f) {
            const el = document.getElementById('lc-' + f);
            if (el) el.value = item && item[f] != null ? item[f] : '';
        });
        if (!item) {
            document.getElementById('lc-overtimePremiumRate').value = '25';
        }
        const detail = {};
        if (item) {
            Object.keys(item).forEach(function (k) {
                if (FIELDS.indexOf(k) < 0 && ['id', 'engineerId', 'candidateId', 'previousId',
                    'status', 'confirmedAt', 'confirmedBy', 'version', 'noticeDelivered',
                    'dispatchDifferences', 'changedFields'].indexOf(k) < 0 && item[k] != null) {
                    detail[k] = item[k];
                }
            });
        }
        document.getElementById('lc-detailJson').value =
            Object.keys(detail).length ? JSON.stringify(detail) : '';
        checkPremium();
    }

    function checkPremium() {
        const v = parseFloat(document.getElementById('lc-overtimePremiumRate').value);
        $('#lc-premium-warning').toggleClass('d-none', !(v < 25));
    }

    function showModal(id) {
        bootstrap.Modal.getOrCreateInstance(document.getElementById(id)).show();
    }
    function hideModal(id) {
        const m = bootstrap.Modal.getInstance(document.getElementById(id));
        if (m) m.hide();
    }

    function collect() {
        const body = {};
        FIELDS.forEach(function (f) {
            const el = document.getElementById('lc-' + f);
            const v = el ? el.value.trim() : '';
            if (v !== '') body[f] = isNaN(v) || ['workStartTime', 'workEndTime'].indexOf(f) >= 0
                || /Detail|Initial|Scope|Criteria|Day|Method|Reason|Type|Style/.test(f) ? v : Number(v);
        });
        const detailText = document.getElementById('lc-detailJson').value.trim();
        if (detailText) Object.assign(body, JSON.parse(detailText));
        if (targetType === 'candidate') body.candidateId = Number(targetId);
        else body.engineerId = Number(targetId);
        return body;
    }

    window.LaborConditionCard = {
        checkPremium: checkPremium,
        openNew: function () {
            editingId = null; editingVersion = null; fillForm(null);
            showModal('labor-condition-modal');
        },
        openEdit: function (id) {
            const item = itemsById[id];
            editingId = id; editingVersion = item.version; fillForm(item);
            showModal('labor-condition-modal');
        },
        save: function () {
            let body;
            try { body = collect(); } catch (e) { Toast.error(String(e)); return; }
            if (editingId) body.version = editingVersion;
            $.ajax({
                url: '/api/labor-conditions' + (editingId ? '/' + editingId : ''),
                method: editingId ? 'PUT' : 'POST',
                contentType: 'application/json',
                data: JSON.stringify(body),
                success: function (res) {
                    if (res.code === 200) { hideModal('labor-condition-modal'); load(); }
                    else Toast.error(res.message);
                },
                error: function (xhr) {
                    Toast.error((xhr.responseJSON && xhr.responseJSON.message) || 'error');
                }
            });
        },
        confirm: function (id) {
            const item = itemsById[id];
            $.ajax({
                url: '/api/labor-conditions/' + id + '/confirm?version=' + item.version,
                method: 'POST',
                success: function (res) {
                    if (res.code === 200) load(); else Toast.error(res.message);
                },
                error: function (xhr) {
                    Toast.error((xhr.responseJSON && xhr.responseJSON.message) || 'error');
                }
            });
        },
        remove: function (id) {
            const item = itemsById[id];
            $.ajax({
                url: '/api/labor-conditions/' + id + '?version=' + item.version,
                method: 'DELETE',
                success: function () { load(); },
                error: function (xhr) {
                    Toast.error((xhr.responseJSON && xhr.responseJSON.message) || 'error');
                }
            });
        },
        copy: function (id) {
            const reason = window.prompt(t('laborCondition.reason', '理由')
                + ' (RENEWAL/CHANGE/INDEFINITE_CONVERSION)', 'CHANGE');
            if (!reason) return;
            $.ajax({
                url: '/api/labor-conditions/' + id + '/copy?revisionReason='
                    + encodeURIComponent(reason),
                method: 'POST',
                success: function (res) {
                    if (res.code === 200) load(); else Toast.error(res.message);
                },
                error: function (xhr) {
                    Toast.error((xhr.responseJSON && xhr.responseJSON.message) || 'error');
                }
            });
        },
        openNotice: function (id) {
            noticeConditionId = id;
            $.ajax({
                url: '/api/labor-conditions/' + id + '/notices',
                method: 'GET',
                success: function (res) {
                    const items = (res && res.data) || [];
                    $('#labor-notice-list').html(items.map(function (n) {
                        return '<li class="list-group-item bg-transparent text-light small d-flex justify-content-between">'
                            + '<span>' + esc(n.formType) + ' / ' + esc(n.deliveryMethod || '-')
                            + ' / ' + esc(String(n.deliveredAt || '').replace('T', ' ').substring(0, 16))
                            + (n.confirmedAt ? ' / ' + esc(t('laborNotice.receipt', '受け取りました')) : '')
                            + '</span><span>'
                            + btn('LaborConditionCard.downloadNotice(' + n.deliveryId + ')',
                                t('laborNotice.download', '通知書を開く（PDF）'))
                            + (n.confirmedAt ? '' : btn('LaborConditionCard.recordReceipt(' + n.deliveryId + ')',
                                t('laborNotice.recordReceipt', '受け取りを記録')))
                            + '</span></li>';
                    }).join(''));
                }
            });
            showModal('labor-notice-modal');
        },
        deliverNotice: function () {
            const body = {
                formType: document.getElementById('ln-formType').value || null,
                deliveryMethod: document.getElementById('ln-method').value,
                recipientWishConfirmed: document.getElementById('ln-wish').checked,
                recipientWishConfirmedDate: document.getElementById('ln-wishDate').value || null,
                recipientEmail: document.getElementById('ln-email').value || null
            };
            $.ajax({
                url: '/api/labor-conditions/' + noticeConditionId + '/notice',
                method: 'POST',
                contentType: 'application/json',
                data: JSON.stringify(body),
                success: function (res) {
                    if (res.code === 200) {
                        hideModal('labor-notice-modal'); load();
                        if (body.deliveryMethod === 'PAPER' && res.data) {
                            window.open('/api/labor-conditions/notices/'
                                + res.data.deliveryId + '/download', '_blank');
                        }
                    } else Toast.error(res.message);
                },
                error: function (xhr) {
                    Toast.error((xhr.responseJSON && xhr.responseJSON.message) || 'error');
                }
            });
        },
        downloadNotice: function (deliveryId) {
            window.open('/api/labor-conditions/notices/' + deliveryId + '/download', '_blank');
        },
        recordReceipt: function (deliveryId) {
            $.ajax({
                url: '/api/labor-conditions/notices/' + deliveryId + '/receipt',
                method: 'POST',
                success: function () {
                    LaborConditionCard.openNotice(noticeConditionId); load();
                },
                error: function (xhr) {
                    Toast.error((xhr.responseJSON && xhr.responseJSON.message) || 'error');
                }
            });
        },
        hasConditions: function () {
            return Object.keys(itemsById).length > 0;
        },
        reload: load
    };

    $(document).ready(load);
})();
