// 36協定の登録画面（#1131）。上限は画面では時間、APIでは分で受け渡す。
(() => {
    const form = document.getElementById('overtimeAgreementForm');
    if (!form) return;
    const API = '/api/work-records/overtime-agreements';
    let agreements = [];
    let editing = null;
    let applicability = [];

    loadLegalEntities();
    load();
    loadApplicability();
    document.getElementById('oaApplicabilityUnconfirmedOnly').addEventListener('change', renderApplicability);
    document.getElementById('oaApplicabilityAll').addEventListener('change', event => {
        document.querySelectorAll('.oa-applicability-select').forEach(box => { box.checked = event.target.checked; });
    });
    document.querySelectorAll('[data-oa-apply]').forEach(button =>
        button.addEventListener('click', () => applyApplicability(button.dataset.oaApply === 'true')));
    form.addEventListener('submit', save);
    document.getElementById('oaCancelEdit').addEventListener('click', () => resetForm());
    document.getElementById('overtimeAgreementBody').addEventListener('click', event => {
        const editButton = event.target.closest('[data-oa-edit]');
        const deleteButton = event.target.closest('[data-oa-delete]');
        if (editButton) startEdit(Number(editButton.dataset.oaEdit));
        if (deleteButton) remove(Number(deleteButton.dataset.oaDelete));
    });

    function loadLegalEntities() {
        fetch('/api/autocomplete/legal-entities').then(read).then(data => {
            if (data.code !== 200) return;
            const select = document.getElementById('oaLegalEntity');
            select.innerHTML = (data.data || []).map(option =>
                `<option value="${esc(option.id)}">${esc(option.name || option.id)}</option>`).join('');
        }).catch(() => {});
    }

    function load() {
        fetch(API).then(read).then(data => {
            if (data.code !== 200) return showError(data.message);
            clearError();
            agreements = data.data || [];
            render();
        }).catch(showError);
    }

    function render() {
        document.getElementById('overtimeAgreementBody').innerHTML = agreements.length === 0
            ? `<tr><td colspan="10" class="text-muted">${esc(t('overtimeAgreement.empty', '36協定が登録されていません'))}</td></tr>`
            : agreements.map(row => `<tr>
                <td class="text-nowrap">${esc(row.legalEntityName || row.legalEntityId)}</td>
                <td class="text-nowrap">${esc(row.validFrom || '')} – ${esc(row.validTo || t('overtimeAgreement.noEnd', '終了日なし'))}</td>
                <td class="text-nowrap">${esc(row.specialClause ? t('overtimeAgreement.specialClauseYes', 'あり') : t('overtimeAgreement.specialClauseNo', 'なし'))}</td>
                <td class="text-end">${esc(hours(row.normalMonthLimitMinutes))}</td>
                <td class="text-end">${esc(hours(row.normalYearLimitMinutes))}</td>
                <td class="text-end">${esc(hours(row.specialYearLimitMinutes))}</td>
                <td class="text-end">${esc(hours(row.totalMonthLimitMinutes))}</td>
                <td class="text-end">${esc(hours(row.multiMonthAverageLimitMinutes))}</td>
                <td class="text-end">${esc(row.exceedMonthCountLimit ?? '')}</td>
                <td class="text-end text-nowrap">
                    <button type="button" class="btn btn-sm btn-outline-primary" data-oa-edit="${esc(row.id)}">${esc(t('common.edit', '編集'))}</button>
                    <button type="button" class="btn btn-sm btn-outline-danger" data-oa-delete="${esc(row.id)}">${esc(t('common.delete', '削除'))}</button>
                </td></tr>`).join('');
    }

    // ---- 要員ごとの適用区分（未確認のままだと上限を判定できない） ----
    function loadApplicability() {
        fetch(`${API}/applicability`).then(read).then(data => {
            if (data.code !== 200) return showError(data.message);
            applicability = data.data || [];
            renderApplicability();
        }).catch(showError);
    }

    function renderApplicability() {
        const isUnconfirmed = row => row.exempt === null || row.exempt === undefined;
        const unconfirmedOnly = document.getElementById('oaApplicabilityUnconfirmedOnly').checked;
        const rows = unconfirmedOnly ? applicability.filter(isUnconfirmed) : applicability;
        const unconfirmed = applicability.filter(isUnconfirmed).length;
        const counter = document.getElementById('oaApplicabilityUnconfirmed');
        counter.textContent = SES.i18n.t('overtimeAgreement.applicability.unconfirmedCount', [unconfirmed], '未確認: {0}人');
        counter.classList.toggle('text-warning', unconfirmed > 0);
        document.getElementById('oaApplicabilityAll').checked = false;
        const typeKeys = { '正社員': 'engineer.employmentType.fulltime', '契約社員': 'engineer.employmentType.contract', 'BP': 'engineer.employmentType.bp' };
        document.getElementById('oaApplicabilityBody').innerHTML = rows.length === 0
            ? `<tr><td colspan="4" class="text-muted">${esc(t('overtimeAgreement.applicability.empty', '対象の要員はいません'))}</td></tr>`
            : rows.map(row => {
                const status = isUnconfirmed(row)
                    ? ['status-warning', t('overtimeAgreement.applicability.unconfirmed', '未確認')]
                    : row.exempt ? ['status-secondary', t('overtimeAgreement.applicability.exempt', '適用除外')]
                        : ['status-success', t('overtimeAgreement.applicability.target', '適用対象')];
                const type = typeKeys[row.employmentType] ? t(typeKeys[row.employmentType], row.employmentType) : row.employmentType;
                return `<tr>
                    <td><input type="checkbox" class="form-check-input oa-applicability-select" value="${esc(row.engineerId)}" aria-label="${esc(row.engineerName)}"></td>
                    <td>${esc(row.engineerName)}</td>
                    <td class="text-nowrap">${esc(type)}</td>
                    <td><span class="status-badge ${status[0]} text-nowrap">${esc(status[1])}</span></td></tr>`;
            }).join('');
    }

    function applyApplicability(exempt) {
        const engineerIds = Array.from(document.querySelectorAll('.oa-applicability-select:checked'))
            .map(box => Number(box.value));
        if (engineerIds.length === 0) {
            SES.toast.error(t('overtimeAgreement.applicability.validation.engineerRequired', '要員を選んでください'));
            return;
        }
        SES.once('overtime-agreements.applicability', () => fetch(`${API}/applicability`, {
            method: 'PUT',
            headers: Object.assign({ 'Content-Type': 'application/json' }, SES.csrf.header()),
            body: JSON.stringify({ engineerIds: engineerIds, exempt: exempt })
        }).then(read).then(data => {
            if (data.code !== 200) return showError(data.message);
            clearError();
            SES.toast.success(t('common.saveSuccess', '保存しました'));
            loadApplicability();
        }).catch(showError));
    }

    function startEdit(id) {
        const row = agreements.find(agreement => agreement.id === id);
        if (!row) return;
        editing = row;
        document.getElementById('overtimeAgreementFormTitle').textContent = t('overtimeAgreement.edit', '36協定を変更');
        document.getElementById('oaCancelEdit').classList.remove('d-none');
        setValue('oaLegalEntity', row.legalEntityId);
        setValue('oaValidFrom', row.validFrom ? String(row.validFrom).slice(0, 7) : '');
        setValue('oaValidTo', row.validTo || '');
        document.getElementById('oaSpecialClause').checked = !!row.specialClause;
        setValue('oaNormalMonthLimit', hours(row.normalMonthLimitMinutes));
        setValue('oaNormalYearLimit', hours(row.normalYearLimitMinutes));
        setValue('oaSpecialYearLimit', hours(row.specialYearLimitMinutes));
        setValue('oaTotalMonthLimit', hours(row.totalMonthLimitMinutes));
        setValue('oaMultiMonthAverageLimit', hours(row.multiMonthAverageLimitMinutes));
        setValue('oaExceedMonthCountLimit', row.exceedMonthCountLimit ?? '');
        setValue('oaWarningThreshold', row.warningThresholdPercent ?? '');
        setValue('oaWarningRecipients', row.warningRecipients || '');
        form.scrollIntoView({ behavior: 'smooth', block: 'start' });
    }

    function resetForm() {
        editing = null;
        form.reset();
        document.getElementById('overtimeAgreementFormTitle').textContent = t('overtimeAgreement.add', '36協定を登録');
        document.getElementById('oaCancelEdit').classList.add('d-none');
    }

    function save(event) {
        event.preventDefault();
        const validFromMonth = value('oaValidFrom');
        const body = {
            legalEntityId: Number(value('oaLegalEntity')) || null,
            // 対象月の判定は月初 asOf のため、適用開始は選んだ月の1日で登録する。
            validFrom: validFromMonth ? `${validFromMonth}-01` : null,
            validTo: value('oaValidTo') || null,
            specialClause: document.getElementById('oaSpecialClause').checked,
            normalMonthLimitMinutes: minutes('oaNormalMonthLimit'),
            normalYearLimitMinutes: minutes('oaNormalYearLimit'),
            specialYearLimitMinutes: minutes('oaSpecialYearLimit'),
            totalMonthLimitMinutes: minutes('oaTotalMonthLimit'),
            multiMonthAverageLimitMinutes: minutes('oaMultiMonthAverageLimit'),
            exceedMonthCountLimit: integer('oaExceedMonthCountLimit'),
            warningThresholdPercent: integer('oaWarningThreshold'),
            warningRecipients: value('oaWarningRecipients').trim() || null,
            version: editing ? editing.version : null
        };
        const url = editing ? `${API}/${editing.id}` : API;
        fetch(url, {
            method: editing ? 'PUT' : 'POST',
            headers: Object.assign({ 'Content-Type': 'application/json' }, SES.csrf.header()),
            body: JSON.stringify(body)
        }).then(read).then(data => {
            if (data.code !== 200) return showError(data.message);
            clearError();
            SES.toast.success(t('common.saveSuccess', '保存しました'));
            resetForm();
            load();
        }).catch(showError);
    }

    function remove(id) {
        Swal.fire({
            title: t('common.deleteConfirmTitle', '削除確認'),
            text: t('overtimeAgreement.deleteConfirm', 'この36協定を削除しますか？削除すると、その期間の残業上限は判定できなくなります。'),
            icon: 'warning',
            showCancelButton: true,
            confirmButtonColor: '#d33',
            confirmButtonText: t('common.delete', '削除'),
            cancelButtonText: t('common.cancel', 'キャンセル')
        }).then(result => {
            if (!result.isConfirmed) return;
            fetch(`${API}/${id}`, { method: 'DELETE', headers: SES.csrf.header() })
                .then(read).then(data => {
                    if (data.code !== 200) return showError(data.message);
                    clearError();
                    SES.toast.success(t('common.deleted', '削除しました'));
                    if (editing && editing.id === id) resetForm();
                    load();
                }).catch(showError);
        });
    }

    function hours(minutesValue) {
        if (minutesValue === null || minutesValue === undefined) return '';
        const value = Number(minutesValue) / 60;
        return Number.isInteger(value) ? String(value) : String(Math.round(value * 100) / 100);
    }
    function minutes(id) {
        const raw = value(id);
        return raw === '' ? null : Math.round(Number(raw) * 60);
    }
    function integer(id) {
        const raw = value(id);
        return raw === '' ? null : Number(raw);
    }
    function value(id) { return document.getElementById(id).value; }
    function setValue(id, newValue) { document.getElementById(id).value = newValue ?? ''; }
    function read(response) { return response.json(); }
    function t(key, fallback) { return SES.i18n.t(key, fallback); }
    function esc(input) { return SES.escapeHtml(String(input ?? '')); }
    function showError(error) {
        const el = document.getElementById('overtimeAgreementError');
        const message = error && error.message ? error.message : error;
        el.textContent = message || t('overtimeAgreement.error', '36協定の処理に失敗しました');
        el.classList.remove('d-none');
    }
    function clearError() { document.getElementById('overtimeAgreementError').classList.add('d-none'); }
})();
