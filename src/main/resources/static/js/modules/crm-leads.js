$(function () { loadAssignees(); loadLeads(); });

// ステータス値は日本語の内部値のまま送受信し、表示だけ言語に合わせる（#451）。
const LEAD_STATUS_LABEL_KEYS = { '未対応': 'crm.lead.status.new', '対応中': 'crm.lead.status.progress', '転換済': 'crm.lead.status.converted', '破棄': 'crm.lead.status.discarded' };
function leadStatusLabel(status) {
    return LEAD_STATUS_LABEL_KEYS[status] ? SES.i18n.t(LEAD_STATUS_LABEL_KEYS[status]) : (status || '');
}

function loadAssignees() {
    $.get('/api/crm/leads/assignees', res => {
        if (res.code !== 200) return;
        $('#lead-owner').html(`<option value="">${SES.escapeHtml(SES.i18n.t('crm.lead.unassigned'))}</option>` + (res.data || []).map(u => `<option value="${u.id}">${SES.escapeHtml(u.name || '')}</option>`).join(''));
        $('#opportunity-owner').html(`<option value="">${SES.escapeHtml(SES.i18n.t('crm.lead.unassigned'))}</option>` + (res.data || []).map(u => `<option value="${u.id}">${SES.escapeHtml(u.name || '')}</option>`).join(''));
    });
}

let leadPage = 1;
let leadLoadSeq = 0;

function loadLeads(page = 1) {
    leadPage = page;
    // 保存・削除の後の読み直しより遅れて届いた古い一覧で、消した行を戻さない（#1843）
    const seq = ++leadLoadSeq;
    $.get('/api/crm/leads', { status: $('#lead-status-filter').val(), companyName: $('#lead-company-filter').val(), current: page, size: 20 }, function (res) {
        if (seq !== leadLoadSeq) return;
        const payload = res.data || {}, rows = payload.records || payload;
        const html = (rows || []).map(lead => `<tr><td>${SES.escapeHtml(lead.companyName || '')}</td><td>${SES.escapeHtml(lead.contactName || '-')}</td><td class="d-none d-md-table-cell">${SES.escapeHtml(lead.source || '-')}</td><td><span class="badge bg-secondary">${SES.escapeHtml(leadStatusLabel(lead.status))}</span></td><td class="text-end"><div class="lead-actions d-flex flex-wrap justify-content-end align-items-center gap-1">${lead.status === '破棄' || (lead.status === '転換済' && lead.convertedCustomerId && lead.convertedOpportunityId) ? `<span class="text-muted">${SES.escapeHtml(leadStatusLabel(lead.status))}</span>` : lead.status === '転換済' ? `<button type="button" class="btn btn-sm btn-outline-primary" onclick="convertLead(${lead.id}, ${lead.version || 1})">${SES.escapeHtml(SES.i18n.t('crm.lead.convertMissing'))}</button>` : `<button type="button" class="btn btn-sm btn-outline-info" onclick="editLead(${lead.id})">${SES.escapeHtml(SES.i18n.t('common.edit'))}</button><button type="button" class="btn btn-sm btn-outline-primary" onclick="convertLead(${lead.id}, ${lead.version || 1})">${SES.escapeHtml(SES.i18n.t('crm.lead.convert'))}</button>`}<button type="button" class="btn btn-sm btn-outline-danger" onclick="deleteLead(${lead.id}, ${lead.version || 1})">${SES.escapeHtml(SES.i18n.t('common.delete'))}</button></div></td></tr>`).join('');
        $('#lead-table-body').html(html || `<tr><td colspan="5" class="text-center text-muted py-4">${SES.escapeHtml(SES.i18n.t('crm.lead.empty'))}</td></tr>`);
        renderLeadPagination(payload);
    }).fail(() => Toast.error(SES.i18n.t('crm.lead.loadFailed')));
}

function renderLeadPagination(page) {
    const pager = $('#lead-pagination');
    if (!page || page.pages === undefined || !page.total) { pager.empty().addClass('d-none'); return; }
    pager.removeClass('d-none');
    const total = page.total || 0;
    const start = total === 0 ? 0 : (page.current - 1) * page.size + 1;
    const end = Math.min(page.current * page.size, total);
    let html = `<div class="d-flex justify-content-between align-items-center flex-wrap gap-2"><div class="text-muted small">${SES.escapeHtml(SES.i18n.t('common.page.info', [total, start, end]))}</div>`;
    if (page.pages > 1) {
        html += `<nav aria-label="Page navigation"><ul class="pagination pagination-sm mb-0">`;
        html += `<li class="page-item ${page.current <= 1 ? 'disabled' : ''}"><a class="page-link" href="javascript:void(0)" onclick="loadLeads(${page.current - 1})">‹</a></li>`;
        const pageItems = (SES.pagination && typeof SES.pagination.pageRange === 'function')
            ? SES.pagination.pageRange(page.current, page.pages)
            : Array.from({ length: page.pages }, (_, idx) => idx + 1);
        pageItems.forEach(item => {
            if (item === '...') {
                html += `<li class="page-item disabled"><span class="page-link">...</span></li>`;
            } else if (item === page.current) {
                html += `<li class="page-item active" aria-current="page"><a class="page-link" href="javascript:void(0)">${item}</a></li>`;
            } else {
                html += `<li class="page-item"><a class="page-link" href="javascript:void(0)" onclick="loadLeads(${item})">${item}</a></li>`;
            }
        });
        html += `<li class="page-item ${page.current >= page.pages ? 'disabled' : ''}"><a class="page-link" href="javascript:void(0)" onclick="loadLeads(${page.current + 1})">›</a></li>`;
        html += `</ul></nav>`;
    }
    html += `</div>`;
    pager.html(html);
}

// サーバーの遷移表（LeadServiceImpl.STATUS_TRANSITIONS）と一致させる。
// 新規は終端状態（転換済・破棄）を選べず、編集は現在状態＋遷移先のみ選べる（#450）。
// 「転換済」は転換操作で顧客・商機ができた時だけ付くので、編集の選択肢には入れない（#1555）。
function leadStatusOptions(current) {
    const allowed = !current ? ['未対応', '対応中']
        : current === '未対応' ? ['未対応', '対応中', '破棄']
        : current === '対応中' ? ['対応中', '破棄']
        : [current];
    return allowed.map(st => `<option value="${st}">${SES.escapeHtml(SES.i18n.t(LEAD_STATUS_LABEL_KEYS[st] || st))}</option>`).join('');
}

function openLeadModal(lead) {
    $('#lead-form')[0].reset();
    // 編集時は id/version を引き継ぎ、保存を更新（PUT）にする。新規時は空に戻す（#232）。
    $('#lead-id').val(lead ? lead.id : '');
    $('#lead-version').val(lead && lead.version != null ? lead.version : '');
    $('#lead-modal-title').text(SES.i18n.t(lead ? 'crm.lead.modal.edit' : 'crm.lead.modal.create'));
    $('#lead-status').html(leadStatusOptions(lead ? lead.status : null));
    if (lead) { $('#lead-company').val(lead.companyName); $('#lead-contact-name').val(lead.contactName); $('#lead-email').val(lead.contactEmail); $('#lead-phone').val(lead.contactPhone); $('#lead-source').val(lead.source); $('#lead-source-cost').val(lead.sourceCost ?? ''); $('#lead-status').val(lead.status); $('#lead-owner').val(lead.ownerUserId || ''); }
    $('#lead-duplicate-warning').addClass('d-none'); bootstrap.Modal.getOrCreateInstance(document.getElementById('leadModal')).show();
}

function editLead(id) { $.get(`/api/crm/leads/${id}`, res => { if (res.code === 200) openLeadModal(res.data); }); }

function saveLead() {
    const id = $('#lead-id').val();
    const data = { companyName: $('#lead-company').val(), contactName: $('#lead-contact-name').val(), contactEmail: $('#lead-email').val(), contactPhone: $('#lead-phone').val(), source: $('#lead-source').val(), sourceCost: $('#lead-source-cost').val() ? Number($('#lead-source-cost').val()) : null, ownerUserId: $('#lead-owner').val() ? Number($('#lead-owner').val()) : null, status: $('#lead-status').val(), version: $('#lead-version').val() ? Number($('#lead-version').val()) : null };
    const save = () => $.ajax({ url: id ? `/api/crm/leads/${id}` : '/api/crm/leads', method: id ? 'PUT' : 'POST', contentType: 'application/json', data: JSON.stringify(data) }).done(res => { if (res.code === 200) { Toast.success(SES.i18n.t('crm.lead.saved')); bootstrap.Modal.getInstance(document.getElementById('leadModal')).hide(); loadLeads(); } else Toast.error(res.message); }).fail(xhr => Toast.error((xhr.responseJSON || {}).message || SES.i18n.t('crm.lead.saveFailed')));
    const checkAndSave = (res) => {
        if (res.code === 200 && (res.data || []).length) {
            $('#lead-duplicate-warning').removeClass('d-none');
            Swal.fire({ title: SES.i18n.t('crm.lead.duplicateConfirmTitle'), text: SES.i18n.t('crm.lead.duplicateConfirmText'), icon: 'warning', showCancelButton: true, confirmButtonText: SES.i18n.t('common.save'), cancelButtonText: SES.i18n.t('common.cancel') }).then(result => { if (result.isConfirmed) save(); });
        } else save();
    };
    if (id) { save(); return; }
    $.get('/api/crm/leads/duplicates', data, checkAndSave).fail(save);
}

function convertLead(id, version) {
    Swal.fire({ title: SES.i18n.t('crm.lead.convertConfirmTitle'), text: SES.i18n.t('crm.lead.convertConfirmText'), icon: 'question', showCancelButton: true, confirmButtonText: SES.i18n.t('crm.lead.convertButton'), cancelButtonText: SES.i18n.t('common.cancel') }).then(result => {
        if (!result.isConfirmed) return;
        $.ajax({ url: `/api/crm/leads/${id}/convert`, method: 'POST', contentType: 'application/json', data: JSON.stringify({ version }) }).done(res => { if (res.code === 200) { Toast.success(SES.i18n.t('crm.lead.convertedSuccess')); loadLeads(); } else Toast.error(res.message); }).fail(xhr => Toast.error((xhr.responseJSON || {}).message || SES.i18n.t('crm.lead.convertFailed')));
    });
}

// 転換済・破棄も含めて削除できる（#1594）。作った顧客・商機は残り、CRM KPI のリード件数からは外れる。
// 読み直しを待たずに、消した行をその場で一覧から外す（#1843）
function removeLeadRow(id) {
    $('#lead-table-body button[onclick^="deleteLead(' + id + ',"]').closest('tr').remove();
}

function deleteLead(id, version) {
    Swal.fire({ title: SES.i18n.t('common.deleteConfirmTitle'), text: SES.i18n.t('crm.lead.deleteText'), icon: 'warning', showCancelButton: true, confirmButtonColor: '#dc3545', confirmButtonText: SES.i18n.t('common.delete'), cancelButtonText: SES.i18n.t('common.cancel') }).then(result => {
        if (!result.isConfirmed) return;
        $.ajax({ url: `/api/crm/leads/${id}?version=${version}`, method: 'DELETE' }).done(res => { if (res.code === 200) { Toast.success(SES.i18n.t('success.delete')); removeLeadRow(id); loadLeads(leadPage); } else Toast.error(res.message); }).fail(xhr => Toast.error((xhr.responseJSON || {}).message || SES.i18n.t('error.deleteFailed')));
    });
}
