/** 労働条件の法人ひな型（#1257）。版を作るときに、空いている欄へ入れる会社の決まった値。 */
(function () {
    'use strict';
    const TEXT_FIELDS = ['wageClosingDay', 'wagePaymentDay', 'wagePaymentMethod', 'holidaysDetail', 'leaveDetail',
        'retirementDetail', 'continuedEmploymentDetail', 'dismissalGroundsDetail', 'consultationContactDetail',
        'explanationRequestContactDetail', 'workRulesLocation', 'socialInsuranceDetail', 'employmentInsuranceDetail'];
    let templates = [];
    let legalEntities = [];
    let editing = null;

    function t(key) { return SES.i18n.t(key); }
    function esc(v) { return SES.escapeHtml(v == null ? '' : String(v)); }
    function byId(id) { return document.getElementById(id); }
    // SES.api が失敗をトーストで出すので、ここでは記録だけする。
    function report(e) { console.error(e); }

    function entityName(id) {
        const found = legalEntities.find(function (e) { return e.id === id; });
        return found ? found.name : '';
    }

    function load() {
        Promise.all([SES.api.get('/api/labor-conditions/templates'), SES.api.get('/api/autocomplete/legal-entities')])
            .then(function (results) {
                templates = results[0] || [];
                legalEntities = results[1] || [];
                render();
            }).catch(report);
    }

    function render() {
        byId('lt-body').innerHTML = templates.map(function (item) {
            return '<tr><td>' + esc(item.name) + '</td><td>' + esc(entityName(item.legalEntityId)) + '</td><td>'
                + esc(t(item.activeFlag === 1 ? 'laborTemplate.active' : 'laborTemplate.inactive'))
                + '</td><td class="text-end text-nowrap">'
                + '<button type="button" class="btn btn-sm btn-outline-info" data-edit="' + item.id + '">' + esc(t('common.btn.edit')) + '</button> '
                + '<button type="button" class="btn btn-sm btn-outline-danger" data-delete="' + item.id + '">' + esc(t('laborCondition.delete')) + '</button></td></tr>';
        }).join('') || '<tr><td colspan="4" class="text-center text-muted py-4">' + esc(t('common.msg.noData')) + '</td></tr>';
    }

    function openForm(item) {
        editing = item;
        byId('lt-name').value = item ? item.name || '' : '';
        byId('lt-legalEntityId').innerHTML = '<option value=""></option>' + legalEntities.map(function (e) {
            return '<option value="' + e.id + '">' + esc(e.name) + '</option>';
        }).join('');
        byId('lt-legalEntityId').value = item && item.legalEntityId != null ? item.legalEntityId : '';
        byId('lt-active').checked = !item || item.activeFlag === 1;
        TEXT_FIELDS.forEach(function (name) { byId('lt-' + name).value = item && item[name] ? item[name] : ''; });
        bootstrap.Modal.getOrCreateInstance(byId('labor-template-modal')).show();
    }

    function save() {
        const body = Object.assign({}, editing || {}, {
            name: byId('lt-name').value.trim(),
            legalEntityId: Number(byId('lt-legalEntityId').value) || null,
            activeFlag: byId('lt-active').checked ? 1 : 0
        });
        delete body.createdAt;
        delete body.updatedAt;
        TEXT_FIELDS.forEach(function (name) { body[name] = byId('lt-' + name).value.trim() || null; });
        if (!body.name || !body.legalEntityId) { Toast.error(t('laborTemplate.required')); return; }
        SES.api.post('/api/labor-conditions/templates', body).then(function () {
            bootstrap.Modal.getInstance(byId('labor-template-modal')).hide();
            Toast.success(t('common.msg.saved'));
            load();
        }).catch(report);
    }

    function remove(item) {
        Swal.fire({icon: 'warning', text: t('laborTemplate.deleteConfirm') + ' ' + item.name, showCancelButton: true,
            confirmButtonText: t('common.ok'), cancelButtonText: t('common.btn.cancel')})
            .then(function (result) {
                if (!result.isConfirmed) return;
                SES.api.delete('/api/labor-conditions/templates/' + item.id + '?version=' + item.version)
                    .then(load).catch(report);
            });
    }

    document.addEventListener('DOMContentLoaded', function () {
        if (!byId('lt-body')) return;
        byId('lt-add').addEventListener('click', function () { openForm(null); });
        byId('lt-save').addEventListener('click', save);
        byId('lt-body').addEventListener('click', function (e) {
            const button = e.target.closest('button');
            if (!button) return;
            const id = Number(button.dataset.edit || button.dataset.delete);
            const item = templates.find(function (x) { return x.id === id; });
            if (button.dataset.edit) openForm(item); else remove(item);
        });
        load();
    });
})();
