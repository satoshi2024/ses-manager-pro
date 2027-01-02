// 注文管理（order-acceptance-workflow / A1）
// サーバの状態機械 SalesOrderServiceImpl.ALLOWED_STATUS_TRANSITIONS のミラー。変更時は両方追随する。
const SALES_ORDER_TRANSITIONS = {
    '下書き': ['受領確認', '取消'],
    '受領確認': ['注文請提出', '取消'],
    '注文請提出': ['契約化', '取消'],
    '契約化': ['完了'],
    '完了': [],
    '取消': []
};

// 編集開始時に取得した版（#1691）。保存時に送り、開いた後に他の人が保存していたら409になる。
let editingSalesOrderVersion = null;

function showSalesOrderError(error, fallback) {
    console.error(fallback, error);
    // double toast is prevented since SES.api already toasts
}

document.addEventListener('DOMContentLoaded', () => {
    loadSalesOrders(SES.listState.page());
    document.getElementById('btnSearchSalesOrder').addEventListener('click', () => { SES.listState.sync(1); loadSalesOrders(1); });
    document.getElementById('btnNewSalesOrder').addEventListener('click', () => openSalesOrderModal());
    document.getElementById('btnSaveSalesOrder').addEventListener('click', () => saveSalesOrder().catch(error => showSalesOrderError(error, SES.i18n.t('salesOrder.msg.saveFailed'))));
    document.getElementById('btnAddLine').addEventListener('click', addLineRow);
    document.getElementById('salesOrderForm').customerId.addEventListener('change', onCustomerChanged);
    document.getElementById('salesOrderForm').customerPoNo.addEventListener('blur', async () => {
        const form = document.getElementById('salesOrderForm');
        const customerId = form.customerId.value;
        const poNo = form.customerPoNo.value;
        const orderId = form.id.value;
        if (customerId && poNo) {
            const url = `/api/sales-orders/po-duplicate?customerId=${customerId}&customerPoNo=${encodeURIComponent(poNo)}` + (orderId ? `&excludeOrderId=${orderId}` : '');
            try {
                const res = await SES.api.get(url);
                const warn = document.getElementById('poWarningText');
                if (res && res.duplicate) {
                warn.textContent = SES.i18n.t('salesOrder.po.duplicateWarning', '同じPO番号の注文が既にあります');
                warn.style.display = 'block';
                } else {
                warn.style.display = 'none';
                }
            } catch (error) {
                showSalesOrderError(error, SES.i18n.t('salesOrder.msg.duplicateCheckFailed'));
            }
        }
    });

    // 見積からの導線（?quotationId=ID）
    const params = new URLSearchParams(location.search);
    const quotationId = params.get('quotationId');
    if (quotationId) {
        presetFromQuotation(quotationId);
    }

    // 文書台帳の業務リンクからの導線（?openId=ID。#312）
    const openId = params.get('openId');
    if (openId && /^\d+$/.test(openId)) {
        openSalesOrderDetail(openId, true);
    }
});

function loadSelect(url, sel, valueField, labelFn, selected) {
    return SES.api.get(url).then(records => {
        const list = records.records || records || [];
        sel.innerHTML = '<option value=""></option>';
        list.forEach(r => {
            const opt = document.createElement('option');
            opt.value = r[valueField];
            opt.textContent = labelFn(r);
            if (selected && String(selected) === String(r[valueField])) opt.selected = true;
            sel.appendChild(opt);
        });
    }).catch(error => {
        showSalesOrderError(error, SES.i18n.t('salesOrder.msg.optionsFetchFailed'));
        sel.innerHTML = '<option value="">' + SES.escapeHtml(SES.i18n.t('salesOrder.msg.loadFailed')) + '</option>';
    });
}

async function onCustomerChanged(selectedContactId) {
    const customerId = document.getElementById('salesOrderForm').customerId.value;
    const projectSelects = document.querySelectorAll('#lineTable select[name="projectId"]');
    const promises = [];
    projectSelects.forEach(sel => {
        if (customerId) {
            promises.push(loadSelect(`/api/projects/options?customerId=${customerId}`, sel, 'id', r => r.name, sel.dataset.selectedProject));
        } else {
            sel.innerHTML = '<option value=""></option>';
        }
    });
    const contactSelect = document.getElementById('salesOrderForm').contactId;
    if (customerId) {
        promises.push(loadSelect(`/api/customers/${customerId}/contacts`, contactSelect, 'id', r => r.name, selectedContactId || contactSelect.value));
    } else {
        contactSelect.innerHTML = '<option value=""></option>';
    }
    await Promise.all(promises);
}

function addLineRow(line) {
    line = line || {};
    const tbody = document.querySelector('#lineTable tbody');
    const rowNo = tbody.children.length + 1;
    const label = key => SES.escapeHtml(`${SES.i18n.t(key, key)} ${rowNo}`);
    const tr = document.createElement('tr');
    tr.innerHTML = `
        <td>
            <input type="hidden" name="lineId" value="${line.id || ''}">
            <select class="form-select form-select-sm" name="engineerId" aria-label="${label('salesOrder.modal.line.engineer')}" required></select>
        </td>
        <td><select class="form-select form-select-sm" name="projectId" aria-label="${label('salesOrder.modal.line.project')}" data-selected-project="${line.projectId || ''}"></select></td>
        <td><input type="number" class="form-control form-control-sm" name="unitPrice" aria-label="${label('salesOrder.modal.line.unitPrice')}" value="${line.unitPrice || ''}" required></td>
        <td><input type="number" step="0.1" class="form-control form-control-sm" name="settlementMin" aria-label="${label('salesOrder.modal.line.settlementMin')}" value="${line.settlementMin || ''}"></td>
        <td><input type="number" step="0.1" class="form-control form-control-sm" name="settlementMax" aria-label="${label('salesOrder.modal.line.settlementMax')}" value="${line.settlementMax || ''}"></td>
        <td><input type="number" step="1" min="1" class="form-control form-control-sm" name="overUnitPrice" aria-label="${label('salesOrder.modal.line.overUnitPrice')}" value="${line.overUnitPrice || ''}"></td>
        <td><input type="number" step="1" min="1" class="form-control form-control-sm" name="underUnitPrice" aria-label="${label('salesOrder.modal.line.underUnitPrice')}" value="${line.underUnitPrice || ''}"></td>
        <td><input type="text" class="form-control form-control-sm" name="workDescription" aria-label="${label('salesOrder.modal.line.workDescription')}" maxlength="500" value="${SES.escapeHtml(line.workDescription || '')}"></td>
        <td><input type="date" class="form-control form-control-sm" name="periodFrom" aria-label="${label('salesOrder.modal.line.periodFrom')}" value="${line.periodFrom || ''}"></td>
        <td><input type="date" class="form-control form-control-sm" name="periodTo" aria-label="${label('salesOrder.modal.line.periodTo')}" value="${line.periodTo || ''}"></td>
        <td><input type="text" class="form-control form-control-sm" name="remarks" aria-label="${label('salesOrder.modal.line.remarks')}" value="${SES.escapeHtml(line.remarks || '')}"></td>
        <td><button type="button" class="btn btn-sm btn-outline-danger btn-remove-line" aria-label="${SES.escapeHtml(SES.i18n.t('common.btn.delete', '削除'))} ${rowNo}">×</button></td>
    `;
    tbody.appendChild(tr);
    tr.querySelector('.btn-remove-line').addEventListener('click', () => tr.remove());
    loadSelect('/api/engineers/options', tr.querySelector('select[name="engineerId"]'), 'id', r => r.name, line.engineerId);
    const customerId = document.getElementById('salesOrderForm').customerId.value;
    if (customerId) {
        loadSelect(`/api/projects/options?customerId=${customerId}`, tr.querySelector('select[name="projectId"]'), 'id', r => r.name, line.projectId);
    }
}

async function presetFromQuotation(quotationId) {
    editingSalesOrderVersion = null;
    try {
        const quotation = await SES.api.get(`/api/quotations/${quotationId}`);
        const form = document.getElementById('salesOrderForm');
        form.reset();
        document.querySelector('#lineTable tbody').innerHTML = '';
        form.quotationId.value = quotationId;
        form.customerId.value = quotation.customerId;
        form.orderDate.value = SES.util.getLocalDateString();
        form.startDate.value = quotation.workPeriodFrom || quotation.validUntil || '';
        form.endDate.value = quotation.workPeriodTo || '';
        form.workLocation.value = quotation.workLocation || '';
        form.contractType.value = quotation.contractType || '';
        form.settlementUnitMinutes.value = quotation.settlementUnitMinutes != null ? quotation.settlementUnitMinutes : '';
        form.settlementMethod.value = quotation.settlementMethod || '上下割';
        form.paymentTerms.value = quotation.paymentTerms || '';
        // 顧客選択の連動を再実行してから明細を埋める
        await loadSelect('/api/customers/options', form.customerId, 'id', r => r.name, quotation.customerId);
        await loadSelect('/api/autocomplete/legal-entities', form.legalEntityId, 'id', r => r.name);
          await onCustomerChanged(quotation.contactId);
          if (quotation.lines && quotation.lines.length > 0) {
            quotation.lines.forEach(l => addLineRow({
                engineerId: l.engineerId,
                projectId: quotation.projectId,
                unitPrice: l.unitPrice,
                settlementMin: l.settlementMin,
                settlementMax: l.settlementMax,
                overUnitPrice: l.overUnitPrice,
                underUnitPrice: l.underUnitPrice,
                workDescription: l.workDescription,
                periodFrom: quotation.workPeriodFrom,
                periodTo: quotation.workPeriodTo
            }));
          } else {
            addLineRow({
              engineerId: quotation.engineerId,
              projectId: quotation.projectId,
              unitPrice: quotation.unitPrice,
              settlementMin: quotation.settlementHoursMin,
              settlementMax: quotation.settlementHoursMax,
              workDescription: quotation.title,
              periodFrom: quotation.workPeriodFrom,
              periodTo: quotation.workPeriodTo
            });
          }
        const modal = bootstrap.Modal.getOrCreateInstance(document.getElementById('salesOrderModal'));
        modal.show();
    } catch (e) {
        showSalesOrderError(e, SES.i18n.t('salesOrder.msg.quotationFetchFailed'));
    }
}

async function openSalesOrderModal(id) {
    editingSalesOrderVersion = null;
    const form = document.getElementById('salesOrderForm');
    form.reset();
    document.getElementById('poWarningText').style.display = 'none';
    document.querySelector('#lineTable tbody').innerHTML = '';
    const title = document.querySelector('#salesOrderModal .modal-title');
    if (id) {
        title.textContent = SES.i18n.t('salesOrder.edit.title', '注文編集');
        try {
            const detail = await SES.api.get(`/api/sales-orders/${id}`);
            editingSalesOrderVersion = detail.version != null ? detail.version : null;
            form.id.value = detail.id;
            form.customerId.value = detail.customerId;
            form.contactId.value = detail.contactId || '';
            form.quotationId.value = detail.quotationId || '';
            form.legalEntityId.value = detail.legalEntityId || '';
            form.customerPoNo.value = detail.customerPoNo || '';
            form.orderDate.value = detail.orderDate || '';
            form.startDate.value = detail.startDate || '';
            form.endDate.value = detail.endDate || '';
            form.paymentTerms.value = detail.paymentTermsSnapshot || '';
            form.customerPoDate.value = detail.customerPoDate || '';
            form.acknowledgedDate.value = detail.acknowledgedDate || '';
            form.workLocation.value = detail.workLocation || '';
            form.contractType.value = detail.contractType || '';
            form.settlementUnitMinutes.value = detail.settlementUnitMinutes != null ? detail.settlementUnitMinutes : '';
            form.settlementMethod.value = detail.settlementMethod || '上下割';
            await loadSelect('/api/customers/options', form.customerId, 'id', r => r.name, detail.customerId);
            await loadSelect('/api/autocomplete/legal-entities', form.legalEntityId, 'id', r => r.name, detail.legalEntityId);
            (detail.lines || []).forEach(l => addLineRow(l));
            await onCustomerChanged(detail.contactId);
        } catch(error) {
            showSalesOrderError(error, SES.i18n.t('salesOrder.msg.detailFetchFailed'));
        }
    } else {
        title.textContent = SES.i18n.t('salesOrder.btn.new', '注文作成');
        await loadSelect('/api/customers/options', form.customerId, 'id', r => r.name);
        await loadSelect('/api/autocomplete/legal-entities', form.legalEntityId, 'id', r => r.name);
        addLineRow();
    }
    bootstrap.Modal.getOrCreateInstance(document.getElementById('salesOrderModal')).show();
}

async function saveSalesOrder() {
    const form = document.getElementById('salesOrderForm');
    const lines = [];
    document.querySelectorAll('#lineTable tbody tr').forEach(tr => {
        lines.push({
            id: tr.querySelector('input[name="lineId"]').value || null,
            engineerId: tr.querySelector('select[name="engineerId"]').value,
            projectId: tr.querySelector('select[name="projectId"]').value || null,
            unitPrice: tr.querySelector('input[name="unitPrice"]').value,
            settlementMin: tr.querySelector('input[name="settlementMin"]').value || null,
            settlementMax: tr.querySelector('input[name="settlementMax"]').value || null,
            overUnitPrice: tr.querySelector('input[name="overUnitPrice"]').value || null,
            underUnitPrice: tr.querySelector('input[name="underUnitPrice"]').value || null,
            workDescription: tr.querySelector('input[name="workDescription"]').value || null,
            periodFrom: tr.querySelector('input[name="periodFrom"]').value || null,
            periodTo: tr.querySelector('input[name="periodTo"]').value || null,
            remarks: tr.querySelector('input[name="remarks"]').value || null
        });
    });
    const payload = {
        customerId: form.customerId.value,
        contactId: form.contactId.value || null,
        quotationId: form.quotationId.value || null,
        legalEntityId: form.legalEntityId.value || null,
        customerPoNo: form.customerPoNo.value || null,
        orderDate: form.orderDate.value,
        startDate: form.startDate.value || null,
        endDate: form.endDate.value || null,
        paymentTerms: form.paymentTerms.value || null,
        customerPoDate: form.customerPoDate.value || null,
        acknowledgedDate: form.acknowledgedDate.value || null,
        workLocation: form.workLocation.value || null,
        contractType: form.contractType.value || null,
        settlementUnitMinutes: form.settlementUnitMinutes.value === '' ? null : parseInt(form.settlementUnitMinutes.value, 10),
        settlementMethod: form.settlementMethod.value || '上下割',
        version: editingSalesOrderVersion,
        lines: lines
    };
    const id = form.id.value;
    let result;
    if (id) {
        result = await SES.api.put(`/api/sales-orders/${id}`, payload);
    } else {
        result = await SES.api.post('/api/sales-orders', payload);
    }
    if (result && result.poWarning) {
        const warn = document.getElementById('poWarningText');
        warn.textContent = SES.i18n.t('salesOrder.po.duplicateWarning', '同じPO番号の注文が既にあります');
        warn.style.display = 'block';
        // 警告は表示するが保存自体は成功（R2.4: PO重複は拒否しない）
    } else {
        const warn = document.getElementById('poWarningText');
        warn.style.display = 'none';
    }
    bootstrap.Modal.getInstance(document.getElementById('salesOrderModal')).hide();
    SES.toast.success(SES.i18n.t('common.saved', '保存しました'));
    loadSalesOrders(1);
}

function loadSalesOrders(page) {
    const keyword = document.getElementById('salesOrderKeyword').value;
    const status = document.getElementById('salesOrderStatusFilter').value;
    const dateFrom = document.getElementById('salesOrderDateFrom').value;
    const dateTo = document.getElementById('salesOrderDateTo').value;
    const params = { current: page, size: 20 };
    if (keyword) params.keyword = keyword;
    if (status) params.status = status;
    if (dateFrom) params.dateFrom = dateFrom;
    if (dateTo) params.dateTo = dateTo;
    SES.api.get('/api/sales-orders', params).then(data => {
        const tbody = document.querySelector('#salesOrderTable tbody');
        tbody.innerHTML = '';
        (data.records || []).forEach(r => {
            const tr = document.createElement('tr');
            tr.innerHTML = `
                <td class="text-nowrap font-monospace small">${SES.escapeHtml(r.orderNo || '')}</td>
                <td class="text-nowrap font-monospace small">${SES.escapeHtml(r.customerPoNo || '')}</td>
                <td class="name-cell">${SES.escapeHtml(r.customerName || '')}</td>
                <td class="text-nowrap">${SES.escapeHtml(r.orderDate || '')}</td>
                <td class="text-nowrap">${SES.escapeHtml((r.startDate || '') + ' 〜 ' + (r.endDate || ''))}</td>
                <td class="text-end text-nowrap">${r.totalAmountSnapshot ? Number(r.totalAmountSnapshot).toLocaleString() : '-'}</td>
                <td class="text-nowrap">${statusBadge(r.status)}</td>
                <td class="text-end text-nowrap">
                    <button type="button" class="btn btn-sm btn-outline-secondary text-nowrap btn-open-detail" data-id="${r.id}">${SES.escapeHtml(SES.i18n.t('common.detail', '詳細'))}</button>
                </td>
            `;
            tr.querySelector('.btn-open-detail').addEventListener('click', () => openSalesOrderDetail(r.id));
            tbody.appendChild(tr);
        });
        if (!(data.records || []).length) tbody.innerHTML = SES.emptyRowHtml(8);
        renderSalesOrderPagination(data, 'loadSalesOrders');
    }).catch(error => showSalesOrderError(error, SES.i18n.t('salesOrder.msg.listFetchFailed')));
}

function renderSalesOrderPagination(pageData, loadFuncName) {
    const paginationContainer = $('.card-footer');
    if (!pageData.total) {
        paginationContainer.html('<div class="text-muted small ps-2">' + SES.i18n.t('common.page.totalZero', 'データがありません') + '</div>');
        return;
    }
    const start = (pageData.current - 1) * pageData.size + 1;
    const end = Math.min(pageData.current * pageData.size, pageData.total);
    let html = `<div class="text-muted small ps-2">${SES.i18n.t('common.page.info', [pageData.total, start, end])}</div>
        <nav aria-label="Page navigation"><ul class="pagination pagination-sm mb-0 pe-2">`;
    if (pageData.current > 1) {
        html += `<li class="page-item"><a class="page-link" aria-label="${SES.i18n.t('common.page.prev', '前へ')}" href="javascript:void(0)" onclick="${loadFuncName}(${pageData.current - 1})"><i class="bi bi-chevron-left" aria-hidden="true"></i></a></li>`;
    } else {
        html += `<li class="page-item disabled"><a class="page-link" aria-label="${SES.i18n.t('common.page.prev', '前へ')}" href="javascript:void(0)" tabindex="-1" aria-disabled="true"><i class="bi bi-chevron-left" aria-hidden="true"></i></a></li>`;
    }
    for (let i = 1; i <= pageData.pages; i++) {
        if (i === pageData.current) {
            html += `<li class="page-item active" aria-current="page"><a class="page-link fw-bold" href="javascript:void(0)">${i}</a></li>`;
        } else if (i <= 3 || i >= pageData.pages - 2 || Math.abs(i - pageData.current) <= 1) {
            html += `<li class="page-item"><a class="page-link" href="javascript:void(0)" onclick="${loadFuncName}(${i})">${i}</a></li>`;
        } else if (i === 4 && pageData.current > 5) {
            html += `<li class="page-item disabled"><span class="page-link">…</span></li>`;
        } else if (i === pageData.pages - 3 && pageData.current < pageData.pages - 4) {
            // 末尾側の省略（#244。見積管理のrenderPaginationと同じ分岐）
            html += `<li class="page-item disabled"><span class="page-link">…</span></li>`;
        }
    }
    if (pageData.current < pageData.pages) {
        html += `<li class="page-item"><a class="page-link" aria-label="${SES.i18n.t('common.page.next', '次へ')}" href="javascript:void(0)" onclick="${loadFuncName}(${pageData.current + 1})"><i class="bi bi-chevron-right" aria-hidden="true"></i></a></li>`;
    } else {
        html += `<li class="page-item disabled"><a class="page-link" aria-label="${SES.i18n.t('common.page.next', '次へ')}" href="javascript:void(0)" tabindex="-1" aria-disabled="true"><i class="bi bi-chevron-right" aria-hidden="true"></i></a></li>`;
    }
    html += '</ul></nav>';
    paginationContainer.html(html);
}

function statusBadge(status) {
    const statusMap = {
        '完了': { cls: 'status-success', label: SES.i18n.t('salesOrder.status.完了', '完了') },
        '受領確認': { cls: 'status-info', label: SES.i18n.t('salesOrder.status.受領確認', '受領確認') },
        '注文請提出': { cls: 'status-primary', label: SES.i18n.t('salesOrder.status.注文請提出', '注文請提出') },
        '契約化': { cls: 'status-warning', label: SES.i18n.t('salesOrder.status.契約化', '契約化') },
        '取消': { cls: 'status-danger', label: SES.i18n.t('salesOrder.status.取消', '取消') },
        '下書き': { cls: 'status-secondary', label: SES.i18n.t('salesOrder.status.下書き', '下書き') }
    };
    const meta = statusMap[status] || { cls: 'status-secondary', label: status || '-' };
    return `<span class="status-badge ${meta.cls} text-nowrap">${SES.escapeHtml(meta.label)}</span>`;
}

function openSalesOrderDetail(id, fromLink) {
    const body = document.getElementById('salesOrderDetailBody');
    body.innerHTML = '<div class="text-muted">' + SES.i18n.t('common.loading', '読み込み中...') + '</div>';
    const detailModalElement = document.getElementById('salesOrderDetailModal');
    // 開く動きの途中の hide() は無視されるため、開き終わりを待ってから閉じる。
    const opened = fromLink
        ? new Promise(resolve => detailModalElement.addEventListener('shown.bs.modal', resolve, { once: true })) : null;
    bootstrap.Modal.getOrCreateInstance(detailModalElement).show();
    SES.api.get(`/api/sales-orders/${id}`).then(d => {
        let html = `
            <div class="row g-2 mb-2">
                <div class="col-md-3"><strong>${SES.i18n.t('salesOrder.table.no', '注文番号')}:</strong> ${SES.escapeHtml(d.orderNo || '')}</div>
                <div class="col-md-3"><strong>PO:</strong> ${SES.escapeHtml(d.customerPoNo || '')}</div>
                <div class="col-md-3"><strong>${SES.i18n.t('salesOrder.table.customer', '顧客')}:</strong> ${SES.escapeHtml(d.customerName || '')}</div>
                <div class="col-md-3"><strong>${SES.i18n.t('salesOrder.table.status', '状態')}:</strong> ${statusBadge(d.status)}</div>
                <div class="col-md-3"><strong>${SES.i18n.t('salesOrder.modal.orderDate', '注文日')}:</strong> ${SES.escapeHtml(d.orderDate || '')}</div>
                <div class="col-md-3"><strong>${SES.i18n.t('salesOrder.modal.paymentTerms', '支払条件')}:</strong> ${SES.escapeHtml(d.paymentTermsSnapshot || '-')}</div>
                <div class="col-md-3"><strong>${SES.i18n.t('salesOrder.modal.quotation', '生成元見積')}:</strong> ${SES.escapeHtml(d.quotationNo || '-')}</div>
                <div class="col-md-3"><strong>${SES.i18n.t('salesOrder.table.amount', '金額')}:</strong> ${d.totalAmountSnapshot ? Number(d.totalAmountSnapshot).toLocaleString() : '-'}</div>
                <div class="col-md-3"><strong>${SES.i18n.t('salesOrder.modal.customerPoDate', '顧客注文書日')}:</strong> ${SES.escapeHtml(d.customerPoDate || '-')}</div>
                <div class="col-md-3"><strong>${SES.i18n.t('salesOrder.modal.acknowledgedDate', '請書日')}:</strong> ${SES.escapeHtml(d.acknowledgedDate || '-')}</div>
                <div class="col-md-3"><strong>${SES.i18n.t('salesOrder.modal.workLocation', '作業場所')}:</strong> ${SES.escapeHtml(d.workLocation || '-')}</div>
                <div class="col-md-3"><strong>${SES.i18n.t('salesOrder.modal.contractType', '契約形態')}:</strong> ${SES.escapeHtml(d.contractType || '-')}</div>
                <div class="col-md-3"><strong>${SES.i18n.t('salesOrder.modal.settlementUnitMinutes', '精算単位（分）')}:</strong> ${d.settlementUnitMinutes != null ? d.settlementUnitMinutes : '-'}</div>
                <div class="col-md-3"><strong>${SES.i18n.t('salesOrder.modal.settlementMethod', '精算方式')}:</strong> ${SES.escapeHtml(d.settlementMethod || '-')}</div>
            </div>
            <h6>${SES.i18n.t('salesOrder.modal.lines', '注文明細')}</h6>
            <div class="table-responsive">
            <table class="table table-sm table-bordered">
                <thead><tr><th>#</th><th>${SES.i18n.t('salesOrder.modal.line.engineer', '要員')}</th><th>${SES.i18n.t('salesOrder.modal.line.project', '案件')}</th><th>${SES.i18n.t('salesOrder.modal.line.workDescription', '作業内容')}</th><th>${SES.i18n.t('salesOrder.table.period', '期間')}</th><th>${SES.i18n.t('salesOrder.modal.line.unitPrice', '単価')}</th><th>${SES.i18n.t('salesOrder.modal.line.settlement', '精算条件')}</th><th>${SES.i18n.t('salesOrder.table.amount', '金額')}</th><th>${SES.i18n.t('contract.contractNo', '契約')}</th></tr></thead>
                <tbody>`;
        (d.lines || []).forEach(l => {
            const settlement = (l.settlementMin != null || l.settlementMax != null)
                ? `${l.settlementMin != null ? l.settlementMin : ''}〜${l.settlementMax != null ? l.settlementMax : ''}h`
                    + (l.overUnitPrice != null ? ` ${SES.i18n.t('salesOrder.modal.line.overUnitPrice', '超過')} ${Number(l.overUnitPrice).toLocaleString()}` : '')
                    + (l.underUnitPrice != null ? ` ${SES.i18n.t('salesOrder.modal.line.underUnitPrice', '控除')} ${Number(l.underUnitPrice).toLocaleString()}` : '')
                : '-';
            html += `<tr><td>${l.lineNo}</td><td class="name-cell">${SES.escapeHtml(l.engineerName || '')}</td><td class="name-cell">${SES.escapeHtml(l.projectName || '')}</td>
                <td>${SES.escapeHtml(l.workDescription || '-')}</td>
                <td class="text-nowrap">${SES.escapeHtml((l.periodFrom || d.startDate || '-') + ' 〜 ' + (l.periodTo || d.endDate || '-'))}</td>
                <td class="text-end">${l.unitPrice ? Number(l.unitPrice).toLocaleString() : '-'}</td>
                <td class="text-nowrap">${SES.escapeHtml(settlement)}</td>
                <td class="text-end">${l.amount ? Number(l.amount).toLocaleString() : '-'}</td>
                <td>${!l.contractNo ? '-' : SES.menu.can('contract') ? `<a href="/contract/list?openId=${l.contractId}">${SES.escapeHtml(l.contractNo)}</a>` : SES.escapeHtml(l.contractNo)}</td></tr>`;
        });
        html += `</tbody></table></div>`;
        if (d.diffs && d.diffs.length > 0) {
            html += `<div class="alert alert-warning"><h6>${SES.i18n.t('salesOrder.detail.diffTitle', '見積/契約との条件差分')}</h6><ul>`;
            d.diffs.forEach(diff => {
                html += `<li>${SES.escapeHtml(diff.label)}: ${SES.escapeHtml(diff.before)} → ${SES.escapeHtml(diff.after)} (${SES.escapeHtml(diff.target)})</li>`;
            });
            html += `</ul>`;
            // 差分の承認申請は受領確認・注文請提出・契約化でのみ受け付ける（サーバも409で拒否）。
            // 下書きでは押しても必ず失敗するボタンを出さず、先に受領確認するよう案内する（#1245）。
            if (['受領確認', '注文請提出', '契約化'].includes(d.status)) {
                html += `<button type="button" class="btn btn-sm btn-warning" id="btnConditionDiffApproval">${SES.i18n.t('salesOrder.btn.conditionDiffApproval', '差分を承認申請')}</button>`;
            } else if (d.status === '下書き') {
                html += `<div>${SES.i18n.t('salesOrder.detail.conditionDiffDraftHint', '差分の承認申請は、受領確認の後に行えます。先に受領確認をしてください。')}</div>`;
            }
            html += `</div>`;
        }
        html += `<div class="d-flex flex-wrap gap-2 mt-2">`;
        // 編集は下書きのみ（サーバも下書き以外を409で拒否する）。編集できない状態では出さない（#245）。
        if (d.status === '下書き') {
            html += `<button type="button" class="btn btn-sm btn-outline-secondary btn-edit-order" data-id="${d.id}">${SES.i18n.t('common.btn.edit', '編集')}</button>`;
        }
        if (d.status === '下書き') {
            html += `<button type="button" class="btn btn-sm btn-primary btn-status-change" data-status="受領確認">${SES.i18n.t('salesOrder.btn.receive', '受領確認')}</button>`;
            html += `<button type="button" class="btn btn-sm btn-danger btn-status-change" data-status="取消">${SES.i18n.t('salesOrder.btn.cancel', '取消')}</button>`;
        }
        if (d.status === '受領確認') {
            html += `<button type="button" class="btn btn-sm btn-primary btn-upload-source">${SES.i18n.t('salesOrder.btn.uploadSource', '原本アップロード')}</button>`;
            html += `<button type="button" class="btn btn-sm btn-success btn-ack-pdf">${SES.i18n.t('salesOrder.btn.ackPdf', '注文請書PDF発行')}</button>`;
            html += `<button type="button" class="btn btn-sm btn-danger btn-status-change" data-status="取消">${SES.i18n.t('salesOrder.btn.cancel', '取消')}</button>`;
        }
        if (d.status === '注文請提出') {
            html += `<button type="button" class="btn btn-sm btn-success btn-create-contracts">${SES.i18n.t('salesOrder.btn.contracts', '契約化')}</button>`;
            html += `<button type="button" class="btn btn-sm btn-danger btn-cancel-approval">${SES.i18n.t('salesOrder.btn.cancelApproval', '取消を承認申請')}</button>`;
        }
        if (d.status === '契約化') {
            html += `<button type="button" class="btn btn-sm btn-success btn-status-change" data-status="完了">${SES.i18n.t('salesOrder.btn.complete', '完了')}</button>`;
            html += `<button type="button" class="btn btn-sm btn-danger btn-cancel-approval">${SES.i18n.t('salesOrder.btn.cancelApproval', '取消を承認申請')}</button>`;
        }
        if (d.sourceDocumentId) {
            html += `<button type="button" class="btn btn-sm btn-outline-secondary" id="btnSourceDocDownload">${SES.i18n.t('salesOrder.btn.sourceDoc', '原本DL')}</button>`;
        }
        if (d.acknowledgementDocumentId) {
            html += `<button type="button" class="btn btn-sm btn-outline-secondary" id="btnAckDocDownload">${SES.i18n.t('salesOrder.btn.ackDoc', '注文請DL')}</button>`;
        }
        html += `</div>`;
        body.innerHTML = html;
        const editBtn = body.querySelector('.btn-edit-order');
        if (editBtn) editBtn.addEventListener('click', () => {
            const detailModalEl = document.getElementById('salesOrderDetailModal');
            const handler = function() {
                detailModalEl.removeEventListener('hidden.bs.modal', handler);
                openSalesOrderModal(d.id);
            };
            detailModalEl.addEventListener('hidden.bs.modal', handler);
            bootstrap.Modal.getOrCreateInstance(detailModalEl).hide();
        });
        const statusButtons = body.querySelectorAll('.btn-status-change');
        statusButtons.forEach(btn => btn.addEventListener('click', () => changeOrderStatus(d.id, btn.dataset.status)));
        const uploadBtn = body.querySelector('.btn-upload-source');
        if (uploadBtn) uploadBtn.addEventListener('click', () => uploadSourceDocument(d.id));
        const ackBtn = body.querySelector('.btn-ack-pdf');
        if (ackBtn) ackBtn.addEventListener('click', () => generateAckPdf(d.id, ackBtn));
        const contractBtn = body.querySelector('.btn-create-contracts');
        if (contractBtn) contractBtn.addEventListener('click', () => createOrderContracts(d.id));
        const cancelApprovalBtn = body.querySelector('.btn-cancel-approval');
        if (cancelApprovalBtn) cancelApprovalBtn.addEventListener('click', () => requestCancelApproval(d.id));
        // 廃棄済み原本は 410 になる。直接遷移で JSON の文字だけのページにせず理由を出す（#1003）。
        const sourceDocBtn = body.querySelector('#btnSourceDocDownload');
        if (sourceDocBtn) sourceDocBtn.addEventListener('click', () => SES.download(
            `/api/sales-orders/${d.id}/documents/${d.sourceDocumentId}/download`, 'order_document_' + d.sourceDocumentId));
        const ackDocBtn = body.querySelector('#btnAckDocDownload');
        if (ackDocBtn) ackDocBtn.addEventListener('click', () => SES.download(
            `/api/sales-orders/${d.id}/acknowledgement-pdf/download`, 'order_ack_' + d.id + '.pdf'));
        const diffApprovalBtn = body.querySelector('#btnConditionDiffApproval');
        if (diffApprovalBtn) diffApprovalBtn.addEventListener('click', () => requestConditionDiffApproval(d.id));
    }).catch(error => {
        showSalesOrderError(error, SES.i18n.t('salesOrder.msg.detailFetchFailed'));
        // リンクから開いた注文が見られない時は、読み込み中のモーダルを残さず理由を出す（#991）。
        if (fromLink) {
            opened.then(() => bootstrap.Modal.getOrCreateInstance(detailModalElement).hide());
            SES.focusTarget.notice('notFound');
        }
    });
}

async function changeOrderStatus(id, status) {
    // 取消は終端状態で元に戻せないため、確定前に確認する（#238。受領確認ボタンの隣にある誤操作防止）。
    if (status === '取消') {
        const result = await Swal.fire({
            title: SES.i18n.t('salesOrder.cancelConfirm.title', 'この注文を取消しますか？'),
            text: SES.i18n.t('salesOrder.cancelConfirm.text', '取消後は元に戻せません。'),
            icon: 'warning',
            showCancelButton: true,
            confirmButtonText: SES.i18n.t('salesOrder.btn.cancel', '取消'),
            cancelButtonText: SES.i18n.t('common.cancel', 'キャンセル')
        });
        if (!result.isConfirmed) return;
    }
    SES.api.post(`/api/sales-orders/${id}/status`, { status }).then(() => {
        SES.toast.success(SES.i18n.t('common.saved', '保存しました'));
        openSalesOrderDetail(id);
        loadSalesOrders(1);
    }).catch(error => showSalesOrderError(error, SES.i18n.t('salesOrder.msg.statusUpdateFailed')));
}

function uploadSourceDocument(id) {
    const input = document.createElement('input');
    input.type = 'file';
    input.accept = '.pdf,.png,.jpg,.jpeg';
    input.onchange = () => {
        if (!input.files.length) return;
        const file = input.files[0];
        const formData = new FormData();
        formData.append('file', file);
        fetch(`/api/sales-orders/${id}/source-document`, {
            method: 'POST',
            headers: { 'X-XSRF-TOKEN': SES.csrf.token() },
            body: formData
        }).then(res => res.json()).then(result => {
            if (result.code !== 200) {
                SES.toast.error(result.message || SES.i18n.t('error.processFailed'));
                return;
            }
            SES.toast.success(SES.i18n.t('common.saved', '保存しました'));
            openSalesOrderDetail(id);
        }).catch(() => SES.toast.error(SES.i18n.t('error.networkError', '通信エラー')));
    };
    input.click();
}

function generateAckPdf(id, btn) {
    // 送信中の再クリックで発行を二重送信しない（サーバ側も発行済み再送は
    // 交付として数えない冪等な作り。PR #961 4回目review 低任意）。
    if (btn) {
        if (btn.disabled) return;
        btn.disabled = true;
    }
    // 生成は台帳へ正本を登録するだけで交付として数えない。生成応答のPDFを
    // そのまま保存させると、印なしの原本が生成時と初回「注文請DL」の2つ
    // 出回るため、自動保存はしない。顧客へ送るPDFは「注文請DL」（初回交付
    // として数え印なし、2回目以降は再発行印）から取得する（PR #961 再々review）。
    fetch(`/api/sales-orders/${id}/acknowledgement-pdf`, {
        method: 'POST',
        headers: { 'X-XSRF-TOKEN': SES.csrf.token() }
    }).then(res => {
        if (!res.ok) return res.json().then(r => { throw new Error(r.message || SES.i18n.t('error.order.pdfGenerateFailed')); });
        return res.blob();
    }).then(() => {
        SES.toast.success(SES.i18n.t('salesOrder.msg.ackIssued'));
        openSalesOrderDetail(id);
        loadSalesOrders(1);
    }).catch(e => SES.toast.error(e.message || SES.i18n.t('error.networkError', '通信エラー')))
      .finally(() => { if (btn) btn.disabled = false; });
}

function createOrderContracts(id) {
    SES.api.post(`/api/sales-orders/${id}/contract-drafts`, {}).then(() => {
        SES.toast.success(SES.i18n.t('common.saved', '保存しました'));
        openSalesOrderDetail(id);
        loadSalesOrders(1);
    }).catch(error => showSalesOrderError(error, SES.i18n.t('salesOrder.msg.contractDraftFailed')));
}

function requestCancelApproval(id) {
    SES.api.post(`/api/sales-orders/${id}/cancel-approval`, { reason: '' }).then(() => {
        SES.toast.success(SES.i18n.t('salesOrder.approvalRequested', '承認申請しました'));
    }).catch(error => showSalesOrderError(error, SES.i18n.t('salesOrder.msg.cancelApprovalFailed')));
}

function requestConditionDiffApproval(id) {
    SES.api.post(`/api/sales-orders/${id}/condition-diff-approval`, { reason: '' }).then(() => {
        SES.toast.success(SES.i18n.t('salesOrder.approvalRequested', '承認申請しました'));
    }).catch(error => showSalesOrderError(error, SES.i18n.t('salesOrder.msg.conditionDiffApprovalFailed')));
}
