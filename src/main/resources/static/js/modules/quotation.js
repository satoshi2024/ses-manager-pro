// 見積管理（quotation-management / P4）
// サーバの状態機械 QuotationServiceImpl.ALLOWED のミラー。変更時は両方追随すること。
const QUOTATION_TRANSITIONS = {
    '下書き': ['提出済'],
    '提出済': ['受注', '失注'],
    '受注': [],
    '失注': []
};

// 削除確認ダイアログで対象を表示するため、一覧の最新レコードを保持する（#181）。
let quotationRecordsById = {};

document.addEventListener('DOMContentLoaded', () => {
    loadQuotations(SES.listState.page());
    document.getElementById('btnSearchQuotation').addEventListener('click', () => { SES.listState.sync(1); loadQuotations(1); });
    // 検索欄でEnterを押したときも検索する（契約管理・書類保管など他一覧と同じsubmit方式 / #182）。
    // IME変換確定のEnterではブラウザがform submitを発火しないため、変換中Enterで誤検索しない。
    document.getElementById('searchForm').addEventListener('submit', (event) => {
        event.preventDefault();
        loadQuotations(1);
    });
    document.getElementById('btnNewQuotation').addEventListener('click', () => openQuotationModal());
    document.getElementById('btnSaveQuotation').addEventListener('click', saveQuotation);
    document.getElementById('btnAddQuotationLine').addEventListener('click', () => addQuotationLineRow());

    // 提案カンバンからのプリセット（?fromProposal=ID）
    const params = new URLSearchParams(location.search);
    const fromProposal = params.get('fromProposal');
    if (fromProposal) {
        presetFromProposal(fromProposal);
    }

    // 契約からの導線（?openId=ID）: scope検証済み詳細APIで見積を開く（担当外は404 / R3R-28）。
    const openId = params.get('openId');
    if (openId) {
        openQuotationModalById(openId);
    }

    // 顧客選択時に案件リストと宛名担当者を絞り込み
    document.getElementById('quotationForm').customerId.addEventListener('change', function() {
        const customerId = this.value;
        const form = document.getElementById('quotationForm');
        if (customerId) {
            loadSelect(`/api/projects/options?customerId=${customerId}`, form.projectId, 'id', r => r.name);
            loadContactSelect(customerId, form.contactId);
        } else {
            form.projectId.innerHTML = '<option value=""></option>';
            form.contactId.innerHTML = '<option value=""></option>';
        }
    });
});

function loadSelect(url, sel, valueField, labelFn, selected) {
    return fetch(url).then(res => res.json()).then(data => {
        if (data.code !== 200) return;
        const records = data.data.records || data.data || [];
        sel.innerHTML = '<option value=""></option>';
        records.forEach(r => {
            const opt = document.createElement('option');
            opt.value = r[valueField];
            opt.textContent = labelFn(r);
            if (selected && String(selected) === String(r[valueField])) opt.selected = true;
            sel.appendChild(opt);
        });
    });
}

function loadContactSelect(customerId, sel, selected) {
    if (!customerId) {
        sel.innerHTML = '<option value=""></option>';
        return Promise.resolve();
    }
    return loadSelect(`/api/customers/${customerId}/contacts`, sel, 'id',
        r => (r.department ? r.department + ' ' : '') + (r.name || ''), selected);
}

function loadSelects(q) {
    q = q || {};
    const form = document.getElementById('quotationForm');

    const projectPromise = q.customerId
        ? loadSelect(`/api/projects/options?customerId=${q.customerId}`, form.projectId, 'id', r => r.name, q.projectId)
        : Promise.resolve(form.projectId.innerHTML = '<option value=""></option>');

    return Promise.all([
        loadSelect('/api/customers/options', form.customerId, 'id', r => r.name, q.customerId),
        projectPromise,
        loadSelect('/api/engineers/options', form.engineerId, 'id', r => r.name, q.engineerId),
        loadContactSelect(q.customerId, form.contactId, q.contactId),
        loadSelect('/api/engineers/sales-user-options', form.salesUserId, 'id', r => r.realName, q.salesUserId)
    ]);
}

// ===== #825 明細行編集 =====

function addQuotationLineRow(line) {
    line = line || {};
    const tbody = document.getElementById('quotationLinesBody');
    const tr = document.createElement('tr');
    tr.className = 'quotation-line-row';
    tr.innerHTML = `
        <td><select class="form-select form-select-sm" name="lineEngineerId"></select></td>
        <td><input type="text" class="form-control form-control-sm" name="lineWorkDescription" maxlength="500"></td>
        <td><input type="text" class="form-control form-control-sm" name="lineSkillSummary" maxlength="500"></td>
        <td><input type="number" class="form-control form-control-sm" name="lineUnitPrice" required min="0"></td>
        <td><input type="number" step="0.1" min="0" class="form-control form-control-sm" name="lineSettlementMin"></td>
        <td><input type="number" step="0.1" min="0" class="form-control form-control-sm" name="lineSettlementMax"></td>
        <td><input type="number" step="1" min="1" class="form-control form-control-sm" name="lineOverUnitPrice"></td>
        <td><input type="number" step="1" min="1" class="form-control form-control-sm" name="lineUnderUnitPrice"></td>
        <td class="text-nowrap"><button type="button" class="btn btn-sm btn-outline-danger quotation-line-remove">${SES.escapeHtml(SES.i18n.t('quotation.btn.removeLine', '削除'))}</button></td>`;
    tr.querySelector('[name="lineWorkDescription"]').value = line.workDescription || '';
    tr.querySelector('[name="lineSkillSummary"]').value = line.skillSummary || '';
    tr.querySelector('[name="lineUnitPrice"]').value = line.unitPrice != null ? line.unitPrice : '';
    tr.querySelector('[name="lineSettlementMin"]').value = line.settlementMin != null ? line.settlementMin : '';
    tr.querySelector('[name="lineSettlementMax"]').value = line.settlementMax != null ? line.settlementMax : '';
    tr.querySelector('[name="lineOverUnitPrice"]').value = line.overUnitPrice != null ? line.overUnitPrice : '';
    tr.querySelector('[name="lineUnderUnitPrice"]').value = line.underUnitPrice != null ? line.underUnitPrice : '';
    tr.querySelector('.quotation-line-remove').addEventListener('click', () => {
        // 明細は1件以上必須（サーバー側でも検証する）。
        if (tbody.querySelectorAll('.quotation-line-row').length <= 1) return;
        tr.remove();
    });
    tbody.appendChild(tr);
    loadSelect('/api/engineers/options', tr.querySelector('[name="lineEngineerId"]'),
        'id', r => r.name, line.engineerId);
    return tr;
}

function renderQuotationLines(q) {
    const tbody = document.getElementById('quotationLinesBody');
    tbody.innerHTML = '';
    let lines = q && Array.isArray(q.lines) && q.lines.length > 0 ? q.lines : null;
    if (!lines) {
        // 明細が無い見積（新規・旧データ・提案プリセット）は親項目から1行を作る。
        lines = [{
            engineerId: q ? q.engineerId : null,
            workDescription: q ? (q.title || '') : '',
            unitPrice: q ? q.unitPrice : null,
            settlementMin: q ? q.settlementHoursMin : null,
            settlementMax: q ? q.settlementHoursMax : null
        }];
    }
    lines.forEach(line => addQuotationLineRow(line));
}

function collectQuotationLines() {
    return Array.from(document.querySelectorAll('#quotationLinesBody .quotation-line-row')).map(tr => ({
        engineerId: tr.querySelector('[name="lineEngineerId"]').value || null,
        workDescription: tr.querySelector('[name="lineWorkDescription"]').value || null,
        skillSummary: tr.querySelector('[name="lineSkillSummary"]').value || null,
        unitPrice: tr.querySelector('[name="lineUnitPrice"]').value
            ? Number(tr.querySelector('[name="lineUnitPrice"]').value) : null,
        settlementMin: tr.querySelector('[name="lineSettlementMin"]').value
            ? Number(tr.querySelector('[name="lineSettlementMin"]').value) : null,
        settlementMax: tr.querySelector('[name="lineSettlementMax"]').value
            ? Number(tr.querySelector('[name="lineSettlementMax"]').value) : null,
        overUnitPrice: tr.querySelector('[name="lineOverUnitPrice"]').value
            ? Number(tr.querySelector('[name="lineOverUnitPrice"]').value) : null,
        underUnitPrice: tr.querySelector('[name="lineUnderUnitPrice"]').value
            ? Number(tr.querySelector('[name="lineUnderUnitPrice"]').value) : null
    }));
}

// 親の要員・単価・精算は明細1行目の写し。必須検証を通すため保存前に同期する。
function syncQuotationParentFromFirstLine() {
    const form = document.getElementById('quotationForm');
    const lines = collectQuotationLines();
    if (lines.length === 0) return;
    form.engineerId.value = lines[0].engineerId || '';
    form.unitPrice.value = lines[0].unitPrice != null ? lines[0].unitPrice : '';
    form.settlementHoursMin.value = lines[0].settlementMin != null ? lines[0].settlementMin : '';
    form.settlementHoursMax.value = lines[0].settlementMax != null ? lines[0].settlementMax : '';
}

function quotationStatusBadge(status, expiredBadge) {
    let cls = 'status-secondary';
    if (status === '提出済') cls = 'status-info';
    else if (status === '受注') cls = 'status-success';
    else if (status === '失注') cls = 'status-danger';
    return `<span class="status-badge ${cls} text-nowrap">${SES.escapeHtml(SES.i18n.t('quotation.status.' + status, status))}</span>${expiredBadge}`;
}

function renderPagination(pageData, loadFuncName) {
    const paginationContainer = $('.card-footer');
    if (pageData.total === 0) {
        paginationContainer.empty().addClass('d-none');
        return;
    }
    paginationContainer.removeClass('d-none');
    
    const start = (pageData.current - 1) * pageData.size + 1;
    const end = Math.min(pageData.current * pageData.size, pageData.total);
    
    let html = `
        <div class="text-muted small ps-2">
            ${SES.i18n.t('common.page.info', [pageData.total, start, end])}
        </div>
        <nav aria-label="Page navigation">
            <ul class="pagination pagination-sm mb-0 pe-2">
    `;
    
    if (pageData.current > 1) {
        html += `<li class="page-item"><a class="page-link" href="javascript:void(0)" onclick="${loadFuncName}(${pageData.current - 1})"><i class="bi bi-chevron-left"></i></a></li>`;
    } else {
        html += `<li class="page-item disabled"><a class="page-link" href="javascript:void(0)" tabindex="-1" aria-disabled="true"><i class="bi bi-chevron-left"></i></a></li>`;
    }
    
    for (let i = 1; i <= pageData.pages; i++) {
        if (i === pageData.current) {
            html += `<li class="page-item active" aria-current="page"><a class="page-link" href="javascript:void(0)">${i}</a></li>`;
        } else if (i <= 3 || i >= pageData.pages - 2 || Math.abs(i - pageData.current) <= 1) {
            html += `<li class="page-item"><a class="page-link" href="javascript:void(0)" onclick="${loadFuncName}(${i})">${i}</a></li>`;
        } else if (i === 4 && pageData.current > 5) {
            html += `<li class="page-item disabled"><span class="page-link">...</span></li>`;
        } else if (i === pageData.pages - 3 && pageData.current < pageData.pages - 4) {
            html += `<li class="page-item disabled"><span class="page-link">...</span></li>`;
        }
    }
    
    if (pageData.current < pageData.pages) {
        html += `<li class="page-item"><a class="page-link" href="javascript:void(0)" onclick="${loadFuncName}(${pageData.current + 1})"><i class="bi bi-chevron-right"></i></a></li>`;
    } else {
        html += `<li class="page-item disabled"><a class="page-link" href="javascript:void(0)"><i class="bi bi-chevron-right"></i></a></li>`;
    }
    
    html += `</ul></nav>`;
    paginationContainer.html(html);
}

function loadQuotations(page = 1) {
    const keyword = document.getElementById('quotationKeyword').value;
    const status = document.getElementById('quotationStatusFilter').value;
    let url = `/api/quotations?current=${page}&size=10`;
    if (keyword) url += '&keyword=' + encodeURIComponent(keyword);
    if (status) url += '&status=' + encodeURIComponent(status);

    fetch(url).then(res => res.json()).then(data => {
        if (data.code !== 200) {
            // 空の表のままにせず、失敗と再試行を残す（#1232）
            SES.listLoadError.show('#quotationTable tbody', 7, function() { loadQuotations(page); });
            return;
        }
        const tbody = document.querySelector('#quotationTable tbody');
        tbody.innerHTML = '';
        
        const d = new Date();
        const todayStr = d.getFullYear() + '-' + String(d.getMonth() + 1).padStart(2, '0') + '-' + String(d.getDate()).padStart(2, '0');
        
        const records = data.data.records || data.data || [];
        // 削除確認の対象表示用マップは見積一覧のレコードで作る（プルダウンの
        // 顧客・案件・要員レコードで上書きしない。#247）。
        quotationRecordsById = {};
        records.forEach(q => { quotationRecordsById[q.id] = q; });
        if (records.length === 0) {
            tbody.innerHTML = `<tr><td colspan="7" class="text-center text-muted py-4">${SES.escapeHtml(SES.i18n.t('common.msg.noData', 'データがありません'))}</td></tr>`;
        } else {
            records.forEach(q => {
                // 期限切れバッジは結果未確定（下書き・提出済）の見積だけに出す（#184）。
                const expired = (q.status === '下書き' || q.status === '提出済')
                    && q.validUntil && q.validUntil < todayStr;
                const expiredBadge = expired ? `<span class="status-badge status-danger text-nowrap ms-1">${SES.escapeHtml(SES.i18n.t('quotation.badge.expired', '期限切れ'))}</span>` : '';
                // 承認待ち中は編集・状態申請・削除を出さない（サーバー側でも拒否する / #325）。
                const approvalPending = !!q.approvalPending;
                const pendingBadge = approvalPending ? `<span class="status-badge status-warning text-nowrap ms-1">${SES.escapeHtml(SES.i18n.t('quotation.badge.approvalPending', '承認待ち'))}</span>` : '';
                const transitions = approvalPending ? [] : (QUOTATION_TRANSITIONS[q.status] || []);
                // 受注・失注・承認待ちは閲覧専用の「見積詳細」が開くため、ボタン名も「詳細」にする（#529）
                const readOnlyRow = approvalPending || q.status === '受注' || q.status === '失注';
                let actions = `<button type="button" class="btn btn-sm btn-outline-primary text-nowrap" onclick="openQuotationModalById(${q.id})">${SES.escapeHtml(readOnlyRow ? SES.i18n.t('common.detail', '詳細') : SES.i18n.t('common.btn.edit', '編集'))}</button>`;
                actions += `<a href="/api/quotations/${q.id}/pdf" class="btn btn-sm btn-outline-info text-nowrap" onclick="return confirmQuotationPdf(event)">${SES.escapeHtml(SES.i18n.t('quotation.btn.pdf', 'PDF'))}</a>`;
                transitions.forEach(t => {
                    const label = t === '提出済' ? SES.i18n.t('quotation.btn.submit', '提出を申請')
                        : t === '受注' ? SES.i18n.t('quotation.btn.win', '受注を申請')
                        : t === '失注' ? SES.i18n.t('quotation.btn.lose', '失注を申請') : t;
                    const btnCls = t === '失注' ? 'btn-outline-secondary' : 'btn-outline-success';
                    actions += `<button type="button" class="btn btn-sm ${btnCls} text-nowrap" onclick="changeQuotationStatus(${q.id}, '${t}')">${SES.escapeHtml(label)}</button>`;
                });
                // #1128: 受注した見積から注文を作る入口（注文画面の ?quotationId= 受け側へ）。
                // 承認待ち中は受注が確定していないため出さない。契約ドラフトの有無とは別。
                if (q.status === '受注' && !approvalPending && SES.menu.can('sales-order')) {
                    actions += `<a href="/sales-order?quotationId=${q.id}" class="btn btn-sm btn-outline-success text-nowrap">${SES.escapeHtml(SES.i18n.t('quotation.btn.createSalesOrder', '注文を作る'))}</a>`;
                }
                // #762: 同じ見積の契約が既にある場合はドラフト生成を申請させない（冪等返却になるだけのため）。
                if (q.status === '受注' && !approvalPending && !q.contractExists) {
                    actions += `<button type="button" class="btn btn-sm btn-outline-primary text-nowrap" onclick="createQuotationDraft(${q.id})">${SES.escapeHtml(SES.i18n.t('quotation.btn.createDraft', '契約ドラフト生成を申請'))}</button>`;
                }
                if (q.status === '下書き' && !approvalPending) {
                    actions += `<button type="button" class="btn btn-sm btn-outline-danger text-nowrap" onclick="deleteQuotation(${q.id})">${SES.escapeHtml(SES.i18n.t('common.btn.delete', '削除'))}</button>`;
                }
                const tr = document.createElement('tr');
                tr.innerHTML = `
                    <td class="text-nowrap font-monospace">${SES.escapeHtml(q.quotationNo)}</td>
                    <td class="name-cell">${SES.escapeHtml(q.customerName || q.customerId || '')}</td>
                    <td class="name-cell">${SES.escapeHtml(q.title)}</td>
                    <td class="text-end text-nowrap">￥${Number(q.monthlyTotalExclTax != null ? q.monthlyTotalExclTax : q.unitPrice).toLocaleString()}</td>
                    <td class="text-nowrap">${quotationStatusBadge(q.status, expiredBadge)}${pendingBadge}</td>
                    <td class="text-nowrap">${SES.escapeHtml(q.validUntil || '-')}</td>
                    <td class="text-end text-nowrap"><div class="d-inline-flex flex-nowrap justify-content-end align-items-center gap-1">${actions}</div></td>`;
                tbody.appendChild(tr);
            });
        }
        
        if (data.data.total !== undefined) {
            renderPagination(data.data, 'loadQuotations');
        }
    }).catch(err => {
        console.error('Failed to load quotations', err);
        SES.listLoadError.show('#quotationTable tbody', 7, function() { loadQuotations(page); });
    });
}

// 発行法人プロフィールが未登録の時は、出力の前に登録を促す（そのまま出力もできる）。
function confirmQuotationPdf(event) {
    const notice = document.querySelector('#quotationIssuerNotice span');
    if (!notice) return true;
    event.preventDefault();
    const href = event.currentTarget.href;
    Swal.fire({
        icon: 'warning',
        text: notice.textContent.trim(),
        showCancelButton: true,
        confirmButtonText: SES.i18n.t('quotation.issuerProfileContinue', 'このまま出力'),
        cancelButtonText: SES.i18n.t('common.btn.cancel', 'キャンセル')
    }).then(r => { if (r.isConfirmed) window.location.href = href; });
    return false;
}

function openQuotationModalById(id) {
    fetch('/api/quotations/' + encodeURIComponent(id)).then(res => res.json()).then(data => {
        if(data.code === 200) openQuotationModal(data.data);
        else SES.toast.error(data.message);
    }).catch(err => SES.toast.error(SES.errorText(err)));
}

// 編集開始時に取得した版（#1691）。保存時に送り、開いた後に他の人が保存していたら409になる。
let editingQuotationVersion = null;
let quotationValidUntilBefore = '';

function openQuotationModal(q) {
    editingQuotationVersion = q && q.version != null ? q.version : null;
    quotationValidUntilBefore = q && q.id && q.validUntil ? q.validUntil : '';
    // 見出しは新規/編集/閲覧（受注・失注済み）で切り替える（#183）。
    const modalTitle = document.getElementById('quotationModalTitle');
    if (modalTitle) {
        const isTerminalTitle = q && (q.status === '受注' || q.status === '失注' || q.approvalPending);
        modalTitle.textContent = (q && q.id)
            ? (isTerminalTitle
                ? SES.i18n.t('quotation.modal.view', '見積詳細')
                : SES.i18n.t('quotation.modal.edit', '見積編集'))
            : SES.i18n.t('quotation.btn.new', '見積作成');
    }
    const form = document.getElementById('quotationForm');
    form.reset();
    loadSelects(q).then(() => {
        form.id.value = q && q.id ? q.id : '';
        form.proposalId.value = q && q.proposalId ? q.proposalId : '';
        if (q) {
            form.title.value = q.title || '';
            form.unitPrice.value = q.unitPrice ?? '';
            form.settlementHoursMin.value = q.settlementHoursMin || '';
            form.settlementHoursMax.value = q.settlementHoursMax || '';
            form.validUntil.value = q.validUntil || '';
            form.remarks.value = q.remarks || '';
            form.contractType.value = q.contractType || '';
            form.workPeriodFrom.value = q.workPeriodFrom || '';
            form.workPeriodTo.value = q.workPeriodTo || '';
            form.renewalNote.value = q.renewalNote || '';
            form.workLocation.value = q.workLocation || '';
            form.remoteNote.value = q.remoteNote || '';
            form.paymentTerms.value = q.paymentTerms || '';
            form.settlementUnitMinutes.value = q.settlementUnitMinutes != null ? q.settlementUnitMinutes : '';
            form.settlementMethod.value = q.settlementMethod || '上下割';
            form.showAgeGender.checked = q.showAgeGender === 1 || q.showAgeGender === true;
            form.showPeriodTotal.checked = q.showPeriodTotal === 1 || q.showPeriodTotal === true;
        }
        renderQuotationLines(q);

        const isTerminal = q && (q.status === '受注' || q.status === '失注');
        // 承認待ち中は閲覧のみ（備考追記もversionを進めるため出さない / #325）。
        const isReadOnly = isTerminal || !!(q && q.approvalPending);
        const appendSection = document.getElementById('appendRemarksSection');
        const appendBtn = document.getElementById('btnAppendRemark');
        const appendText = document.getElementById('additionalRemarks');
        const btnSave = document.getElementById('btnSaveQuotation');

        Array.from(form.elements).forEach(el => {
            if (el.tagName !== 'BUTTON' && el.id !== 'additionalRemarks') {
                if (el.tagName === 'SELECT' || el.type === 'checkbox') {
                    el.disabled = isReadOnly;
                } else {
                    el.readOnly = isReadOnly;
                }
            }
        });
        // 明細の追加・削除も閲覧専用時は出さない。
        document.getElementById('btnAddQuotationLine').style.display = isReadOnly ? 'none' : '';
        document.querySelectorAll('.quotation-line-remove').forEach(btn => {
            btn.style.display = isReadOnly ? 'none' : '';
        });

        if (isReadOnly) {
            btnSave.style.display = 'none';
            if (appendSection) appendSection.style.display = isTerminal ? 'block' : 'none';
            if (appendSection && isTerminal) {
                appendText.value = '';
                appendBtn.onclick = () => {
                    const txt = appendText.value.trim();
                    if(!txt) {
                        SES.toast.error(SES.i18n.t('quotation.msg.appendRequired'));
                        return;
                    }
                    fetch(`/api/quotations/${q.id}/remarks`, {
                        method: 'POST',
                        headers: Object.assign({ 'Content-Type': 'application/json' }, SES.csrf.header()),
                        body: JSON.stringify({ additionalRemark: txt })
                    }).then(res => res.json()).then(resData => {
                        if (resData.code === 200) {
                            if(window.SES && SES.toast) SES.toast.success(SES.i18n.t('quotation.msg.appended'));
                            bootstrap.Modal.getInstance(document.getElementById('quotationModal')).hide();
                            loadQuotations(1);
                        } else {
                            SES.toast.error(resData.message);
                        }
                    });
                };
            }
        } else {
            btnSave.style.display = 'inline-block';
            if (appendSection) appendSection.style.display = 'none';
        }
    });
    new bootstrap.Modal(document.getElementById('quotationModal')).show();
}

function collectForm() {
    const form = document.getElementById('quotationForm');
    const lines = collectQuotationLines();
    return {
        id: form.id.value || null,
        proposalId: form.proposalId.value || null,
        customerId: form.customerId.value || null,
        projectId: form.projectId.value || null,
        engineerId: lines.length > 0 ? lines[0].engineerId : (form.engineerId.value || null),
        title: form.title.value,
        unitPrice: lines.length > 0 ? lines[0].unitPrice
            : (form.unitPrice.value ? Number(form.unitPrice.value) : null),
        settlementHoursMin: lines.length > 0 ? lines[0].settlementMin
            : (form.settlementHoursMin.value ? Number(form.settlementHoursMin.value) : null),
        settlementHoursMax: lines.length > 0 ? lines[0].settlementMax
            : (form.settlementHoursMax.value ? Number(form.settlementHoursMax.value) : null),
        validUntil: form.validUntil.value || null,
        remarks: form.remarks.value || null,
        contactId: form.contactId.value || null,
        contractType: form.contractType.value || null,
        workPeriodFrom: form.workPeriodFrom.value || null,
        workPeriodTo: form.workPeriodTo.value || null,
        renewalNote: form.renewalNote.value || null,
        workLocation: form.workLocation.value || null,
        remoteNote: form.remoteNote.value || null,
        paymentTerms: form.paymentTerms.value || null,
        settlementUnitMinutes: form.settlementUnitMinutes.value
            ? Number(form.settlementUnitMinutes.value) : null,
        settlementMethod: form.settlementMethod.value || '上下割',
        showAgeGender: form.showAgeGender.checked ? 1 : 0,
        showPeriodTotal: form.showPeriodTotal.checked ? 1 : 0,
        salesUserId: form.salesUserId.value || null,
        version: editingQuotationVersion,
        lines: lines
    };
}

function showQuotationInvalidField(form) {
    // 親の単価などは明細1行目の写しで画面に出ていないため、見えている項目を優先する。
    const invalid = Array.from(form.elements).filter(el => el.willValidate && !el.checkValidity());
    const field = invalid.find(el => el.offsetParent !== null) || invalid[0];
    if (!field) return;
    const cell = field.closest('td');
    const heading = cell && field.closest('table').querySelectorAll('thead th')[cell.cellIndex];
    const label = ((heading ? heading.textContent : field.getAttribute('aria-label')) || '').replace(/[\s*＊]+$/, '').trim();
    SES.toast.error(field.validity.valueMissing
        ? SES.i18n.t('quotation.validation.required', [label])
        : SES.i18n.t('quotation.validation.invalid', [label]));
    field.focus();
}

function saveQuotation() {
    // 必須未入力・負数などは送信前に項目を特定して知らせる（#185）。ブラウザ標準の文言は
    // ブラウザの言語で出るため使わず、画面の表示言語の文言を出す。
    const form = document.getElementById('quotationForm');
    syncQuotationParentFromFirstLine();
    if (!form.checkValidity()) {
        showQuotationInvalidField(form);
        return;
    }
    const q = collectForm();
    SES.pastDate.confirm([{
        label: SES.i18n.t('quotation.modal.validUntil'), value: q.validUntil, before: quotationValidUntilBefore
    }], () => submitQuotation(q));
}

function submitQuotation(q) {
    const isUpdate = !!q.id;
    const url = isUpdate ? `/api/quotations/${q.id}` : '/api/quotations';
    fetch(url, {
        method: isUpdate ? 'PUT' : 'POST',
        headers: Object.assign({ 'Content-Type': 'application/json' }, SES.csrf.header()),
        body: JSON.stringify(q)
    }).then(res => res.json()).then(data => {
        if (data.code === 200) {
            bootstrap.Modal.getInstance(document.getElementById('quotationModal')).hide();
            SES.toast.success(SES.i18n.t('common.msg.saveSuccess', '保存しました'));
            loadQuotations(1);
        } else {
            SES.toast.error(data.message);
        }
    }).catch(err => SES.toast.error(SES.errorText(err)));
}

function changeQuotationStatus(id, newStatus) {
    const proceed = (createDraft) => {
        fetch(`/api/quotations/${id}/status`, {
            method: 'PUT',
            headers: Object.assign({ 'Content-Type': 'application/json' }, SES.csrf.header()),
            body: JSON.stringify({ status: newStatus, createDraft: !!createDraft })
        }).then(res => res.json()).then(data => {
            if (data.code !== 200) { SES.toast.error(data.message); return; }
            SES.toast.success(SES.i18n.t('approval.requestSubmitted', '申請を受け付けました。承認完了後に反映されます。'));
            loadQuotations(1);
        }).catch(err => SES.toast.error(SES.errorText(err)));
    };

    if (newStatus === '受注') {
        Swal.fire({
            title: SES.i18n.t('quotation.btn.win', '受注'),
            html: `${SES.i18n.t('quotation.confirm.createDraftOnWin', '受注に伴い契約ドラフトを生成しますか？')}
                   <div class="form-check mt-2 d-inline-block">
                     <input class="form-check-input" type="checkbox" id="createDraftChecked" checked>
                   </div>`,
            showCancelButton: true,
            confirmButtonText: SES.i18n.t('quotation.btn.win', '受注を申請'),
            cancelButtonText: SES.i18n.t('common.btn.cancel', 'キャンセル'),
            // #761: SweetAlert2はpreConfirmがfalseを返すと確定を止めるため、
            // チェック状態は真偽値でなくオブジェクトで返す（外した場合はcreateDraft=falseを送る）。
            preConfirm: () => {
                const cb = document.getElementById('createDraftChecked');
                return { createDraft: cb ? cb.checked : false };
            }
        }).then(r => { if (r.isConfirmed) proceed(!!(r.value && r.value.createDraft)); });
    } else {
        proceed(false);
    }
}

function createQuotationDraft(id) {
    fetch(`/api/quotations/${id}/create-draft`, {
        method: 'POST',
        headers: SES.csrf.header()
    }).then(res => res.json()).then(data => {
        if (data.code === 200) {
            SES.toast.success(SES.i18n.t('approval.requestSubmitted', '申請を受け付けました。承認完了後に反映されます。'));
        } else {
            SES.toast.error(data.message);
        }
        loadQuotations(1);
    }).catch(err => {
        // draft生成が通信失敗しても一覧を再読込し、受注状態と再試行ボタンを表示する（R3R-27）。
        SES.toast.error(SES.errorText(err));
        loadQuotations(1);
    });
}

function deleteQuotation(id) {
    const target = quotationRecordsById[id];
    const text = target
        ? SES.i18n.t('quotation.confirm.deleteTarget', [target.quotationNo || '', target.title || ''],
            '見積「' + (target.quotationNo || '') + '（' + (target.title || '') + '）」を削除しますか？この操作は取り消せません。')
        : SES.i18n.t('quotation.confirm.delete', 'この見積を削除しますか？この操作は取り消せません。');
    Swal.fire({
        title: SES.i18n.t('common.title.confirm', '確認'),
        text: text,
        icon: 'warning',
        showCancelButton: true,
        confirmButtonText: SES.i18n.t('common.btn.delete', '削除する'),
        cancelButtonText: SES.i18n.t('common.btn.cancel', 'キャンセル'),
        confirmButtonColor: '#dc3545'
    }).then(r => {
        if (!r.isConfirmed) return;
        fetch(`/api/quotations/${id}`, { method: 'DELETE', headers: SES.csrf.header() })
            .then(res => res.json()).then(data => {
                if (data.code === 200) {
                    SES.toast.success(SES.i18n.t('common.msg.deleteSuccess', '削除しました'));
                    loadQuotations(1);
                } else {
                    SES.toast.error(data.message);
                }
            }).catch(err => SES.toast.error(SES.errorText(err)));
    });
}

function presetFromProposal(proposalId) {
    fetch(`/api/proposals/${proposalId}`).then(res => res.json()).then(data => {
        if (data.code !== 200 || !data.data) { openQuotationModal(); return; }
        const p = data.data;
        openQuotationModal({
            proposalId: proposalId,
            engineerId: p.engineerId,
            projectId: p.projectId,
            customerId: p.customerId,
            unitPrice: p.proposedUnitPrice,
            title: p.projectName || ''
        });
    }).catch(() => openQuotationModal());
}
