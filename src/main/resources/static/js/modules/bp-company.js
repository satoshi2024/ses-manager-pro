/**
 * BP会社管理 JS モジュール
 */
$(document).ready(function() {
    initBpCompany();
});

function initBpCompany() {
    if ($('#bpCompanyTableBody').length) {
        // リスクの通知から開いた時（?risk=）は、当たる会社だけを出す（#991）。
        const risk = new URLSearchParams(window.location.search).get('risk');
        if (risk === 'UNCHECKED' || risk === 'PAYMENT') {
            bpCompanyRisk = risk;
            // 件数は取引停止なども含めて数えているため、状態の絞り込みを外す。
            $('#status').val('');
            SES.focusTarget.notice('only');
        }
        loadBpCompanies(1);
    }
    if ($('#bpCompanyId').length && $('#bpCompanyId').val()) {
        loadBpCompanyDetail($('#bpCompanyId').val());
    }
}

let bpCompanyRisk = '';

function loadBpCompanies(page) {
    const keyword = $('#keyword').val();
    const entityType = $('#entityType').val();
    const status = $('#status').val();

    $.ajax({
        url: '/api/bp-companies',
        type: 'GET',
        data: bpCompanyRisk ? { risk: bpCompanyRisk, page, size: 10 } : { keyword, entityType, status, page, size: 10 },
        success: function (res) {
            if (res.code === 200) {
                renderTable(res.data.records);
                renderPagination(res.data);
            }
        }
    });
}

function renderTable(records) {
    const tbody = $('#bpCompanyTableBody');
    tbody.empty();

    if (!records || records.length === 0) {
        tbody.append(`<tr><td colspan="8" class="text-center text-muted py-4">${escapeHtml(bpMessage('common.noData', 'データがありません'))}</td></tr>`);
        return;
    }

    records.forEach(c => {
        const entityLabel = bpEntityTypeLabel(c.entityType);
        const statusClass = c.status === 'ACTIVE' ? 'status-success' :
            (c.status === 'SUSPENDED' ? 'status-danger' : 'status-secondary');
        const statusBadge = `<span class="status-badge ${statusClass}">${escapeHtml(bpStatusLabel(c.status))}</span>`;

        const complianceLabel = bpComplianceLabel(c.complianceApplicability);

        const row = `
            <tr class="border-secondary">
                <td>${c.id}</td>
                <td class="name-cell">
                    <!-- O3: 詳細 → 編集（#920） --><a href="/bp-company/${c.id}" class="text-info fw-bold text-decoration-none">${escapeHtml(c.legalName)}</a>
                    <div class="text-muted small">${escapeHtml(c.nameKana || '')}</div>
                </td>
                <td class="text-nowrap"><span class="status-badge status-secondary">${escapeHtml(entityLabel)}</span></td>
                <td class="small">
                    <div>${escapeHtml(bpMessage('bpCompany.list.corporatePrefix', '法'))}: ${escapeHtml(c.corporateNumber || '-')}</div>
                    <div>${escapeHtml(bpMessage('bpCompany.list.invoicePrefix', '番'))}: ${escapeHtml(c.invoiceRegistrationNumber || '-')}</div>
                </td>
                <td class="text-nowrap">${complianceLabel}</td>
                <td class="text-end tabular-nums text-nowrap"><i class="bi bi-star-fill text-warning me-1"></i>${c.rating || 0}</td>
                <td class="text-nowrap">${statusBadge}</td>
                <td class="text-end">
                    <a href="/bp-company/${c.id}" class="btn btn-outline-info btn-sm"><i class="bi bi-eye"></i> ${escapeHtml(bpMessage('common.detail', '詳細'))}</a>
                    <button type="button" class="btn btn-outline-primary btn-sm" onclick="openBpCompanyEditModal(${c.id})"><i class="bi bi-pencil"></i> ${escapeHtml(bpMessage('common.edit', '編集'))}</button>
                </td>
            </tr>
        `;
        tbody.append(row);
    });
}

/**
 * 法適用区分の表示名（#313）。
 * 既知の3区分だけをその法名で出し、未設定・未知の値は「未確認」に倒す。
 * 以前は FREELANCE_ACT 以外をすべて「取適法」と表示していたため、
 * 適用対象外（EXEMPT）の会社が取適法の適用対象に見えていた。
 */
function bpComplianceLabel(applicability) {
    const known = {
        FREELANCE_ACT: ['status-info', 'フリーランス法'],
        SUBCOMMITTEE_ACT: ['status-primary', '取適法'],
        EXEMPT: ['status-secondary', '適用対象外']
    };
    const entry = known[applicability];
    if (!entry) {
        return `<span class="status-badge status-warning">${escapeHtml(bpMessage('bpCompany.compliance.unchecked', '未確認'))}</span>`;
    }
    return `<span class="status-badge ${entry[0]}">${escapeHtml(bpMessage('bpCompany.compliance.' + applicability, entry[1]))}</span>`;
}

function bpMessage(key, fallback) {
    return (window.SES && SES.i18n && typeof SES.i18n.t === 'function')
        ? SES.i18n.t(key, fallback)
        : fallback;
}

function bpMessageArgs(key, args, fallback) {
    return (window.SES && SES.i18n && typeof SES.i18n.t === 'function')
        ? SES.i18n.t(key, args, fallback)
        : fallback;
}

function renderPagination(pageData) {
    $('#totalCountInfo').text(!pageData.total ? bpMessage('common.page.totalZero', '全 0 件') : bpMessageArgs('bpCompany.pagination.info',
        [pageData.total, pageData.current, pageData.pages],
        `全 ${pageData.total} 件 (${pageData.current} / ${pageData.pages} ページ)`));
    const ul = $('#pagination');
    ul.empty();

    if (pageData.pages <= 1) return;

    ul.append(`<li class="page-item ${pageData.current <= 1 ? 'disabled' : ''}"><a class="page-link bg-dark border-secondary text-light" href="#" onclick="loadBpCompanies(${Math.max(1, pageData.current - 1)}); return false;"><i class="bi bi-chevron-left"></i></a></li>`);
    const pageItems = (window.SES && SES.pagination && typeof SES.pagination.pageRange === 'function')
        ? SES.pagination.pageRange(pageData.current, pageData.pages)
        : Array.from({ length: pageData.pages }, (_, idx) => idx + 1);
    pageItems.forEach(item => {
        if (item === '...') {
            ul.append(`<li class="page-item disabled"><span class="page-link bg-dark border-secondary text-muted">...</span></li>`);
        } else {
            const active = item === pageData.current ? 'active' : '';
            ul.append(`<li class="page-item ${active}"><a class="page-link bg-dark border-secondary text-light" href="#" onclick="loadBpCompanies(${item}); return false;">${item}</a></li>`);
        }
    });
    ul.append(`<li class="page-item ${pageData.current >= pageData.pages ? 'disabled' : ''}"><a class="page-link bg-dark border-secondary text-light" href="#" onclick="loadBpCompanies(${Math.min(pageData.pages, pageData.current + 1)}); return false;"><i class="bi bi-chevron-right"></i></a></li>`);
}

function openBpCompanyModal() {
    $('#bpCompanyForm')[0].reset();
    $('#bpCompanyIdHidden').val('');
    $('#bpCompanyVersionHidden').val('');
    setProvisionalOptionVisible(false);
    $('#bpCompanyModalTitle').text(bpMessage('bpCompany.btn.new', '新規BP登録'));
    loadPrimarySalesUserOptions(null, null).always(function () {
        new bootstrap.Modal('#bpCompanyModal').show();
    });
}

/**
 * 担当営業の選択肢（#1199）。有効な営業ユーザー一覧を入れ、現在値が一覧に
 * 無い場合（退職・無効化等）も現在値を選択肢として残し、編集保存で
 * 意図せず未設定へ落ちないようにする。
 */
function loadPrimarySalesUserOptions(selectedId, selectedName) {
    const select = $('#formPrimarySalesUserId');
    const unassigned = bpMessage('contract.salesRep.unassigned', '担当営業なし（未設定）');
    return $.get('/api/engineers/sales-user-options').then(function (res) {
        select.empty().append(`<option value="">${escapeHtml(unassigned)}</option>`);
        const users = (res && res.code === 200 && Array.isArray(res.data)) ? res.data : [];
        users.forEach(function (u) {
            select.append(`<option value="${u.id}">${escapeHtml(u.realName || u.username || ('#' + u.id))}</option>`);
        });
        if (selectedId != null && select.find(`option[value="${selectedId}"]`).length === 0) {
            select.append(`<option value="${selectedId}">${escapeHtml(selectedName || ('#' + selectedId))}</option>`);
        }
        select.val(selectedId != null ? String(selectedId) : '');
    }, function () {
        // 選択肢が取れなくても現在値だけは残し、保存で消えないようにする
        select.empty().append(`<option value="">${escapeHtml(unassigned)}</option>`);
        if (selectedId != null) {
            select.append(`<option value="${selectedId}">${escapeHtml(selectedName || ('#' + selectedId))}</option>`);
            select.val(String(selectedId));
        }
    });
}

/** 仮登録の区分は新規登録では選ばせず、仮BPの編集時だけ表示する。 */
function setProvisionalOptionVisible(visible) {
    const option = document.getElementById('formEntityTypeProvisional');
    if (option) {
        option.hidden = !visible;
    }
}

/** 基本情報編集（#315）。現在値をモーダルへ入れ、version も保持する。 */
function openBpCompanyEditModal(id) {
    $.ajax({
        url: `/api/bp-companies/${id}`,
        type: 'GET',
        success: function (res) {
            if (res.code !== 200) return;
            const c = res.data;
            $('#bpCompanyForm')[0].reset();
            $('#bpCompanyIdHidden').val(c.id);
            $('#bpCompanyVersionHidden').val(c.version);
            $('#formLegalName').val(c.legalName || '');
            $('#formNameKana').val(c.nameKana || '');
            setProvisionalOptionVisible(c.entityType === 'PROVISIONAL');
            $('#formEntityType').val(c.entityType || 'CORPORATE');
            $('#formCorporateNumber').val(c.corporateNumber || '');
            $('#formInvoiceRegistrationNumber').val(c.invoiceRegistrationNumber || '');
            $('#formInvoiceRegDate').val(c.invoiceRegDate || '');
            $('#formInvoiceCancelDate').val(c.invoiceCancelDate || '');
            $('#formRepresentative').val(c.representative || '');
            $('#formAddress').val(c.address || '');
            $('#formBasicContractName').val(c.basicContractName || '');
            $('#formBasicContractDate').val(c.basicContractDate || '');
            const t = (window.SES && SES.i18n && typeof SES.i18n.t === 'function')
                ? SES.i18n.t('bpCompany.edit.title', 'BP会社編集') : 'BP会社編集';
            $('#bpCompanyModalTitle').text(t);
            loadPrimarySalesUserOptions(c.primarySalesUserId, c.primarySalesUserName).always(function () {
                new bootstrap.Modal('#bpCompanyModal').show();
            });
        }
    });
}

function saveBpCompany() {
    const legalName = $('#formLegalName').val();
    if (!legalName) {
        if (window.Toast) Toast.warning(bpMessage('bpCompany.msg.legalNameRequired', '正式名称を入力してください'));
        return;
    }

    const editId = $('#bpCompanyIdHidden').val();
    const data = {
        legalName: legalName,
        // ひらがなで入れてもカタカナでそろえる（#1810）
        nameKana: String($('#formNameKana').val() || '').replace(/[\u3041-\u3096]/g,
            ch => String.fromCharCode(ch.charCodeAt(0) + 0x60)),
        entityType: $('#formEntityType').val(),
        corporateNumber: $('#formCorporateNumber').val(),
        invoiceRegistrationNumber: $('#formInvoiceRegistrationNumber').val(),
        invoiceRegDate: $('#formInvoiceRegDate').val() || null,
        invoiceCancelDate: $('#formInvoiceCancelDate').val() || null,
        representative: $('#formRepresentative').val(),
        address: $('#formAddress').val(),
        // 担当営業（#1199）。空欄はnullで送り明示クリアとして扱う。
        primarySalesUserId: $('#formPrimarySalesUserId').val()
            ? Number($('#formPrimarySalesUserId').val()) : null,
        // 基本契約（#858 項目7）。空欄は空文字/nullで送り明示クリアとして扱う。
        basicContractName: $('#formBasicContractName').val(),
        basicContractDate: $('#formBasicContractDate').val() || null
    };
    if (editId) {
        // 楽観ロック用。空欄にした任意項目は空文字で送り、サーバー側で
        // 明示クリア（NULL化）として扱う（#315）。
        data.version = Number($('#bpCompanyVersionHidden').val());
    }

    checkBpDuplicateThenSave(data, editId);
}

/**
 * 重複候補があれば警告して確認を取る（#317、R1.5）。
 * 自動統合も登録拒否もせず、確認後にそのまま登録できる。
 * 確認APIが失敗した場合は登録を止めない（警告は補助機能のため）。
 */
function checkBpDuplicateThenSave(data, editId) {
    const excludeId = editId;
    $.ajax({
        url: '/api/bp-companies/duplicate-candidates',
        type: 'GET',
        data: {
            legalName: data.legalName,
            corporateNumber: data.corporateNumber,
            invoiceRegistrationNumber: data.invoiceRegistrationNumber,
            excludeId: excludeId || undefined
        },
        success: function (res) {
            const candidates = (res.code === 200 && Array.isArray(res.data)) ? res.data : [];
            if (candidates.length === 0) {
                submitBpCompany(data, editId);
                return;
            }
            const names = candidates.map(c => escapeHtml(c.legalName)).join('、');
            const t = (key, args, fallback) => (window.SES && SES.i18n && typeof SES.i18n.t === 'function')
                ? SES.i18n.t(key, args, fallback) : fallback;
            Swal.fire({
                title: t('bpCompany.duplicate.title', [], '重複の可能性があります'),
                html: t('bpCompany.duplicate.warning', [names],
                    `同じ正式名称・法人番号・登録番号のBP会社が既にあります: ${names}。このまま登録しますか？`),
                icon: 'warning',
                showCancelButton: true,
                confirmButtonText: t('bpCompany.duplicate.confirm', [], 'このまま登録'),
                cancelButtonText: bpMessage('common.btn.cancel', 'キャンセル')
            }).then((result) => {
                if (result.isConfirmed) {
                    submitBpCompany(data, editId);
                }
            });
        },
        error: function () {
            submitBpCompany(data, editId);
        }
    });
}

function submitBpCompany(data, editId) {
    $.ajax({
        url: editId ? `/api/bp-companies/${editId}` : '/api/bp-companies',
        type: editId ? 'PUT' : 'POST',
        contentType: 'application/json',
        data: JSON.stringify(data),
        headers: { 'X-XSRF-TOKEN': getCsrfToken() },
        success: function (res) {
            if (res.code === 200) {
                bootstrap.Modal.getInstance(document.getElementById('bpCompanyModal')).hide();
                if (editId) {
                    const msg = (window.SES && SES.i18n && typeof SES.i18n.t === 'function')
                        ? SES.i18n.t('bpCompany.msg.updated', 'BP会社情報を更新しました')
                        : 'BP会社情報を更新しました';
                    if (window.Toast) Toast.success(msg);
                } else if (window.Toast) {
                    Toast.success(bpMessage('bpCompany.msg.registered', 'BP会社を登録しました'));
                }
                if ($('#bpCompanyTableBody').length) {
                    loadBpCompanies(1);
                }
                if ($('#bpCompanyId').length && $('#bpCompanyId').val()) {
                    loadBpCompanyDetail($('#bpCompanyId').val());
                }
            }
        }
    });
}

function bpEntityTypeLabel(type) {
    const map = {
        CORPORATE: '法人',
        INDIVIDUAL: '個人事業主',
        FREELANCE: 'フリーランス',
        PROVISIONAL: '仮登録 (未移行)'
    };
    if (!map[type]) {
        return type || '-';
    }
    return bpMessage('bpCompany.entityType.' + type, map[type]);
}

function bpStatusLabel(status) {
    const map = {
        ACTIVE: '取引中',
        INACTIVE: '停止中',
        SUSPENDED: '取引停止',
        DRAFT: '下書き',
        CLOSED: '取引終了'
    };
    if (!map[status]) {
        return status || '-';
    }
    return bpMessage('bpCompany.status.' + status, map[status]);
}

function loadBpCompanyDetail(id) {
    $.ajax({
        url: `/api/bp-companies/${id}`,
        type: 'GET',
        success: function (res) {
            if (res.code !== 200) {
                showBpCompanyNotFound();
                return;
            }
            if (res.code === 200) {
                const c = res.data;
                $('#headerLegalName').text(c.legalName);
                $('#headerEntityType').text(bpEntityTypeLabel(c.entityType));
                $('#headerStatus').text(bpStatusLabel(c.status));
                $('#detailLegalName').text(c.legalName);
                $('#detailNameKana').text(c.nameKana || '-');
                $('#detailCorporateNumber').text(c.corporateNumber || '-');
                $('#detailInvoiceRegistrationNumber').text(c.invoiceRegistrationNumber || '-');
                $('#detailInvoiceRegDate').text(c.invoiceRegDate || '-');
                $('#detailInvoiceCancelDate').text(c.invoiceCancelDate || '-');
                $('#detailRepresentative').text(c.representative || '-');
                $('#detailPrimarySalesUser').text(c.primarySalesUserName || '-');
                $('#detailAddress').text(c.address || '-');
                $('#detailBasicContractName').text(c.basicContractName || '-');
                $('#detailBasicContractDate').text(c.basicContractDate || '-');
                $('#complianceApplicabilitySelect').val(c.complianceApplicability || '');
                $('#complianceNote').val(c.applicabilityNote || '');
                updateBpStatusButton(c.status);
            }
        },
        error: function () {
            // 存在しないID等で「読み込み中」のまま止めない（#570）。
            showBpCompanyNotFound();
        }
    });
}

function showBpCompanyNotFound() {
    $('#headerLegalName').text(bpMessage('bpCompany.detail.notFound', '対象のBP会社が見つかりません'));
    $('#headerEntityType').text('--');
    $('#headerStatus').text('--');
}

/**
 * 取引状態ボタンの表示切替（#314）。
 * 取引中は「取引停止に設定」、取引停止・停止中は「取引を再開」を出す。
 * サーバー側の遷移許可（SUSPENDED/INACTIVE -> ACTIVE）に合わせ、
 * それ以外の状態（統合済み等）ではボタンを出さない。
 */
function updateBpStatusButton(status) {
    const btn = document.getElementById('bpStatusToggleBtn');
    if (!btn) return;
    const label = document.getElementById('bpStatusToggleLabel');
    const icon = document.getElementById('bpStatusToggleIcon');
    const t = (key, fallback) => (window.SES && SES.i18n && typeof SES.i18n.t === 'function')
        ? SES.i18n.t(key, fallback) : fallback;
    if (status === 'ACTIVE') {
        btn.style.display = '';
        btn.className = 'btn btn-outline-danger btn-sm me-2';
        if (icon) icon.className = 'bi bi-slash-circle me-1';
        if (label) label.textContent = t('bpCompany.btn.suspend', '取引停止に設定');
        btn.onclick = function () { toggleBpStatus('SUSPENDED'); };
    } else if (status === 'SUSPENDED' || status === 'INACTIVE') {
        btn.style.display = '';
        btn.className = 'btn btn-outline-success btn-sm me-2';
        if (icon) icon.className = 'bi bi-play-circle me-1';
        if (label) label.textContent = t('bpCompany.btn.resume', '取引を再開');
        btn.onclick = function () { toggleBpStatus('ACTIVE'); };
    } else {
        btn.style.display = 'none';
        btn.onclick = null;
    }
}

/** BP会社を削除する（#1753）。取引の記録がある会社は、サーバーが返す内訳をそのまま窓に出す。 */
function deleteBpCompany() {
    const id = $('#bpCompanyId').val();
    if (!id) return;
    Swal.fire({
        title: bpMessage('common.deleteConfirmTitle', '削除確認'),
        text: bpMessage('bpCompany.delete.confirm', 'このBP会社を削除しますか？取引条件・担当者・銀行口座も見られなくなります。'),
        icon: 'warning',
        showCancelButton: true,
        confirmButtonColor: '#dc3545',
        confirmButtonText: bpMessage('common.delete', '削除'),
        cancelButtonText: bpMessage('common.btn.cancel', 'キャンセル')
    }).then(result => {
        if (!result.isConfirmed) return;
        const showReason = message => Swal.fire({
            icon: 'error',
            title: bpMessage('bpCompany.delete.failed', '削除できませんでした'),
            text: message || '',
            confirmButtonText: bpMessage('common.close', '閉じる')
        });
        $.ajax({ url: `/api/bp-companies/${id}`, type: 'DELETE', headers: { 'X-XSRF-TOKEN': getCsrfToken() } })
            .done(res => {
                if (res.code !== 200) { showReason(res.message); return; }
                window.location.href = '/bp-company';
            })
            .fail(xhr => showReason(xhr && xhr.responseJSON && xhr.responseJSON.message));
    });
}

function toggleBpStatus(targetStatus) {
    const id = $('#bpCompanyId').val();
    if (!id) return;

    // 取引停止は理由・期間が必須（#1142）。固定のダミー理由は送らない。
    // 承認者はサーバー側で実行者（管理者）を記録する。
    const suspending = targetStatus === 'SUSPENDED';
    const today = (window.SES && SES.util && SES.util.getLocalDateString)
        ? SES.util.getLocalDateString(new Date()) : '';
    const html = suspending
        ? '<div class="text-start">'
            + '<label class="form-label" for="bpSuspensionReason">' + escapeHtml(bpMessage('bpCompany.suspension.reason', '停止理由')) + ' *</label>'
            + '<textarea id="bpSuspensionReason" class="form-control mb-2" rows="3" maxlength="500"></textarea>'
            + '<label class="form-label" for="bpSuspensionStart">' + escapeHtml(bpMessage('bpCompany.suspension.startDate', '停止開始日')) + ' *</label>'
            + '<input id="bpSuspensionStart" type="date" class="form-control mb-2" value="' + today + '">'
            + '<label class="form-label" for="bpSuspensionEnd">' + escapeHtml(bpMessage('bpCompany.suspension.endDate', '停止終了日')) + ' *</label>'
            + '<input id="bpSuspensionEnd" type="date" class="form-control">'
            + '</div>'
        : undefined;
    Swal.fire({
        title: bpMessage('bpCompany.statusUpdate.title', 'ステータス更新'),
        text: suspending ? undefined : bpMessageArgs('bpCompany.statusUpdate.confirm', [bpStatusLabel(targetStatus)],
            `取引状況を [${bpStatusLabel(targetStatus)}] に変更しますか？`),
        html: html,
        icon: 'warning',
        showCancelButton: true,
        confirmButtonText: bpMessage('bpCompany.btn.execute', '実行'),
        cancelButtonText: bpMessage('common.btn.cancel', 'キャンセル'),
        preConfirm: function () {
            if (!suspending) return true;
            const reason = document.getElementById('bpSuspensionReason').value.trim();
            const startDate = document.getElementById('bpSuspensionStart').value;
            const endDate = document.getElementById('bpSuspensionEnd').value;
            if (!reason) {
                Swal.showValidationMessage(bpMessage('bpCompany.suspension.reasonRequired', '停止理由を入力してください'));
                return false;
            }
            if (!startDate || !endDate) {
                Swal.showValidationMessage(bpMessage('bpCompany.suspension.periodRequired', '停止期間（開始日・終了日）を入力してください'));
                return false;
            }
            if (endDate < startDate) {
                Swal.showValidationMessage(bpMessage('bpCompany.suspension.periodInvalid', '停止終了日は開始日以降を指定してください'));
                return false;
            }
            return { reason: reason, startDate: startDate, endDate: endDate };
        }
    }).then((result) => {
        if (result.isConfirmed) {
            const payload = suspending
                ? { status: targetStatus, reason: result.value.reason, startDate: result.value.startDate, endDate: result.value.endDate }
                : { status: targetStatus };
            $.ajax({
                url: `/api/bp-companies/${id}/status`,
                type: 'PUT',
                contentType: 'application/json',
                data: JSON.stringify(payload),
                headers: { 'X-XSRF-TOKEN': getCsrfToken() },
                success: function(res) {
                    if (res.code === 200) {
                        if (window.Toast) Toast.success(bpMessage('bpCompany.msg.statusUpdated', 'ステータスを更新しました'));
                        loadBpCompanyDetail(id);
                    } else if (window.Toast) {
                        Toast.error(res.message || bpMessage('bpCompany.msg.statusUpdateFailed', 'ステータスを更新できませんでした'));
                    }
                },
                error: function(xhr) {
                    if (window.Toast) Toast.error((xhr.responseJSON && xhr.responseJSON.message)
                        || bpMessage('bpCompany.msg.statusUpdateFailed', 'ステータスを更新できませんでした'));
                }
            });
        }
    });
}

function loadBankAccounts() {
    const id = $('#bpCompanyId').val();
    if (!id) return;

    $.ajax({
        url: `/api/bp-companies/${id}/bank-accounts`,
        type: 'GET',
        success: function (res) {
            if (res.code === 200) {
                const tbody = $('#bankTableBody');
                tbody.empty();
                if (res.data.length === 0) {
                    tbody.append(`<tr><td colspan="7" class="text-center text-muted py-3">${escapeHtml(bpMessage('bpCompany.bank.empty', '登録された口座はありません'))}</td></tr>`);
                    return;
                }
                // 承認詳細からの遷移（#746）: bankAccountId の口座行を強調する。
                const highlightBankAccountId = new URLSearchParams(window.location.search).get('bankAccountId');
                res.data.forEach(b => {
                    const highlighted = highlightBankAccountId && String(b.id) === highlightBankAccountId;
                    tbody.append(`
                        <tr class="border-secondary${highlighted ? ' table-warning' : ''}" data-bank-account-id="${b.id}">
                            <td>${escapeHtml(b.bankName || '')} ${escapeHtml(b.branchName || '')}</td>
                            <td>${escapeHtml(bpBankAccountTypeLabel(b.accountType))}</td>
                            <td>${escapeHtml(b.accountHolder || '')}</td>
                            <td class="fw-bold text-info">${escapeHtml(b.maskedLabel)}</td>
                            <td>${escapeHtml(bpBankPeriodLabel(b))}</td>
                            <td><span class="badge ${bpBankApprovalBadgeClass(b.approvalStatus)}">${escapeHtml(bpBankApprovalLabel(b.approvalStatus))}</span></td>
                            <td class="text-end text-nowrap">${b.approvalStatus === 'PENDING' ? `
                                ${b.selfRegistered
                                    ? `<span class="small text-muted me-1">${escapeHtml(bpMessage('bpCompany.bank.waitingOther', '別の管理者の承認待ち'))}</span>`
                                    : `<button type="button" class="btn btn-sm btn-outline-success me-1" onclick="decideBankAccount(${b.id}, true)">${escapeHtml(bpMessage('bpCompany.bank.approve', '承認'))}</button>`}
                                <button type="button" class="btn btn-sm btn-outline-danger" onclick="decideBankAccount(${b.id}, false)">${escapeHtml(bpMessage('bpCompany.bank.reject', '却下'))}</button>` : ''}</td>
                        </tr>
                    `);
                });
            }
        }
    });
}

/** 口座種別の表示名（#569/#571）。未知の値は内部コードのまま出さず「その他」にする。 */
function bpBankAccountTypeLabel(accountType) {
    const map = { ORDINARY: '普通', CURRENT: '当座' };
    if (!map[accountType]) {
        return bpMessage('bpCompany.bankAccount.type.other', 'その他');
    }
    return bpMessage('bpCompany.bankAccount.type.' + accountType, map[accountType]);
}

/** 承認状態の表示名（#569/#571）。 */
// 使い始めた日のうちに別の口座へ替わった口座は、終わりの日が始まりの日より前になる。
// 逆向きの期間をそのまま出さず、使われなかったことを示す（#1268）。
function bpBankPeriodLabel(account) {
    if (account.validFrom && account.validTo && account.validTo < account.validFrom) {
        return bpMessage('bpCompany.bank.neverUsed', '使用期間なし（同じ日に変更）');
    }
    return `${account.validFrom || ''} ～ ${account.validTo || bpMessage('bpCompany.bank.noExpiry', '無期限')}`;
}

function bpBankApprovalLabel(approvalStatus) {
    const map = { PENDING: '承認待ち', APPROVED: '承認済', REJECTED: '却下' };
    if (!map[approvalStatus]) {
        return bpMessage('bpCompany.bankAccount.approval.unknown', '状態不明');
    }
    return bpMessage('bpCompany.bankAccount.approval.' + approvalStatus, map[approvalStatus]);
}

/** 承認状態に応じたバッジ色（#569/#571。承認待ちを緑にしない）。 */
function bpBankApprovalBadgeClass(approvalStatus) {
    const map = { PENDING: 'bg-warning text-dark', APPROVED: 'bg-success', REJECTED: 'bg-danger' };
    return map[approvalStatus] || 'bg-secondary';
}

function openAddBankModal() {
    Swal.fire({
        title: bpMessage('bpCompany.bank.addTitle', '口座情報の追加'),
        html:
            `<input id="swalBankName" maxlength="100" class="swal2-input" placeholder="${escapeHtml(bpMessage('bpCompany.bank.bankName', '金融機関名'))}">` +
            `<input id="swalBranchName" maxlength="100" class="swal2-input" placeholder="${escapeHtml(bpMessage('bpCompany.bank.branchName', '支店名'))}">` +
            `<select id="swalAccountType" class="swal2-input">
                <option value="ORDINARY">${escapeHtml(bpMessage('bpCompany.bankAccount.type.ORDINARY', '普通'))}</option>
                <option value="CURRENT">${escapeHtml(bpMessage('bpCompany.bankAccount.type.CURRENT', '当座'))}</option>
            </select>` +
            `<input id="swalAccountNumber" maxlength="100" class="swal2-input" placeholder="${escapeHtml(bpMessage('bpCompany.bank.accountNumber', '口座番号'))}">` +
            `<input id="swalAccountHolder" maxlength="100" class="swal2-input" placeholder="${escapeHtml(bpMessage('bpCompany.bank.col.holder', '口座名義'))}">` +
            `<label class="d-block text-start small mt-2">${escapeHtml(bpMessage('bpCompany.bank.validFrom', '有効期間（開始）'))}<input id="swalValidFrom" type="date" class="swal2-input mt-1"></label>` +
            `<label class="d-block text-start small">${escapeHtml(bpMessage('bpCompany.bank.validTo', '有効期間（終了・空欄は無期限）'))}<input id="swalValidTo" type="date" class="swal2-input mt-1"></label>` +
            `<p class="small text-muted text-start mt-2">${escapeHtml(bpMessage('bpCompany.bank.pendingNote', '登録直後は「承認待ち」になります。登録した人とは別の管理者が一覧で承認するまで、支払には使えません。'))}</p>`,
        focusConfirm: false,
        showCancelButton: true,
        confirmButtonText: bpMessage('common.register', '登録'),
        cancelButtonText: bpMessage('common.cancel', 'キャンセル'),
        preConfirm: () => {
            const text = id => String($(id).val() || '').trim();
            const required = ['#swalBankName', '#swalBranchName', '#swalAccountNumber', '#swalAccountHolder'];
            if (required.some(id => !text(id))) {
                Swal.showValidationMessage(bpMessage('bpCompany.bank.requiredFields', '金融機関名・支店名・口座番号・口座名義を入力してください'));
                return false;
            }
            return {
                bankName: text('#swalBankName'),
                branchName: text('#swalBranchName'),
                accountType: $('#swalAccountType').val(),
                accountNumber: text('#swalAccountNumber'),
                accountHolder: text('#swalAccountHolder'),
                validFrom: $('#swalValidFrom').val() || null,
                validTo: $('#swalValidTo').val() || null
            };
        }
    }).then((result) => {
        if (result.isConfirmed && result.value) {
            const id = $('#bpCompanyId').val();
            $.ajax({
                url: `/api/bp-companies/${id}/bank-accounts`,
                type: 'POST',
                contentType: 'application/json',
                data: JSON.stringify(result.value),
                headers: { 'X-XSRF-TOKEN': getCsrfToken() },
                success: function(res) {
                    if (res.code === 200) {
                        if (window.Toast) Toast.success(bpMessage('bpCompany.msg.bankRegisteredPending', '口座を登録しました（承認待ち）。別の管理者に承認を依頼してください'));
                        loadBankAccounts();
                    } else if (window.Toast) {
                        Toast.error(res.message || bpMessage('common.msg.saveFail', '保存に失敗しました'));
                    }
                }
            });
        }
    });
}

/**
 * 承認待ち口座の承認・却下（#1069）。承認APIはあったが画面から呼んでおらず、
 * 管理者が追加した口座が承認待ちのまま支払の会計連携を止めていた。
 * 間違えて追加した口座は却下で解消できる（却下は支払連携を止めない）。
 */
function decideBankAccount(accountId, approved) {
    const id = $('#bpCompanyId').val();
    if (!id || !accountId) return;
    Swal.fire({
        title: bpMessage(approved ? 'bpCompany.bank.approve' : 'bpCompany.bank.reject', approved ? '承認' : '却下'),
        text: bpMessage(approved ? 'bpCompany.bank.approveConfirm' : 'bpCompany.bank.rejectConfirm',
            approved ? 'この口座を承認して支払に使えるようにしますか？' : 'この口座を却下しますか？'),
        icon: 'warning',
        showCancelButton: true,
        confirmButtonText: bpMessage(approved ? 'bpCompany.bank.approve' : 'bpCompany.bank.reject', approved ? '承認' : '却下'),
        cancelButtonText: bpMessage('common.cancel', 'キャンセル')
    }).then((result) => {
        if (!result.isConfirmed) return;
        $.ajax({
            url: `/api/bp-companies/${id}/bank-accounts/${accountId}/approval`,
            type: 'PUT',
            contentType: 'application/json',
            data: JSON.stringify({ approved: approved }),
            headers: { 'X-XSRF-TOKEN': getCsrfToken() },
            success: function (res) {
                if (res.code === 200) {
                    if (window.Toast) Toast.success(bpMessage(
                        approved ? 'bpCompany.msg.bankApproved' : 'bpCompany.msg.bankRejected',
                        approved ? '口座を承認しました' : '口座を却下しました'));
                    loadBankAccounts();
                }
            }
        });
    });
}

/** 締め日・支払日の選択肢（1〜30日＋末日=31）を用意する（#1658）。 */
function fillTermsDayOptions(selectId, selected) {
    const select = document.getElementById(selectId);
    if (!select) return;
    if (!select.options.length) {
        for (let day = 1; day <= 30; day++) {
            const opt = document.createElement('option');
            opt.value = String(day);
            opt.textContent = bpMessageArgs('bpCompany.terms.dayOfMonth', [day], `${day}日`);
            select.appendChild(opt);
        }
        const eom = document.createElement('option');
        eom.value = '31';
        eom.textContent = bpMessage('bpCompany.terms.monthEnd', '末日');
        select.appendChild(eom);
    }
    if (selected != null) select.value = String(selected);
}

function termsDayLabel(day) {
    if (day == null) return '-';
    // 31 が末日（30日は30日のまま。2月は月末に丸められる）。
    return day === 31
        ? bpMessage('bpCompany.terms.monthEnd', '末日')
        : bpMessageArgs('bpCompany.terms.dayOfMonth', [day], `${day}日`);
}

/** 支払月の選択肢に3〜12ヶ月後を足す（現行条件が翌々月より先でも初期値が消えない。#1658）。 */
function fillTermsMonthOptions() {
    const select = document.getElementById('termsPaymentMonthInput');
    if (!select || select.options.length > 3) return;
    for (let offset = 3; offset <= 12; offset++) {
        const opt = document.createElement('option');
        opt.value = String(offset);
        opt.textContent = bpMessageArgs('bpCompany.terms.monthsLater', [offset], `${offset}ヶ月後`);
        select.appendChild(opt);
    }
}

function termsPaymentMonthLabel(offset) {
    if (offset == null) return '-';
    if (offset === 0) return bpMessage('bpCompany.terms.sameMonth', '当月');
    if (offset === 1) return bpMessage('bpCompany.terms.nextMonth', '翌月');
    if (offset === 2) return bpMessage('bpCompany.terms.monthAfterNext', '翌々月');
    return bpMessageArgs('bpCompany.terms.monthsLater', [offset], `${offset}ヶ月後`);
}

/**
 * 受注者(BP)負担を選んだときの案内（#1658）。文言はテンプレート側で
 * th:text 表示済みのため、ここでは表示切替だけを行う。承認を記録する画面・APIが無い現状では、このまま
 * 保存すると契約開始とBP発注が止まる旨を案内する。
 */
function updateTermsFeeBearerHint() {
    const wrap = document.getElementById('termsFeeBearerPayeeHintWrap');
    if (!wrap) return;
    wrap.classList.toggle('d-none', $('#termsFeeBearerInput').val() !== 'PAYEE');
}

function loadTerms() {
    const id = $('#bpCompanyId').val();
    if (!id) return;
    fillTermsDayOptions('termsClosingDayInput', 31);
    fillTermsDayOptions('termsPaymentDayInput', 31);
    fillTermsMonthOptions();
    const feeBearerInput = document.getElementById('termsFeeBearerInput');
    if (feeBearerInput) feeBearerInput.onchange = updateTermsFeeBearerHint;
    updateTermsFeeBearerHint();
    const fromInput = document.getElementById('termsEffectiveFrom');
    if (fromInput && !fromInput.value) {
        fromInput.value = new Date().toLocaleDateString('sv-SE');
    }

    $.ajax({
        url: `/api/bp-companies/${id}/terms/active`,
        type: 'GET',
        success: function (res) {
            const t = res.code === 200 ? res.data : null;
            if (!t) {
                $('#termsClosingDay, #termsPaymentMonth, #termsPaymentDay, #termsFeeBearer')
                    .text(bpMessage('bpCompany.terms.notRegistered', '未登録'));
                $('#termsEffectivePeriod').text('-');
                updateTermsFeeBearerHint();
                return;
            }
            $('#termsClosingDay').text(termsDayLabel(t.closingDay));
            $('#termsPaymentMonth').text(termsPaymentMonthLabel(t.paymentMonthOffset));
            $('#termsPaymentDay').text(termsDayLabel(t.paymentDay));
            const feeBearer = t.feeBearer ? String(t.feeBearer).toUpperCase() : null;
            $('#termsFeeBearer').text(feeBearer === 'PAYEE'
                ? bpMessage('bpCompany.terms.feeBearerPayee', '受注者(BP)負担')
                : bpMessage('bpCompany.terms.feeBearerPayer', '発注者負担'));
            $('#termsEffectivePeriod').text((t.effectiveFrom || '-')
                + ' ～ ' + (t.effectiveTo || bpMessage('bpCompany.bank.noExpiry', '無期限')));
            // 変更フォームの初期値は現行条件（有効開始日は今日のまま、新条件として登録する）。
            fillTermsDayOptions('termsClosingDayInput', t.closingDay);
            fillTermsDayOptions('termsPaymentDayInput', t.paymentDay);
            if (t.paymentMonthOffset != null) $('#termsPaymentMonthInput').val(String(t.paymentMonthOffset));
            if (feeBearer) $('#termsFeeBearerInput').val(feeBearer);
            updateTermsFeeBearerHint();
        }
    });
}

/** 取引条件の登録・変更（#1658）。POST /api/bp-companies/{id}/terms を呼ぶ。 */
function saveTerms() {
    const id = $('#bpCompanyId').val();
    if (!id) return;
    const effectiveFrom = $('#termsEffectiveFrom').val();
    const effectiveTo = $('#termsEffectiveTo').val();
    if (!effectiveFrom) {
        if (window.Toast) Toast.warning(bpMessage('bpCompany.terms.effectiveFromRequired', '有効開始日を入力してください'));
        return;
    }
    if (effectiveTo && effectiveTo < effectiveFrom) {
        if (window.Toast) Toast.warning(bpMessage('bpCompany.terms.periodInvalid', '有効終了日は有効開始日以降を指定してください'));
        return;
    }
    const data = {
        effectiveFrom: effectiveFrom,
        effectiveTo: effectiveTo || null,
        closingDay: Number($('#termsClosingDayInput').val()),
        paymentMonthOffset: Number($('#termsPaymentMonthInput').val()),
        paymentDay: Number($('#termsPaymentDayInput').val()),
        feeBearer: $('#termsFeeBearerInput').val(),
        paymentMethod: 'BANK_TRANSFER'
    };
    const btn = document.getElementById('termsSaveBtn');
    if (btn) btn.disabled = true;
    $.ajax({
        url: `/api/bp-companies/${id}/terms`,
        type: 'POST',
        contentType: 'application/json',
        data: JSON.stringify(data),
        headers: { 'X-XSRF-TOKEN': getCsrfToken() },
        success: function (res) {
            if (res.code === 200) {
                if (window.Toast) {
                    // 先日付の条件は現行表示にまだ出ないため、保存できたことと
                    // 適用開始日を案内する（#1658）。
                    const today = new Date().toLocaleDateString('sv-SE');
                    Toast.success(effectiveFrom > today
                        ? bpMessageArgs('bpCompany.terms.futureEffectiveSaved', [effectiveFrom],
                            `取引条件を保存しました。${effectiveFrom}から適用されるため、現在の表示は変わりません。`)
                        : bpMessage('bpCompany.msg.termsSaved', '取引条件を保存しました'));
                }
                loadTerms();
            } else if (window.Toast) {
                Toast.error(res.message || bpMessage('bpCompany.msg.termsSaveFailed', '取引条件を保存できませんでした'));
            }
        },
        error: function (xhr) {
            const res = xhr.responseJSON || {};
            if (window.Toast) Toast.error(res.message || bpMessage('bpCompany.msg.termsSaveFailed', '取引条件を保存できませんでした'));
        },
        complete: function () {
            if (btn) btn.disabled = false;
        }
    });
}

function saveComplianceApplicability() {
    const id = $('#bpCompanyId').val();
    const data = {
        applicability: $('#complianceApplicabilitySelect').val(),
        note: $('#complianceNote').val()
    };

    $.ajax({
        url: `/api/bp-companies/${id}/compliance-applicability`,
        type: 'PUT',
        contentType: 'application/json',
        data: JSON.stringify(data),
        headers: { 'X-XSRF-TOKEN': getCsrfToken() },
        success: function (res) {
            if (res.code === 200) {
                if (window.Toast) Toast.success(bpMessage('bpCompany.msg.complianceUpdated', '法適用判定を更新しました'));
            }
        }
    });
}

/** 通知の対象だけの表示をやめる（検索・リセットした時）。 */
function clearBpCompanyRisk() {
    if (!bpCompanyRisk) return;
    bpCompanyRisk = '';
    const notice = document.getElementById('focus-target-notice');
    if (notice) notice.remove();
}

function searchBpCompanies() {
    clearBpCompanyRisk();
    loadBpCompanies(1);
}

function resetSearch() {
    $('#searchForm')[0].reset();
    clearBpCompanyRisk();
    loadBpCompanies(1);
}

function getCsrfToken() {
    if (window.SES && window.SES.csrf && window.SES.csrf.token) {
        return window.SES.csrf.token();
    }
    const match = document.cookie.match(new RegExp('(^| )XSRF-TOKEN=([^;]+)'));
    return match ? match[2] : '';
}

function escapeHtml(str) {
    if (!str) return '';
    return String(str).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');
}

/** 価格協議記録の一覧（#858 項目14）。協議日時・相手・内容・結果・記録者を出す。 */
function loadPriceNegotiations() {
    const id = $('#bpCompanyId').val();
    if (!id) return;
    $.ajax({
        url: `/api/bp-companies/${id}/price-negotiations`,
        type: 'GET',
        success: function (res) {
            if (res.code !== 200) return;
            const tbody = $('#negotiationTableBody');
            tbody.empty();
            if (!res.data || res.data.length === 0) {
                tbody.append(`<tr><td colspan="10" class="text-center text-muted py-3">${escapeHtml(bpMessage('bpCompany.negotiation.empty', '価格協議の記録はまだありません'))}</td></tr>`);
                return;
            }
            res.data.forEach(n => {
                const when = n.negotiatedAt ? String(n.negotiatedAt).replace('T', ' ').slice(0, 16) : (n.requestedAt || '-');
                const amount = v => v != null ? Number(v).toLocaleString() : '-';
                const canRespond = n.status === 'REQUESTED' || n.status === 'RESPONDED';
                tbody.append(`
                    <tr class="border-secondary">
                        <td class="text-nowrap">${escapeHtml(when)}</td>
                        <td>${escapeHtml(n.counterpartName || '-')}</td>
                        <td class="text-end">${amount(n.currentAmount)}</td>
                        <td class="text-end">${amount(n.requestedAmount)}</td>
                        <td class="text-end">${amount(n.agreedAmount)}</td>
                        <td>${escapeHtml(bpNegotiationStatusLabel(n.status))}</td>
                        <td>${escapeHtml(n.summary || '-')}</td>
                        <td>${escapeHtml(n.resultSummary || '-')}</td>
                        <td>${escapeHtml(n.recordedByName || n.recordedBy || '-')}</td>
                        <td>${canRespond ? `<button type="button" class="btn btn-outline-primary btn-sm" onclick="openRespondNegotiationModal(${n.id})">${escapeHtml(bpMessage('bpCompany.negotiation.btn.respond', '回答・結果を記録'))}</button>` : ''}</td>
                    </tr>`);
            });
        }
    });
}

function bpNegotiationStatusLabel(status) {
    const map = { REQUESTED: '要請中', RESPONDED: '回答あり', AGREED: '合意', REJECTED: '不合意' };
    return bpMessage('bpCompany.negotiation.status.' + status, map[status] || status || '-');
}

function openAddNegotiationModal() {
    $('#negotiationForm')[0].reset();
    bootstrap.Modal.getOrCreateInstance(document.getElementById('negotiationModal')).show();
}

function savePriceNegotiation() {
    const id = $('#bpCompanyId').val();
    const negotiatedAt = $('#negotiatedAt').val();
    const data = {
        negotiatedAt: negotiatedAt ? negotiatedAt + ':00' : null,
        counterpartName: $('#negotiationCounterpartName').val(),
        currentAmount: $('#negotiationCurrentAmount').val() ? Number($('#negotiationCurrentAmount').val()) : null,
        requestedAmount: $('#negotiationRequestedAmount').val() ? Number($('#negotiationRequestedAmount').val()) : null,
        summary: $('#negotiationSummary').val()
    };
    $.ajax({
        url: `/api/bp-companies/${id}/price-negotiations`,
        type: 'POST',
        contentType: 'application/json',
        data: JSON.stringify(data),
        headers: { 'X-XSRF-TOKEN': getCsrfToken() },
        success: function (res) {
            if (res.code === 200) {
                bootstrap.Modal.getInstance(document.getElementById('negotiationModal')).hide();
                loadPriceNegotiations();
            } else if (window.Toast) {
                Toast.error(res.message || '');
            }
        },
        error: function (xhr) {
            if (window.Toast) Toast.error((xhr.responseJSON && xhr.responseJSON.message) || '');
        }
    });
}

function openRespondNegotiationModal(negotiationId) {
    $('#negotiationRespondForm')[0].reset();
    $('#negotiationRespondId').val(negotiationId);
    bootstrap.Modal.getOrCreateInstance(document.getElementById('negotiationRespondModal')).show();
}

function saveNegotiationResponse() {
    const id = $('#bpCompanyId').val();
    const negotiationId = $('#negotiationRespondId').val();
    const data = {
        status: $('#negotiationRespondStatus').val(),
        agreedAmount: $('#negotiationAgreedAmount').val() ? Number($('#negotiationAgreedAmount').val()) : null,
        resultSummary: $('#negotiationResultSummary').val() || null
    };
    $.ajax({
        url: `/api/bp-companies/${id}/price-negotiations/${negotiationId}/respond`,
        type: 'POST',
        contentType: 'application/json',
        data: JSON.stringify(data),
        headers: { 'X-XSRF-TOKEN': getCsrfToken() },
        success: function (res) {
            if (res.code === 200) {
                bootstrap.Modal.getInstance(document.getElementById('negotiationRespondModal')).hide();
                loadPriceNegotiations();
            } else if (window.Toast) {
                Toast.error(res.message || '');
            }
        },
        error: function (xhr) {
            if (window.Toast) Toast.error((xhr.responseJSON && xhr.responseJSON.message) || '');
        }
    });
}
