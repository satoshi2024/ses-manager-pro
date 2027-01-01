// 権限の無い操作のボタンは出さない（#1776）。サーバー側の403は別に効く。
function canWriteCustomerActivity(operation) {
    return SES.action?.can('customer.' + operation) ?? true;
}

let customerId = null;
let currentActivities = [];

$(document).ready(function() {
    const pathParts = window.location.pathname.split('/');
    customerId = pathParts[pathParts.length - 1];
    
    if (customerId && !isNaN(customerId)) {
        loadCustomerInfo();
        loadCustomerSummary();
        loadCrmContext();
        loadWorkplaces();
        loadActivities(1);
    }
});

function loadCustomerInfo() {
    $.ajax({
        url: '/api/customers/' + customerId,
        method: 'GET',
        success: function(res) {
            if (res.code === 200 && res.data) {
                const c = res.data;
                $('#header-company-name').text(c.companyName);
                $('#info-companyName').text(c.companyName);
                $('#info-address').text(c.address || '-');
                $('#info-commercialFlow').text(c.commercialFlow ? SES.i18n.e('customerCommercialFlow', c.commercialFlow) : '-');
                
                let trustIcon = '-';
                if (c.trustLevel === 'S') trustIcon = '<span class="text-warning"><i class="bi bi-star-fill me-1"></i>S</span>';
                else if (c.trustLevel === 'A') trustIcon = '<span class="text-info"><i class="bi bi-star-half me-1"></i>A</span>';
                else if (c.trustLevel === 'B') trustIcon = '<span class="text-primary fw-semibold"><i class="bi bi-star me-1"></i>B</span>';
                else if (c.trustLevel === 'C') trustIcon = '<span class="text-danger"><i class="bi bi-exclamation-triangle-fill me-1"></i>C</span>';
                $('#info-trustLevel').html(trustIcon);
                
                $('#info-contactPerson').text(c.contactPerson || '-');
                $('#info-contactPhone').text(c.contactPhone || '-');
            }
        }
    });
}

function loadCrmContext() {
    $('#contact-export').attr('href', '/api/customers/' + customerId + '/contacts/export');
    $.ajax({
        url: '/api/customers/' + customerId + '/timeline',
        method: 'GET',
        // 担当者・商機はCRM権限の欄（#1075）。権限の無い利用者（HR等）が顧客詳細を開くたびに
        // 共通のエラートーストを出さず、欄の中に表示しない理由を出す。
        sesErrorHandledByScreen: true,
        success: function(res) {
            if (res.code !== 200 || !res.data) return;
            renderContacts(res.data.contacts || []);
            renderOpportunities(res.data.opportunities || []);
            populateActivityRelations(res.data.contacts || [], res.data.opportunities || []);
            loadActivityAssignees();
        },
        error: function(xhr) {
            if (xhr && xhr.status === 403) {
                renderCrmNoPermission();
            }
        }
    });
}

function renderCrmNoPermission() {
    const message = SES.i18n.t('customer.crm.noPermission', '権限がないため表示しません');
    window._crmContacts = [];
    $('#customer-contact-table tbody').html('<tr><td colspan="5" class="text-center text-muted py-3">'
        + SES.escapeHtml(message) + '</td></tr>');
    $('#customer-opportunity-list').html('<div class="text-muted">' + SES.escapeHtml(message) + '</div>');
    $('.crm-write-controls').addClass('d-none');
}

function renderContacts(contacts) {
    window._crmContacts = contacts || [];
    const tbody = $('#customer-contact-table tbody');
    if (!contacts.length) {
        tbody.html('<tr><td colspan="5" class="text-center text-muted py-3">' + SES.i18n.t('customer.contacts.empty', '担当者情報がありません') + '</td></tr>');
        return;
    }
    tbody.html(contacts.map(c => `<tr>
        <td>${SES.escapeHtml(c.name || '-')} ${c.primaryFlag === 1 ? `<span class="badge bg-info text-dark ms-1">${SES.i18n.t('customer.contacts.primaryShort')}</span>` : ''}</td>
        <td>${SES.escapeHtml([c.department, c.position].filter(Boolean).join(' / ') || '-')}</td>
        <td class="font-monospace">${SES.escapeHtml(c.email || '-')}<br><span class="text-muted small">${SES.escapeHtml(c.phone || '')}</span></td>
        <td><span class="badge ${c.status === '有効' ? 'bg-success' : 'bg-secondary'}">${SES.escapeHtml(SES.i18n.e('customerContactStatus', c.status) || '-')}</span></td>
        <td class="text-end"><div class="d-flex flex-wrap justify-content-end align-items-center gap-1"><button class="btn btn-sm btn-outline-info" title="${SES.i18n.t('common.edit', '編集')}" aria-label="${SES.i18n.t('common.edit', '編集')}" onclick="openContactModal(${c.id})"><i class="bi bi-pencil" aria-hidden="true"></i></button>${c.status === '有効' ? `<button class="btn btn-sm btn-outline-danger" title="${SES.i18n.t('customer.contacts.retire', '担当者を退任')}" aria-label="${SES.i18n.t('customer.contacts.retire', '担当者を退任')}" onclick="retireContact(${c.id}, ${c.version || 1})"><i class="bi bi-person-dash" aria-hidden="true"></i></button>` : ''}</div></td>
    </tr>`).join(''));
}

function openContactModal(id) {
    const contacts = window._crmContacts || [];
    const c = id ? contacts.find(x => x.id === id) : null;
    $('#contact-form')[0].reset(); $('#contact-id').val(c ? c.id : ''); $('#contact-version').val(c ? c.version : '');
    $('#contact-valid-from').val(c && c.validFrom ? c.validFrom : SES.util.getLocalDateString());
    $('#contact-roles input[type="checkbox"]').prop('checked', false);
    if (c) { $('#contact-name').val(c.name || ''); $('#contact-name-kana').val(c.nameKana || ''); $('#contact-department').val(c.department || ''); $('#contact-position').val(c.position || ''); let roles = []; try { roles = JSON.parse(c.rolesJson || '[]'); } catch (_) { roles = []; } $('#contact-roles input[type="checkbox"]').each(function() { $(this).prop('checked', roles.includes(this.value)); }); $('#contact-email').val(c.email || ''); $('#contact-phone').val(c.phone || ''); $('#contact-valid-to').val(c.validTo || ''); $('#contact-primary').prop('checked', c.primaryFlag === 1); }
    bootstrap.Modal.getOrCreateInstance(document.getElementById('contactModal')).show();
}

function saveContact() {
    const id = $('#contact-id').val();
    const roles = $('#contact-roles input[type="checkbox"]:checked').map(function() { return this.value; }).get();
    // 編集時は現在の状態を送る。固定で「有効」を送ると退職扱いの担当者が有効に戻る（#1556）。
    const currentContact = id ? (window._crmContacts || []).find(x => x.id === Number(id)) : null;
    const data = { name: $('#contact-name').val(), nameKana: $('#contact-name-kana').val(), department: $('#contact-department').val(), position: $('#contact-position').val(), rolesJson: JSON.stringify(roles), email: $('#contact-email').val() || null, phone: $('#contact-phone').val() || null, primaryFlag: $('#contact-primary').prop('checked') ? 1 : 0, validFrom: $('#contact-valid-from').val(), validTo: $('#contact-valid-to').val() || null, status: currentContact ? currentContact.status : '有効', version: $('#contact-version').val() ? Number($('#contact-version').val()) : null };
    const save = () => $.ajax({ url: `/api/customers/${customerId}/contacts${id ? '/' + id : ''}`, method: id ? 'PUT' : 'POST', contentType: 'application/json', data: JSON.stringify(data) }).done(res => { if (res.code === 200) { bootstrap.Modal.getInstance(document.getElementById('contactModal')).hide(); loadCrmContext(); loadCustomerInfo(); Toast.success(SES.i18n.t('success.save')); } else Toast.error(res.message); }).fail(xhr => Toast.error((xhr.responseJSON || {}).message || SES.i18n.t('error.saveFailed')));
    $.get(`/api/customers/${customerId}/contacts/duplicates`, { email: data.email, phone: data.phone, excludeId: id || null }).done(res => {
        if (res.code === 200 && (res.data || []).length) {
            Swal.fire({ title: SES.i18n.t('customer.contacts.duplicateTitle', '重複候補があります'), text: SES.i18n.t('customer.contacts.duplicateText', '同じメールまたは電話番号の担当者が存在します。自動統合は行いません。'), icon: 'warning', showCancelButton: true, confirmButtonText: SES.i18n.t('common.save'), cancelButtonText: SES.i18n.t('common.cancel') }).then(r => { if (r.isConfirmed) save(); });
        } else save();
    }).fail(save);
}

function retireContact(id, version) {
    Swal.fire({ title: SES.i18n.t('customer.contacts.retireConfirmTitle'), text: SES.i18n.t('customer.contacts.retireConfirm'), icon: 'warning', showCancelButton: true, confirmButtonText: SES.i18n.t('customer.contacts.retire'), cancelButtonText: SES.i18n.t('common.cancel') }).then(r => { if (!r.isConfirmed) return; $.ajax({ url: `/api/customers/${customerId}/contacts/${id}/retire`, method: 'PUT', data: { version } }).done(res => { if (res.code === 200) { Toast.success(SES.i18n.t('success.update')); loadCrmContext(); loadCustomerInfo(); } else Toast.error(res.message); }).fail(xhr => Toast.error((xhr.responseJSON || {}).message || SES.i18n.t('error.saveFailed'))); });
}

function populateActivityRelations(contacts, opportunities) {
    const contactOptions = ['<option value="">-</option>'].concat((contacts || []).map(c => `<option value="${c.id}">${SES.escapeHtml(c.name || '-')}</option>`));
    const opportunityOptions = ['<option value="">-</option>'].concat((opportunities || []).map(o => `<option value="${o.id}">${SES.escapeHtml(o.title || '-')}</option>`));
    $('#act-contact').html(contactOptions.join(''));
    $('#act-opportunity').html(opportunityOptions.join(''));
}

function loadActivityAssignees() {
    $.get('/api/crm/leads/assignees', function(res) {
        if (res.code !== 200) return;
        $('#act-assignee').html(['<option value="">-</option>'].concat((res.data || []).map(u => `<option value="${u.id}">${SES.escapeHtml(u.name || '-')}</option>`)).join(''));
    });
}

function renderOpportunities(opportunities) {
    const container = $('#customer-opportunity-list');
    if (!opportunities.length) {
        container.html('<div class="text-muted">' + SES.i18n.t('customer.opportunities.empty', '関連商機がありません') + '</div>');
        return;
    }
    container.html(opportunities.map(o => `<div class="border-bottom border-secondary pb-2 mb-2">
        <div class="fw-bold text-light">${SES.escapeHtml(o.title || '-')}</div>
        <div class="small text-muted">${SES.escapeHtml(SES.i18n.e('opportunityStage', o.stage) || '-')} · ${SES.escapeHtml(o.expectedStartMonth || '-')}</div>
    </div>`).join(''));
}

function loadCustomerSummary() {
    $.ajax({
        url: '/api/customers/' + customerId + '/summary',
        method: 'GET',
        success: function(res) {
            if (res.code === 200 && res.data) {
                const s = res.data;
                $('#kpi-projectCount').text(s.projectCount || 0);
                $('#kpi-proposalCount').text(s.proposalCount || 0);
                $('#kpi-winRate').text(s.winRate != null ? (s.winRate * 100).toFixed(1) + '%' : '—');
                $('#kpi-activeContractCount').text(s.activeContractCount || 0);
            }
        }
    });
}

function loadActivities(page = 1) {
    $.ajax({
        url: '/api/customers/' + customerId + '/activities',
        method: 'GET',
        data: { current: page, size: 5 },
        success: function(res) {
            if (res.code === 200 && res.data) {
                currentActivities = res.data.records || res.data;
                renderActivities(currentActivities);
                if (res.data.total !== undefined) {
                    renderActivityPagination(res.data);
                }
            }
        }
    });
}

function renderActivities(records) {
    const container = $('#timeline-container');
    container.empty();

    if (!records || records.length === 0) {
        container.append('<div class="text-center text-muted py-4">' + SES.i18n.t('customer.activity.empty') + '</div>');
        return;
    }

    let html = '<div class="timeline position-relative ps-4 py-2" style="border-left: 2px solid #343a40;">';
    
    // Create Date object for today and reset time to compare correctly
    const todayStr = SES.util.getLocalDateString();

    records.forEach(act => {
        let icon = 'bi-list';
        if (act.activityType === '商談') icon = 'bi-people';
        else if (act.activityType === '訪問' || act.activityType === 'visit') icon = 'bi-geo-alt';
        else if (act.activityType === '電話' || act.activityType === 'phone') icon = 'bi-telephone';
        else if (act.activityType === 'メール' || act.activityType === 'email') icon = 'bi-envelope';

        let isOverdue = act.nextActionDate && act.nextActionDate <= todayStr && act.completedFlag === 0;
        let borderClass = isOverdue ? 'border-danger' : 'border-secondary';
        let bgClass = isOverdue ? 'bg-danger bg-opacity-10' : 'bg-dark';
        
        let followUpBadge = isOverdue ? `<span class="badge bg-danger ms-2"><i class="bi bi-exclamation-circle me-1"></i>${SES.i18n.t('customer.followUpNeeded')}</span>` : '';
        if (act.completedFlag === 1) {
            followUpBadge = `<span class="badge bg-success ms-2"><i class="bi bi-check-circle me-1"></i>${SES.i18n.t('customer.activity.completed')}</span>`;
        }

        let nextActionHtml = '';
        if (act.nextActionDate) {
            let color = isOverdue ? 'text-danger fw-bold' : 'text-info';
            nextActionHtml = `<div class="mt-3 small ${color}"><i class="bi bi-calendar-event me-1"></i>${SES.i18n.t('customer.activity.nextDate')}: ${act.nextActionDate}</div>`;
        }

        let completeBtn = '';
        if (!canWriteCustomerActivity('update')) {
            // 参照だけの人には完了ボタンを出さない
        } else if (isOverdue) {
            completeBtn = `<button class="btn btn-sm btn-success" onclick="completeActivity(${act.id}, ${act.version || 1})"><i class="bi bi-check-lg me-1"></i>${SES.i18n.t('customer.activity.markCompleted')}</button>`;
        } else if (act.completedFlag === 0 && act.nextActionDate) {
            completeBtn = `<button class="btn btn-sm btn-outline-success" onclick="completeActivity(${act.id}, ${act.version || 1})"><i class="bi bi-check-lg me-1"></i>${SES.i18n.t('customer.activity.markCompleted')}</button>`;
        }

        html += `
            <div class="timeline-item position-relative mb-4">
                <div class="position-absolute bg-dark border border-secondary rounded-circle d-flex align-items-center justify-content-center text-info" style="width: 32px; height: 32px; left: -41px; top: 0;">
                    <i class="bi ${icon}"></i>
                </div>
                <div class="card ${bgClass} ${borderClass} shadow-sm">
                    <div class="card-body p-3">
                        <div class="d-flex justify-content-between align-items-start mb-2">
                            <div>
                                <h6 class="mb-1 text-light">${SES.escapeHtml(act.title)} ${followUpBadge}</h6>
                                <div class="text-muted small">
                                    <i class="bi bi-calendar3 me-1"></i>${act.activityDate}
                                    <span class="ms-2 badge bg-secondary">${SES.i18n.e('customerActivityType', act.activityType)}</span>
                                </div>
                            </div>
                            <div class="d-flex flex-wrap justify-content-end align-items-center gap-1">
                                ${completeBtn}
                                ${canWriteCustomerActivity('update') ? `<button type="button" class="btn btn-outline-info text-info" title="${SES.i18n.t('common.edit', '編集')}" aria-label="${SES.i18n.t('common.edit', '編集')}" onclick="editActivity(${act.id})"><i class="bi bi-pencil" aria-hidden="true"></i></button>` : ''}
                                ${canWriteCustomerActivity('delete') ? `<button type="button" class="btn btn-outline-danger text-danger" title="${SES.i18n.t('common.delete', '削除')}" aria-label="${SES.i18n.t('common.delete', '削除')}" onclick="deleteActivity(${act.id}, ${act.version || 1})"><i class="bi bi-trash" aria-hidden="true"></i></button>` : ''}
                            </div>
                        </div>
                        <div class="text-light text-wrap" style="white-space: pre-wrap;">${SES.escapeHtml(act.content || '')}</div>
                        ${nextActionHtml}
                    </div>
                </div>
            </div>
        `;
    });
    
    html += '</div>';
    container.html(html);
}

function renderActivityPagination(pageData) {
    const paginationContainer = $('#activity-pagination');
    if (pageData.total === 0) {
        paginationContainer.empty();
        return;
    }
    
    let html = `
        <div class="text-muted small ps-2">${SES.i18n.t('common.page.totalCount', [pageData.total])}</div>
        <nav aria-label="Page navigation">
            <ul class="pagination pagination-sm mb-0 pe-2">
    `;
    
    if (pageData.current > 1) {
        html += `<li class="page-item"><a class="page-link bg-dark border-secondary text-light" href="javascript:void(0)" onclick="loadActivities(${pageData.current - 1})"><i class="bi bi-chevron-left"></i></a></li>`;
    } else {
        html += `<li class="page-item disabled"><a class="page-link bg-dark border-secondary text-muted" href="javascript:void(0)" tabindex="-1"><i class="bi bi-chevron-left"></i></a></li>`;
    }
    
    for (let i = 1; i <= pageData.pages; i++) {
        if (i === pageData.current) {
            html += `<li class="page-item active" aria-current="page"><a class="page-link bg-info border-info text-dark fw-bold" href="javascript:void(0)">${i}</a></li>`;
        } else {
            html += `<li class="page-item"><a class="page-link bg-dark border-secondary text-light" href="javascript:void(0)" onclick="loadActivities(${i})">${i}</a></li>`;
        }
    }
    
    if (pageData.current < pageData.pages) {
        html += `<li class="page-item"><a class="page-link bg-dark border-secondary text-light" href="javascript:void(0)" onclick="loadActivities(${pageData.current + 1})"><i class="bi bi-chevron-right"></i></a></li>`;
    } else {
        html += `<li class="page-item disabled"><a class="page-link bg-dark border-secondary text-light" href="javascript:void(0)"><i class="bi bi-chevron-right"></i></a></li>`;
    }
    
    html += `</ul></nav>`;
    paginationContainer.html(html);
}

function editActivity(id) {
    const act = currentActivities.find(a => a.id === id);
    if (act) {
        $('#act-id').val(act.id);
        $('#act-date').val(act.activityDate);
        $('#act-type').val(act.activityType);
        $('#act-title').val(act.title);
        $('#act-content').val(act.content || '');
        $('#act-next-date').val(act.nextActionDate || '');
        $('#act-contact').val(act.contactId || '');
        $('#act-opportunity').val(act.opportunityId || '');
        $('#act-assignee').val(act.assigneeUserId || '');
        
        bootstrap.Modal.getOrCreateInstance(document.getElementById('activityModal')).show();
    }
}

// 次回アクション日の選択範囲を活動日以降に合わせる（#522）
function syncActivityNextDateMin() {
    $('#act-next-date').attr('min', $('#act-date').val() || null);
}
$(document).on('change input', '#act-date', syncActivityNextDateMin);
$(document).on('show.bs.modal', '#activityModal', syncActivityNextDateMin);

function saveActivity() {
    if (!$('#act-date').val() || !$('#act-type').val() || !$('#act-title').val()) {
        Toast.error(SES.i18n.t('error.requiredFields'));
        return;
    }
    
    // 次回アクション日は活動日以降（#522。サーバーでも検査する）
    const nextDate = $('#act-next-date').val();
    if (nextDate && nextDate < $('#act-date').val()) {
        Toast.error(SES.i18n.t('error.salesActivity.validation.nextActionBeforeActivity', '次回アクション日は活動日以降の日付を指定してください'));
        return;
    }

    const id = $('#act-id').val();
    const data = {
        activityDate: $('#act-date').val(),
        activityType: $('#act-type').val(),
        title: $('#act-title').val(),
        content: $('#act-content').val(),
        nextActionDate: $('#act-next-date').val() || null,
        contactId: $('#act-contact').val() ? Number($('#act-contact').val()) : null,
        opportunityId: $('#act-opportunity').val() ? Number($('#act-opportunity').val()) : null,
        assigneeUserId: $('#act-assignee').val() ? Number($('#act-assignee').val()) : null,
        version: id ? ((currentActivities.find(a => a.id === Number(id)) || {}).version || 1) : null
    };

    if (id) {
        data.id = parseInt(id);
    }
    
    const url = id ? `/api/customers/${customerId}/activities/${id}` : `/api/customers/${customerId}/activities`;
    const method = id ? 'PUT' : 'POST';

    $.ajax({
        url: url,
        method: method,
        contentType: 'application/json',
        data: JSON.stringify(data),
        success: function(res) {
            if (res.code === 200) {
                Toast.success(id ? SES.i18n.t('success.updateActivity') : SES.i18n.t('success.createActivity'));
                bootstrap.Modal.getOrCreateInstance(document.getElementById('activityModal')).hide();
                loadActivities(1);
            } else {
                Toast.error(res.message || SES.i18n.t('error.saveFailed'));
            }
        },
        error: function(err) {
            console.error(err);
            // 入力エラー（400）は項目別文言をそのまま出し、通信エラーと誤表示しない（#520）
            Toast.error((err.responseJSON && err.responseJSON.message) || SES.i18n.t('error.networkError'));
        }
    });
}

function deleteActivity(id, version) {
    Swal.fire({
        title: SES.i18n.t('common.deleteConfirmTitle'),
        text: SES.i18n.t('confirm.deleteActivity'),
        icon: 'warning',
        showCancelButton: true,
        confirmButtonColor: '#dc3545',
        cancelButtonColor: '#6c757d',
        confirmButtonText: SES.i18n.t('common.delete'),
        cancelButtonText: SES.i18n.t('common.cancel')
    }).then((result) => {
        if (result.isConfirmed) {
            $.ajax({
                url: `/api/customers/${customerId}/activities/${id}?version=${version}`,
                method: 'DELETE',
                success: function(res) {
                    if (res.code === 200) {
                        Toast.success(SES.i18n.t('success.delete'));
                        loadActivities(1);
                    } else {
                        Toast.error(res.message || SES.i18n.t('error.deleteFailed'));
                    }
                }
            });
        }
    });
}

function completeActivity(id, version) {
    $.ajax({
        url: `/api/customers/${customerId}/activities/${id}/complete?version=${version}`,
        method: 'PUT',
        success: function(res) {
            if (res.code === 200) {
                Toast.success(SES.i18n.t('success.completed'));
                loadActivities(1);
            } else {
                Toast.error(res.message || SES.i18n.t('error.updateFailed'));
            }
        }
    });
}

// ---- 就業事業所・組織単位・抵触日通知（#1020） ----
let currentWorkplaces = [];

function workplaceCanWrite() {
    return !!document.getElementById('workplace-write-marker');
}

function loadWorkplaces() {
    $.ajax({
        url: '/api/customers/' + customerId + '/workplaces',
        method: 'GET',
        success: function(res) {
            if (res.code === 200) {
                currentWorkplaces = res.data || [];
                renderWorkplaces();
            } else {
                $('#workplace-list').html('<div class="text-muted">' + SES.escapeHtml(res.message || SES.i18n.t('workplace.loadFailed')) + '</div>');
            }
        },
        error: function(xhr) {
            $('#workplace-list').html('<div class="text-muted">' + SES.escapeHtml((xhr.responseJSON || {}).message || SES.i18n.t('workplace.loadFailed')) + '</div>');
        }
    });
}

function workplaceDate(value) {
    // 有効開始日の既定値（1970-01-01）は未指定として出す
    return (!value || value === '1970-01-01') ? '-' : value;
}

function workplaceStatusBadge(status) {
    const active = status === 'ACTIVE';
    return `<span class="badge ${active ? 'bg-success' : 'bg-secondary'}">${SES.i18n.t(active ? 'workplace.status.active' : 'workplace.status.inactive')}</span>`;
}

function renderWorkplaces() {
    const container = $('#workplace-list');
    if (!currentWorkplaces.length) {
        container.html('<div class="text-muted">' + SES.i18n.t('workplace.empty') + '</div>');
        return;
    }
    const canWrite = workplaceCanWrite();
    container.html(currentWorkplaces.map(w => {
        const units = (w.units || []).map(u => `<li class="d-flex flex-wrap align-items-center gap-2 py-1">
            <span class="fw-semibold">${SES.escapeHtml(u.name || '-')}</span>
            ${u.headTitle ? `<span class="text-muted small">${SES.escapeHtml(u.headTitle)}</span>` : ''}
            ${u.phone ? `<span class="text-muted small font-monospace">${SES.escapeHtml(u.phone)}</span>` : ''}
            <span class="text-muted small">${workplaceDate(u.validFrom)} - ${u.validTo || '-'}</span>
            ${workplaceStatusBadge(u.status)}
            ${canWrite ? `<button class="btn btn-sm btn-outline-info" type="button" title="${SES.i18n.t('common.edit')}" aria-label="${SES.i18n.t('common.edit')}" onclick="openWorkplaceUnitModal(${w.id}, ${u.id})"><i class="bi bi-pencil" aria-hidden="true"></i></button>
            <button class="btn btn-sm btn-outline-danger" type="button" title="${SES.i18n.t('common.delete')}" aria-label="${SES.i18n.t('common.delete')}" onclick="deleteWorkplaceUnit(${w.id}, ${u.id})"><i class="bi bi-trash" aria-hidden="true"></i></button>` : ''}
        </li>`).join('');
        const notices = (w.limitationNotices || []).map(n => `<li class="d-flex flex-wrap align-items-center gap-2 py-1">
            <span>${SES.i18n.t('workplace.notice.receivedDate')}: ${SES.escapeHtml(n.noticeReceivedDate || '-')}</span>
            <span>${SES.i18n.t('workplace.notice.periodStartDate')}: ${SES.escapeHtml(n.periodStartDate || '-')}</span>
            <span class="fw-semibold">${SES.i18n.t('workplace.notice.limitationDate')}: ${SES.escapeHtml(n.limitationDate || '-')}</span>
            ${n.extensionFlag === 1 ? `<span class="badge bg-warning text-dark">${SES.i18n.t('workplace.notice.extension')}</span>` : ''}
            ${n.noticeMethod ? `<span class="text-muted small">${SES.escapeHtml(n.noticeMethod)}</span>` : ''}
            ${n.note ? `<span class="text-muted small">${SES.escapeHtml(n.note)}</span>` : ''}
        </li>`).join('');
        return `<div class="border-bottom border-secondary pb-3 mb-3">
            <div class="d-flex flex-wrap justify-content-between align-items-start gap-2">
                <div>
                    <span class="fw-bold text-light">${SES.escapeHtml(w.name || '-')}</span> ${workplaceStatusBadge(w.status)}
                    <div class="text-muted small">${SES.escapeHtml(w.address || '-')} / ${SES.escapeHtml(w.phone || '-')} / ${workplaceDate(w.validFrom)} - ${w.validTo || '-'}</div>
                </div>
                ${canWrite ? `<div class="d-flex flex-wrap gap-1">
                    <button class="btn btn-sm btn-outline-info" type="button" onclick="openWorkplaceModal(${w.id})"><i class="bi bi-pencil me-1"></i>${SES.i18n.t('common.edit')}</button>
                    ${w.status === 'ACTIVE' ? `<button class="btn btn-sm btn-outline-warning" type="button" onclick="deactivateWorkplace(${w.id})">${SES.i18n.t('workplace.deactivate')}</button>` : ''}
                    <button class="btn btn-sm btn-outline-info" type="button" onclick="openWorkplaceUnitModal(${w.id})"><i class="bi bi-plus-lg me-1"></i>${SES.i18n.t('workplace.unit.add')}</button>
                    <button class="btn btn-sm btn-outline-info" type="button" onclick="openWorkplaceNoticeModal(${w.id})"><i class="bi bi-plus-lg me-1"></i>${SES.i18n.t('workplace.notice.add')}</button>
                    <button class="btn btn-sm btn-outline-danger" type="button" onclick="deleteWorkplace(${w.id})"><i class="bi bi-trash me-1"></i>${SES.i18n.t('common.delete')}</button>
                </div>` : ''}
            </div>
            <div class="mt-2"><span class="text-muted small fw-semibold">${SES.i18n.t('workplace.units')}</span>
                ${units ? `<ul class="list-unstyled mb-0 ms-2">${units}</ul>` : `<div class="text-muted small ms-2">${SES.i18n.t('workplace.unit.empty')}</div>`}
            </div>
            <div class="mt-2"><span class="text-muted small fw-semibold">${SES.i18n.t('workplace.notices')}</span>
                ${notices ? `<ul class="list-unstyled mb-0 ms-2">${notices}</ul>` : `<div class="text-muted small ms-2">${SES.i18n.t('workplace.notice.empty')}</div>`}
            </div>
        </div>`;
    }).join(''));
}

function openWorkplaceModal(id) {
    const w = id ? currentWorkplaces.find(x => x.id === id) : null;
    // #1237: 追加のときは題も「事業所を追加」にする（静的な題は編集固定だった）。
    $('#workplaceModalTitle').text(SES.i18n.t(w ? 'workplace.edit' : 'workplace.add'));
    $('#workplace-form')[0].reset();
    $('#workplace-id').val(w ? w.id : '');
    $('#workplace-version').val(w ? w.version : '');
    if (w) {
        $('#workplace-name').val(w.name || '');
        $('#workplace-address').val(w.address || '');
        $('#workplace-phone').val(w.phone || '');
        $('#workplace-valid-from').val(w.validFrom && w.validFrom !== '1970-01-01' ? w.validFrom : '');
        $('#workplace-valid-to').val(w.validTo || '');
        $('#workplace-status').val(w.status || 'ACTIVE');
    }
    bootstrap.Modal.getOrCreateInstance(document.getElementById('workplaceModal')).show();
}

function saveWorkplace() {
    const id = $('#workplace-id').val();
    const data = {
        name: $('#workplace-name').val(),
        address: $('#workplace-address').val() || null,
        phone: $('#workplace-phone').val() || null,
        validFrom: $('#workplace-valid-from').val() || null,
        validTo: $('#workplace-valid-to').val() || null,
        status: $('#workplace-status').val(),
        version: $('#workplace-version').val() ? Number($('#workplace-version').val()) : null
    };
    SES.once('customer-detail.saveWorkplace', () => $.ajax({
        url: `/api/customers/${customerId}/workplaces${id ? '/' + id : ''}`,
        method: id ? 'PUT' : 'POST',
        contentType: 'application/json',
        data: JSON.stringify(data)
    }).done(res => {
        if (res.code === 200) {
            bootstrap.Modal.getInstance(document.getElementById('workplaceModal')).hide();
            loadWorkplaces();
            Toast.success(SES.i18n.t('success.save'));
        } else Toast.error(res.message || SES.i18n.t('error.saveFailed'));
    }).fail(xhr => Toast.error((xhr.responseJSON || {}).message || SES.i18n.t('error.saveFailed'))));
}

function deactivateWorkplace(id) {
    const w = currentWorkplaces.find(x => x.id === id);
    if (!w) return;
    Swal.fire({
        title: SES.i18n.t('workplace.deactivateConfirmTitle'),
        text: SES.i18n.t('workplace.deactivateConfirm'),
        icon: 'warning',
        showCancelButton: true,
        confirmButtonText: SES.i18n.t('workplace.deactivate'),
        cancelButtonText: SES.i18n.t('common.cancel')
    }).then(r => {
        if (!r.isConfirmed) return;
        const data = {
            name: w.name, address: w.address || null, phone: w.phone || null,
            validFrom: w.validFrom || null, validTo: w.validTo || null,
            status: 'INACTIVE', version: w.version
        };
        $.ajax({
            url: `/api/customers/${customerId}/workplaces/${id}`,
            method: 'PUT', contentType: 'application/json', data: JSON.stringify(data)
        }).done(res => {
            if (res.code === 200) { Toast.success(SES.i18n.t('success.save')); loadWorkplaces(); }
            else Toast.error(res.message || SES.i18n.t('error.saveFailed'));
        }).fail(xhr => Toast.error((xhr.responseJSON || {}).message || SES.i18n.t('error.saveFailed')));
    });
}

function deleteWorkplace(id) {
    const w = currentWorkplaces.find(x => x.id === id);
    if (!w) return;
    confirmWorkplaceDelete('workplace.deleteConfirmTitle', w,
        `/api/customers/${customerId}/workplaces/${id}`);
}

function deleteWorkplaceUnit(workplaceId, unitId) {
    const w = currentWorkplaces.find(x => x.id === workplaceId);
    const u = w ? (w.units || []).find(x => x.id === unitId) : null;
    if (!u) return;
    confirmWorkplaceDelete('workplace.unit.deleteConfirmTitle', u,
        `/api/customers/${customerId}/workplaces/${workplaceId}/units/${unitId}`);
}

// 使用中で消せない場合（409）は、サーバーが返す理由をそのまま出す。
function confirmWorkplaceDelete(titleKey, target, url) {
    Swal.fire({
        title: SES.i18n.t(titleKey),
        text: target.name + '\n' + SES.i18n.t('workplace.deleteConfirm'),
        icon: 'warning',
        showCancelButton: true,
        confirmButtonColor: '#dc3545',
        confirmButtonText: SES.i18n.t('common.btn.delete'),
        cancelButtonText: SES.i18n.t('common.cancel')
    }).then(r => {
        if (!r.isConfirmed) return;
        $.ajax({ url: url + '?version=' + encodeURIComponent(target.version), method: 'DELETE' })
            .done(res => {
                if (res.code === 200) Toast.success(SES.i18n.t('success.delete'));
                else Toast.error(res.message || SES.i18n.t('error.deleteFailed'));
                loadWorkplaces();
            })
            .fail(xhr => {
                Toast.error((xhr.responseJSON || {}).message || SES.i18n.t('error.deleteFailed'));
                loadWorkplaces();
            });
    });
}

function openWorkplaceUnitModal(workplaceId, unitId) {
    const w = currentWorkplaces.find(x => x.id === workplaceId);
    const u = (unitId && w) ? (w.units || []).find(x => x.id === unitId) : null;
    $('#workplaceUnitModalTitle').text(SES.i18n.t(u ? 'workplace.unit.edit' : 'workplace.unit.add'));
    $('#workplace-unit-form')[0].reset();
    $('#workplace-unit-workplace-id').val(workplaceId);
    $('#workplace-unit-id').val(u ? u.id : '');
    $('#workplace-unit-version').val(u ? u.version : '');
    if (u) {
        $('#workplace-unit-name').val(u.name || '');
        $('#workplace-unit-head-title').val(u.headTitle || '');
        $('#workplace-unit-phone').val(u.phone || '');
        $('#workplace-unit-valid-from').val(u.validFrom && u.validFrom !== '1970-01-01' ? u.validFrom : '');
        $('#workplace-unit-valid-to').val(u.validTo || '');
        $('#workplace-unit-status').val(u.status || 'ACTIVE');
    }
    bootstrap.Modal.getOrCreateInstance(document.getElementById('workplaceUnitModal')).show();
}

function saveWorkplaceUnit() {
    const workplaceId = $('#workplace-unit-workplace-id').val();
    const id = $('#workplace-unit-id').val();
    const data = {
        name: $('#workplace-unit-name').val(),
        headTitle: $('#workplace-unit-head-title').val() || null,
        phone: $('#workplace-unit-phone').val() || null,
        validFrom: $('#workplace-unit-valid-from').val() || null,
        validTo: $('#workplace-unit-valid-to').val() || null,
        status: $('#workplace-unit-status').val(),
        version: $('#workplace-unit-version').val() ? Number($('#workplace-unit-version').val()) : null
    };
    SES.once('customer-detail.saveWorkplaceUnit', () => $.ajax({
        url: `/api/customers/${customerId}/workplaces/${workplaceId}/units${id ? '/' + id : ''}`,
        method: id ? 'PUT' : 'POST',
        contentType: 'application/json',
        data: JSON.stringify(data)
    }).done(res => {
        if (res.code === 200) {
            bootstrap.Modal.getInstance(document.getElementById('workplaceUnitModal')).hide();
            loadWorkplaces();
            Toast.success(SES.i18n.t('success.save'));
        } else Toast.error(res.message || SES.i18n.t('error.saveFailed'));
    }).fail(xhr => Toast.error((xhr.responseJSON || {}).message || SES.i18n.t('error.saveFailed'))));
}

function openWorkplaceNoticeModal(workplaceId) {
    $('#workplace-notice-form')[0].reset();
    $('#workplace-notice-workplace-id').val(workplaceId);
    $('#workplace-notice-received-date').val(SES.util.getLocalDateString());
    bootstrap.Modal.getOrCreateInstance(document.getElementById('workplaceNoticeModal')).show();
}

function saveWorkplaceNotice() {
    const workplaceId = $('#workplace-notice-workplace-id').val();
    const data = {
        noticeReceivedDate: $('#workplace-notice-received-date').val() || null,
        periodStartDate: $('#workplace-notice-period-start-date').val() || null,
        limitationDate: $('#workplace-notice-limitation-date').val() || null,
        extensionFlag: $('#workplace-notice-extension').prop('checked') ? 1 : 0,
        noticeMethod: $('#workplace-notice-method').val() || null,
        note: $('#workplace-notice-note').val() || null
    };
    SES.once('customer-detail.saveWorkplaceNotice', () => $.ajax({
        url: `/api/customers/${customerId}/workplaces/${workplaceId}/limitation-notices`,
        method: 'POST',
        contentType: 'application/json',
        data: JSON.stringify(data)
    }).done(res => {
        if (res.code === 200) {
            bootstrap.Modal.getInstance(document.getElementById('workplaceNoticeModal')).hide();
            loadWorkplaces();
            Toast.success(SES.i18n.t('success.save'));
        } else Toast.error(res.message || SES.i18n.t('error.saveFailed'));
    }).fail(xhr => Toast.error((xhr.responseJSON || {}).message || SES.i18n.t('error.saveFailed'))));
}
