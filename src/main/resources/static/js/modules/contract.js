let optionsPromise = null;
let contractCurrentPage = 1;
let contractPageSize = 20;
let contractLastPage = 1;

// 権限の無い操作のボタンは出さない（#1782）。サーバー側の403は変えない。
function canWriteContract(operation) {
    const permission = $('#contract-write-permission');
    if (!permission.length) return true;
    // 許可が1つも無い時、Thymeleaf は値が空の属性ごと出さない。属性が無いのは「全て不可」（#1822）。
    return (permission.attr('data-actions') || '').split(',').includes(operation);
}

$(document).ready(function() {
    $('#searchForm').on('submit', function(event) {
        event.preventDefault();
        applyContractFilters();
    });
    // 検収不要（未チェック）時に理由入力を表示（R3.3 / R09-P1-01）
    $('#cont-acceptanceRequired').on('change', function() {
        $('#cont-exemption-reason-wrap').toggle($(this).is(':checked') === false);
    });
    $('#contract-page-size').on('change', function() {
        contractPageSize = Number($(this).val()) || 20;
        loadContracts(1);
    });

    loadSelectOptions().then(() => {
        const urlParams = new URLSearchParams(window.location.search);

        const customerId = urlParams.get('customerId');
        // f.*（#1238の復元）がある項目は素パラメータで上書きしない（以下同様）
        if (customerId && !urlParams.has('f.customerId')) {
            $('#search-customerId').val(customerId);
        }

        const salesUserId = urlParams.get('salesUserId');
        if (salesUserId && !urlParams.has('f.salesUserId')) {
            $('#search-salesUserId').val(salesUserId);
        }

        // ダッシュボード「すべて見る」等からの期間・ステータス絞り込みを復元する
        const status = urlParams.get('status');
        if (status && !urlParams.has('f.status')) {
            $('#searchForm [name="status"]').val(status);
        }
        const endDateFrom = urlParams.get('endDateFrom');
        if (endDateFrom && !urlParams.has('f.endDateFrom')) {
            $('#searchForm [name="endDateFrom"]').val(endDateFrom);
        }
        const endDateTo = urlParams.get('endDateTo');
        if (endDateTo && !urlParams.has('f.endDateTo')) {
            $('#searchForm [name="endDateTo"]').val(endDateTo);
        }

        loadContracts(SES.listState.page());
        // #320: ヘッダー「契約を作成」から来たら作成モーダルを開く（選択肢読込後）
        if (SES.util.consumeNewActionParam() && canWriteContract('create')) {
            openNewContract();
        }
    }).catch(err => {
        console.error("Failed to load options", err);
        loadContracts(SES.listState.page());
        if (SES.util.consumeNewActionParam() && canWriteContract('create')) {
            openNewContract();
        }
    });
});

// サーバの ContractServiceImpl.ALLOWED_STATUS_TRANSITIONS の複製(唯一の権威はサーバ側)。
// 遷移可否の最終検証はサーバが行う。ここはUI表示用のため、サーバ側を変更したら本定義も追随すること。
// 値はDB格納の日本語ステータスそのまま送る。
const STATUS_TRANSITIONS = {
    '準備中': ['稼動中', '解約'],
    '稼動中': ['終了', '解約']
};

const CONTRACT_TYPE_KEYS = {
    '準委任': 'contract.contractType.quasiMandate',
    '請負': 'contract.contractType.contract',
    '派遣': 'contract.contractType.dispatch'
};

// DBの日本語種別は値として保ち、表示だけモーダル・詳細と同じ文言キーへ変換する（#671）。
// 未設定は従来どおり準委任、未知の値は隠さずそのまま出す。
function contractTypeLabel(contractType) {
    if (!contractType) return SES.i18n.t('js.contract.type.quasi');
    const key = CONTRACT_TYPE_KEYS[contractType];
    return key ? SES.i18n.t(key, contractType) : contractType;
}

function statusLabel(status) {
    switch (status) {
        case '準備中': return SES.i18n.t('contract.status.preparing');
        case '稼動中': return SES.i18n.t('contract.status.active');
        case '終了': return SES.i18n.t('contract.status.ended');
        case '解約': return SES.i18n.t('contract.status.cancelled');
        default: return status;
    }
}

function applyContractFilters() {
    loadContracts(1);
}

function loadContracts(page = contractCurrentPage) {
    const requestedPage = Math.max(1, Number(page) || 1);
    $('#contract-table-body').html('<tr><td colspan="8" class="text-center text-muted py-4"><div class="spinner-border spinner-border-sm me-2"></div>' + SES.i18n.t('js.common.loading') + '</td></tr>');

    // 期間が逆のときは、通信エラーではなく理由を表に出す（#1819）
    const endFrom = $('#searchForm [name="endDateFrom"]').val();
    const endTo = $('#searchForm [name="endDateTo"]').val();
    if (endFrom && endTo && endTo < endFrom) {
        const reason = SES.i18n.t('validation.dateRange');
        Toast.error(reason);
        $('#contract-table-body').html(`<tr><td colspan="8" class="text-center text-muted py-4">${SES.escapeHtml(reason)}</td></tr>`);
        $('#contract-pagination').empty();
        return;
    }

    const salesVal = $('#search-salesUserId').val();
    const params = {
        current: requestedPage,
        size: contractPageSize,
        status: $('#searchForm [name="status"]').val(),
        customerId: $('#search-customerId').val(),
        // 'none' = 担当営業未設定(sales_user_id IS NULL)での絞り込み
        salesUserId: salesVal === 'none' ? null : salesVal,
        salesUnassigned: salesVal === 'none' ? true : null,
        contractNo: $('#searchForm [name="contractNo"]').val(),
        endDateFrom: $('#searchForm [name="endDateFrom"]').val(),
        endDateTo: $('#searchForm [name="endDateTo"]').val()
    };

    $.ajax({
        url: '/api/contracts',
        method: 'GET',
        data: params,
        success: function(res) {
            if (res.code === 200 && res.data) {
                const pageData = res.data;
                const records = pageData.records || pageData;
                const total = Number(pageData.total != null ? pageData.total : records.length);
                const responseSize = Number(pageData.size) || contractPageSize;
                const totalPages = Math.max(1, Number(pageData.pages) || Math.ceil(total / responseSize));

                // 削除等で最終ページが消滅した場合だけ、直前の有効ページへ補正する。
                if (records.length === 0 && total > 0 && requestedPage > totalPages) {
                    loadContracts(totalPages);
                    return;
                }

                contractCurrentPage = Math.max(1, Number(pageData.current) || requestedPage);
                contractPageSize = responseSize;
                contractLastPage = totalPages;
                $('#contract-page-size').val(String(contractPageSize));
                renderContracts(records);
                renderContractPagination(pageData);
            } else {
                Toast.error(SES.i18n.t('js.common.error_fetch'));
                $('#contract-table-body').html(`<tr><td colspan="8" class="text-center text-muted py-4">${SES.i18n.t('js.common.error_fetch')}</td></tr>`);
            }
        },
        error: function(err) {
            console.error(err);
            if (!err || !err.status) {
                Toast.error(SES.i18n.t('js.common.error_network'));
            }
            // 応答がある失敗はサーバーの理由を出し、通信が切れた時だけ通信エラーにする
            const message = err && err.responseJSON && err.responseJSON.message
                ? err.responseJSON.message : SES.i18n.t('js.common.error_network');
            $('#contract-table-body').html(`<tr><td colspan="8" class="text-center text-muted py-4">${SES.escapeHtml(message)}</td></tr>`);
        }
    });
}

function goToContractPage(page) {
    const target = Number(page);
    if (Number.isInteger(target) && target >= 1 && target <= contractLastPage && target !== contractCurrentPage) {
        loadContracts(target);
    }
}

function renderContractPagination(pageData) {
    const total = Number(pageData.total) || 0;
    const size = Number(pageData.size) || contractPageSize;
    const current = Math.max(1, Number(pageData.current) || contractCurrentPage);
    const pages = Math.max(1, Number(pageData.pages) || Math.ceil(total / size));
    const start = total === 0 ? 0 : (current - 1) * size + 1;
    const end = total === 0 ? 0 : Math.min(current * size, total);

    $('#contract-page-info').text(total === 0
        ? SES.i18n.t('common.page.totalZero')
        : SES.i18n.t('common.page.info', [total, start, end]));
    $('#contract-page-position').text(`${current} / ${pages}`);

    const pagination = $('#contract-pagination');
    pagination.empty();
    pagination.append(contractPageButton(current - 1, SES.i18n.t('common.page.prev'), current <= 1));

    const visiblePages = [];
    for (let i = 1; i <= pages; i++) {
        if (i === 1 || i === pages || Math.abs(i - current) <= 2) {
            visiblePages.push(i);
        }
    }
    let previous = 0;
    visiblePages.forEach(function(pageNumber) {
        if (previous !== 0 && pageNumber - previous > 1) {
            pagination.append('<li class="page-item disabled"><span class="page-link bg-dark border-secondary text-muted">…</span></li>');
        }
        pagination.append(contractPageButton(pageNumber, String(pageNumber), false, pageNumber === current));
        previous = pageNumber;
    });

    pagination.append(contractPageButton(current + 1, SES.i18n.t('common.page.next'), current >= pages));
}

function contractPageButton(page, label, disabled, active) {
    const stateClass = active ? ' active' : (disabled ? ' disabled' : '');
    const currentAttr = active ? ' aria-current="page"' : '';
    const disabledAttr = disabled ? ' disabled aria-disabled="true"' : '';
    return `<li class="page-item${stateClass}"${currentAttr}>
        <button type="button" class="page-link bg-dark border-secondary text-light" onclick="goToContractPage(${page})"${disabledAttr}>${SES.escapeHtml(label)}</button>
    </li>`;
}

function loadSelectOptions() {
    if (!optionsPromise) {
        const p1 = $.get('/api/engineers/options').then(res => {
            if(res.code === 200 && res.data) {
                const select = $('#cont-engineerId');
                select.empty().append(`<option value="">${SES.i18n.t('proposal.engineer.select')}</option>`);
                res.data.forEach(e => select.append(`<option value="${e.id}">${SES.escapeHtml(e.name)}</option>`));
            }
        });
        const p2 = $.get('/api/projects/options').then(res => {
            if(res.code === 200 && res.data) {
                const select = $('#cont-projectId');
                select.empty().append(`<option value="">${SES.i18n.t('proposal.project.select')}</option>`);
                res.data.forEach(p => select.append(`<option value="${p.id}">${SES.escapeHtml(p.name)}</option>`));
            }
        });
        const p3 = $.get('/api/customers/options').then(res => {
            if(res.code === 200 && res.data) {
                const select = $('#cont-customerId');
                const searchSelect = $('#search-customerId');
                select.empty().append(`<option value="">${SES.i18n.t('contract.customer.select')}</option>`);
                searchSelect.empty().append(`<option value="">${SES.i18n.t('contract.customer.filter')}</option>`);
                res.data.forEach(c => {
                    select.append(`<option value="${c.id}">${SES.escapeHtml(c.name)}</option>`);
                    searchSelect.append(`<option value="${c.id}">${SES.escapeHtml(c.name)}</option>`);
                });
            }
        });
        // 原価部門の選択肢。組織スコープはAPI側で適用済み。
        $.get('/api/autocomplete/cost-centers').done(res => {
            if (res.code !== 200) return;
            const current = $('#cont-costCenterId').val();
            $('#cont-costCenterId').html('<option value="">—</option>' + (res.data || []).map(item =>
                `<option value="${item.id}">${SES.escapeHtml(item.code + ' ' + item.name)}</option>`).join(''));
            if (current) { $('#cont-costCenterId').val(current); }
        });
        const p4 = $.get('/api/engineers/sales-user-options').then(res => {
            if(res.code === 200 && res.data) {
                const select = $('#cont-salesUserId');
                const searchSelect = $('#search-salesUserId');
                const currentSalesVal = select.val();
                select.empty().append(`<option value="">${SES.i18n.t('contract.salesRep.select')}</option>`);
                searchSelect.empty().append(`<option value="">${SES.i18n.t('contract.salesRep.filter')}</option>`);
                searchSelect.append(`<option value="none">${SES.i18n.t('contract.salesRep.unassigned')}</option>`);
                res.data.forEach(u => {
                    select.append(`<option value="${u.id}">${SES.escapeHtml(u.realName)}</option>`);
                    searchSelect.append(`<option value="${u.id}">${SES.escapeHtml(u.realName)}</option>`);
                });
                if (currentSalesVal && select.find(`option[value="${currentSalesVal}"]`).length > 0) {
                    select.val(currentSalesVal);
                }
                const urlParams = new URLSearchParams(window.location.search);
                const urlSales = urlParams.get('salesUserId');
                if (urlSales === 'none' && !urlParams.has('f.salesUserId')) {
                    searchSelect.val('none');
                }
            }
        });

        $('#cont-engineerId').on('change', function() {
            const engId = $(this).val();
            $('#cont-salesUserId').val('');
            if (engId) {
                $.get(`/api/engineers/${engId}/sales-reps`, function(res) {
                    if(res.code === 200 && res.data) {
                        const primary = res.data.find(r => r.primaryFlag === 1);
                        if (primary) {
                            $('#cont-salesUserId').val(primary.salesUserId);
                        }
                    }
                });
            }
        });

        optionsPromise = Promise.all([p1, p2, p3, p4]).catch(err => {
            optionsPromise = null;
            throw err;
        });
    }
    return optionsPromise;
}

function renderContracts(list) {
    const tbody = $('#contract-table-body');
    tbody.empty();

    if (!list || list.length === 0) {
        tbody.append(`<tr><td colspan="8" class="text-center text-muted py-4">${SES.i18n.t('common.noData')}</td></tr>`);
        return;
    }

    list.forEach(c => {
        const engineerName = c.engineerName != null ? c.engineerName : SES.i18n.t('js.contract.engineer_deleted');
        const customerName = c.customerName != null ? c.customerName : '-';
        const projectName = c.projectName != null ? c.projectName : '-';
        const contractNo = c.contractNo != null ? c.contractNo : ('C-' + c.id);

        // 遷移可能なステータスがあれば状態変更ボタンを表示
        const transitions = STATUS_TRANSITIONS[c.status] || [];
        const statusBtn = transitions.length > 0 && canWriteContract('update')
            ? `<button type="button" class="btn btn-outline-info btn-sm px-2" title="${SES.i18n.t('contract.action.requestStatusChange', '状態変更を申請')}" aria-label="${SES.i18n.t('contract.action.requestStatusChange', '状態変更を申請')}" onclick="changeContractStatus(${c.id}, '${c.status}', '${c.endDate || ''}')"><i class="bi bi-arrow-left-right" aria-hidden="true"></i></button>`
            : '';

        const tr = `
            <tr>
                <td class="px-4 py-3"><span class="font-monospace text-muted">${SES.escapeHtml(contractNo)}</span></td>
                <td class="py-3 name-cell">
                    <div class="fw-bold text-white">${SES.escapeHtml(engineerName)}</div>
                    <div class="small text-muted">${SES.escapeHtml(contractTypeLabel(c.contractType))}</div>
                </td>
                <td class="py-3 name-cell">
                    <div class="text-white">${SES.escapeHtml(customerName)}</div>
                    <div class="small text-muted text-truncate" style="max-width:200px;">${SES.escapeHtml(projectName)}</div>
                </td>
                <td class="py-3 text-white small text-nowrap">
                    ${SES.escapeHtml(c.salesUserName || '-')}
                </td>
                <td class="py-3 text-white small">
                    <div class="text-nowrap"><i class="bi bi-play-circle text-success me-1"></i>${c.startDate || '-'}</div>
                    <div class="text-nowrap"><i class="bi bi-stop-circle text-danger me-1"></i>${c.endDate || '-'}</div>
                </td>
                <td class="py-3 text-end tabular-nums text-nowrap">
                    <div class="text-accent-green fw-bold">¥${c.sellingPrice != null ? c.sellingPrice.toLocaleString() : '---'}</div>
                    <div class="small text-muted">¥${c.costPrice != null ? c.costPrice.toLocaleString() : '---'}</div>
                </td>
                <td class="py-3">
                    ${getStatusBadge(c.status)}${statusRequestNote(c.statusRequest)}
                </td>
                <td class="px-2 py-3 text-end"><div class="d-flex flex-wrap justify-content-end align-items-center gap-1">
                    <a class="btn btn-outline-info btn-sm px-2" title="${SES.i18n.t('contract.action.detail')}" aria-label="${SES.i18n.t('contract.action.detail')}" href="/contract/detail/${encodeURIComponent(c.id)}"><i class="bi bi-eye" aria-hidden="true"></i></a>
                    ${canWriteContract('update') ? `<button type="button" class="btn btn-outline-secondary btn-sm px-2" title="${SES.i18n.t('contract.action.edit')}" aria-label="${SES.i18n.t('contract.action.edit')}" onclick="openEditContract(${c.id})"><i class="bi bi-pencil" aria-hidden="true"></i></button>` : ''}
                    ${statusBtn}
                    ${canWriteContract('delete') ? `<button type="button" class="btn btn-outline-danger btn-sm px-2 text-danger border-danger" title="${SES.i18n.t('common.delete', '削除')}" aria-label="${SES.i18n.t('common.delete', '削除')}" onclick="deleteContract(${c.id})"><i class="bi bi-trash" aria-hidden="true"></i></button>` : ''}
                </div></td>
            </tr>
        `;
        tbody.append(tr);
    });
}

function getStatusBadge(status) {
    let bg = 'status-secondary';
    if(status === '稼動中') bg = 'status-success';
    if(status === '準備中') bg = 'status-primary';
    if(status === '終了') bg = 'status-secondary';
    if(status === '解約') bg = 'status-danger';
    return `<span class="status-badge ${bg}">${statusLabel(status || '準備中')}</span>`;
}

// 状態変更の申請が反映されていない間、申請中・却下などの状況を状態の下に出す（#1595）。
function statusRequestNote(request) {
    const text = SES.contractStatusRequest ? SES.contractStatusRequest.text(request) : null;
    if (!text) return '';
    // 申請先（承認者）と進み具合は申請の詳細で見られるため、申請番号から移れるようにする（#1751）。
    const link = request.requestId
        ? ` <a href="/approval/requests/${encodeURIComponent(request.requestId)}">${SES.escapeHtml(request.requestNo || SES.i18n.t('common.detail'))}</a>` : '';
    return `<div class="small text-warning mt-1">${SES.escapeHtml(text)}${link}</div>`;
}

// 新規登録モーダルを開く(フォームをリセットし hidden id をクリア)
function openNewContract() {
    $('#contract-form')[0].reset();
    // 編集時に足した「現在の要員だけ」の選択肢（退社済み等）を新規登録へ持ち越さない（#1236）。
    $('#cont-engineerId option[data-current-only]').remove();
    // 単価改定は既存契約かつ原価閲覧権限のある編集時だけ。前の契約の権限を持ち越さない（#684）。
    window.contractCanViewCost = false;
    // 新規登録には保つべき旧値が無いため原価欄を出す（編集で隠した状態を持ち越さない。#636）。
    $('#cont-costPrice-wrap').show();
    $('.cont-cost-direct-wrap').show();
    $('#cont-costPrice').prop('required', true);
    $('#cont-id').val('');
    $('#cont-version').val('');
    $('#complianceWarning').addClass('d-none').text('');
    $('#contractModalTitle').text(SES.i18n.t('contract.new'));
    $('#contractSaveBtnLabel').text(SES.i18n.t('common.register'));
    bootstrap.Modal.getOrCreateInstance(document.getElementById('contractModal')).show();
}

function openEditContract(id) {
    Promise.all([
        loadSelectOptions(),
        $.get('/api/contracts/' + id)
    ]).then(([_, res]) => {
        if (res.code !== 200 || !res.data) {
            Toast.error(res.message || SES.i18n.t('js.common.error_fetch'));
            return;
        }
        const c = res.data;
        $('#contract-form')[0].reset();
        $('#complianceWarning').addClass('d-none').text('');
        $('#cont-id').val(c.id);
        $('#cont-version').val(c.version != null ? c.version : '');
        $('#cont-directCommandFlag').prop('checked', !!c.directCommandFlag);
        // 検収要否（既定 true）と検収不要理由（R3.3 / R09-P1-01）
        $('#cont-acceptanceRequired').prop('checked', c.acceptanceRequired !== false);
        $('#cont-acceptanceExemptionReason').val(c.acceptanceExemptionReason || '');
        $('#cont-exemption-reason-wrap').toggle($('#cont-acceptanceRequired').is(':checked') === false);
        // #1236: 要員選択肢は退社済み・休職中を外すため、現在の要員が選択肢に無いことがある。
        // そのままでは空欄になり、別の要員を選ばないと保存できず誤って書き換える恐れがある。
        // 現在の要員だけを印つきで足して選ばれた状態にし、新規登録・次の編集では外す。
        const engineerSelect = $('#cont-engineerId');
        engineerSelect.find('option[data-current-only]').remove();
        if (c.engineerId != null && engineerSelect.find(`option[value="${c.engineerId}"]`).length === 0) {
            const baseName = c.engineerName || SES.i18n.t('js.contract.engineer_deleted');
            const label = c.engineerResigned
                ? SES.i18n.t('contract.engineer.resignedOption', [baseName])
                : baseName;
            engineerSelect.append(`<option value="${c.engineerId}" data-current-only="1">${SES.escapeHtml(label)}</option>`);
        }
        engineerSelect.val(c.engineerId != null ? String(c.engineerId) : '');
        $('#cont-projectId').val(c.projectId != null ? String(c.projectId) : '');
        $('#cont-customerId').val(c.customerId != null ? String(c.customerId) : '');
        
        if (c.salesUserId != null && $(`#cont-salesUserId option[value="${c.salesUserId}"]`).length === 0) {
            const displayName = c.salesUserName || SES.i18n.t('contract.salesRep.inactive');
            $('#cont-salesUserId').append(`<option value="${c.salesUserId}">${SES.escapeHtml(displayName)}</option>`);
        }
        $('#cont-salesUserId').val(c.salesUserId != null ? String(c.salesUserId) : '');
        $('#cont-costCenterId').val(c.costCenterId != null ? String(c.costCenterId) : '');
        $('#cont-contractType').val(c.contractType || '準委任');
        $('#cont-startDate').val(c.startDate || '');
        $('#cont-endDate').val(c.endDate || '');
        $('#cont-sellingPrice').val(c.sellingPrice != null ? c.sellingPrice : '');
        $('#cont-costPrice').val(c.costPrice != null ? c.costPrice : '');
        // 原価を見られない利用者（contract.cost.view なし）には欄を出さない（#636）。
        // 空欄の必須項目にすると、何か入れるしかなく元の原価を上書きしてしまう。
        // 送らなければサーバが旧値を保つ（送っても無視される）。
        // 判定は応答の権限（canViewCost）で行う。原価の有無で決めると、権限があっても
        // 原価が未登録の契約で欄が隠れ、サーバの必須（400）に応えられない。
        $('#cont-costPrice-wrap').toggle(c.canViewCost === true);
        // 原価側の直接指定単価も原価情報のため同じ権限で出し分ける（#858）。
        $('.cont-cost-direct-wrap').toggle(c.canViewCost === true);
        $('#cont-costPrice').prop('required', c.canViewCost === true);
        // contract-price-revision.js の shown.bs.modal が読む。モーダル表示前に
        // この応答の権限を固定し、権限なしでは単価改定自体を出さない（#684）。
        window.contractCanViewCost = c.canViewCost === true;
        $('#cont-settlementHoursMin').val(c.settlementHoursMin != null ? c.settlementHoursMin : '');
        $('#cont-settlementHoursMax').val(c.settlementHoursMax != null ? c.settlementHoursMax : '');
        $('#cont-settlementUnitMinutes').val(c.settlementUnitMinutes != null ? c.settlementUnitMinutes : '');
        $('#cont-settlementMethod').val(c.settlementMethod || '上下割');
        $('#cont-overUnitPrice').val(c.overUnitPrice != null ? c.overUnitPrice : '');
        $('#cont-underUnitPrice').val(c.underUnitPrice != null ? c.underUnitPrice : '');
        $('#cont-costOverUnitPrice').val(c.costOverUnitPrice != null ? c.costOverUnitPrice : '');
        $('#cont-costUnderUnitPrice').val(c.costUnderUnitPrice != null ? c.costUnderUnitPrice : '');
        $('#cont-fractionRule').val(c.fractionRule || '');
        $('#cont-autoRenew').val(c.autoRenew != null ? String(c.autoRenew) : '0');
        $('#cont-commissionBaseType').val(c.commissionBaseType || '');
        // 見積の画面を開けない閲覧者には、画面もPDFも403になるため出さない（#1508）
        if (c.quotationId && SES.menu.can('quotation')) {
            $('#cont-quotationLinkWrapper').show();
            $('#cont-quotationDetailLink').attr('href', '/quotation?openId=' + encodeURIComponent(c.quotationId));
            $('#cont-quotationLink').attr('href', '/api/quotations/' + encodeURIComponent(c.quotationId) + '/pdf');
        } else {
            $('#cont-quotationLinkWrapper').hide();
        }
        $('#cont-commissionRate').val(c.commissionRate != null ? c.commissionRate : '');
        // #723: 発注コンプライアンス必須明示事項
        $('#cont-contractDate').val(c.contractDate || '');
        $('#cont-jobDescription').val(c.jobDescription || '');
        $('#cont-workLocation').val(c.workLocation || '');
        $('#cont-inspectionDueDate').val(c.inspectionDueDate || '');
        $('#cont-paymentMethod').val(c.paymentMethod || '');
        $('#cont-paymentDueDate').val(c.paymentDueDate || '');
        $('#contractModalTitle').text(SES.i18n.t('contract.edit'));
        $('#contractSaveBtnLabel').text(SES.i18n.t('common.save'));
        bootstrap.Modal.getOrCreateInstance(document.getElementById('contractModal')).show();
    }).catch(err => {
        if (!err || !err.status) {
            Toast.error(SES.i18n.t('js.common.error_network'));
        }
    });
}

// 契約フォームの全項目を組み立てる。PUT/POST 共通で全フィールドを常に送信する
// (FieldStrategy.ALWAYS 前提: 未選択 select は明示的に null を積み、「既定に戻す」を機能させる)。
function buildContractPayload() {
    const val = (sel) => { const v = $(sel).val(); return v !== '' && v != null ? v : null; };
    return {
        version: val('#cont-version') != null ? parseInt(val('#cont-version'), 10) : null,
        engineerId: val('#cont-engineerId') ? parseInt(val('#cont-engineerId')) : null,
        projectId: val('#cont-projectId') ? parseInt(val('#cont-projectId')) : null,
        customerId: val('#cont-customerId') ? parseInt(val('#cont-customerId')) : null,
        salesUserId: val('#cont-salesUserId') ? parseInt(val('#cont-salesUserId')) : null,
        costCenterId: val('#cont-costCenterId') ? parseInt(val('#cont-costCenterId')) : null,
        contractType: val('#cont-contractType'),
        startDate: val('#cont-startDate'),
        endDate: val('#cont-endDate'),
        sellingPrice: val('#cont-sellingPrice') ? parseInt(val('#cont-sellingPrice')) : null,
        costPrice: val('#cont-costPrice') ? parseInt(val('#cont-costPrice')) : null,
        settlementHoursMin: val('#cont-settlementHoursMin') ? parseFloat(val('#cont-settlementHoursMin')) : null,
        settlementHoursMax: val('#cont-settlementHoursMax') ? parseFloat(val('#cont-settlementHoursMax')) : null,
        settlementUnitMinutes: val('#cont-settlementUnitMinutes') ? parseInt(val('#cont-settlementUnitMinutes')) : null,
        settlementMethod: val('#cont-settlementMethod') || '上下割',
        overUnitPrice: val('#cont-overUnitPrice') ? parseInt(val('#cont-overUnitPrice')) : null,
        underUnitPrice: val('#cont-underUnitPrice') ? parseInt(val('#cont-underUnitPrice')) : null,
        costOverUnitPrice: val('#cont-costOverUnitPrice') ? parseInt(val('#cont-costOverUnitPrice')) : null,
        costUnderUnitPrice: val('#cont-costUnderUnitPrice') ? parseInt(val('#cont-costUnderUnitPrice')) : null,
        fractionRule: val('#cont-fractionRule'),
        directCommandFlag: $('#cont-directCommandFlag').is(':checked'),
        acceptanceRequired: $('#cont-acceptanceRequired').is(':checked'),
        acceptanceExemptionReason: val('#cont-acceptanceExemptionReason'),
        autoRenew: val('#cont-autoRenew') != null ? parseInt(val('#cont-autoRenew')) : 0,
        commissionBaseType: val('#cont-commissionBaseType'),
        commissionRate: val('#cont-commissionRate') ? parseFloat(val('#cont-commissionRate')) : null,
        // #723: 必須明示事項。空欄は明示 null で送り、クリアを反映させる。
        contractDate: val('#cont-contractDate'),
        jobDescription: val('#cont-jobDescription'),
        workLocation: val('#cont-workLocation'),
        inspectionDueDate: val('#cont-inspectionDueDate'),
        paymentMethod: val('#cont-paymentMethod'),
        paymentDueDate: val('#cont-paymentDueDate')
    };
}

// 案件を選んだら、その案件の顧客を入れる。
$(document).on('change', '#cont-projectId', function () {
    const projectId = $(this).val();
    if (!projectId) return;
    $.get('/api/projects/' + encodeURIComponent(projectId)).done(res => {
        // 応答を待つ間に別の案件へ変えた場合は反映しない。
        if (res.code !== 200 || !res.data || $('#cont-projectId').val() !== projectId) return;
        if (res.data.customerId != null) $('#cont-customerId').val(String(res.data.customerId));
    });
});

function saveContract() {
    const id = $('#cont-id').val();
    const engineerId = $('#cont-engineerId').val();
    const projectId = $('#cont-projectId').val();

    if (!engineerId || !projectId) {
        Toast.error(SES.i18n.t('js.contract.error.engineer_project'));
        return;
    }
    if (!$('#cont-customerId').val()) {
        Toast.error(SES.i18n.t('js.contract.error.customer', '顧客を選択してください'));
        return;
    }

    const data = buildContractPayload();
    if (!id) {
        // 新規時のみ既定ステータス。更新時は status を送らない(サーバが無視するが混同を避ける)。
        data.status = '準備中';
    }

    $.ajax({
        url: id ? ('/api/contracts/' + id) : '/api/contracts',
        method: id ? 'PUT' : 'POST',
        contentType: 'application/json',
        data: JSON.stringify(data),
        success: function(res) {
            if (res.code === 200) {
                Toast.success(id ? SES.i18n.t('js.contract.success.update') : SES.i18n.t('js.contract.success.register'));
                loadContracts(contractCurrentPage);
                if (res.data && res.data.id != null) {
                    // 警告で窓を開いたままにしても、再保存は更新にする（二重登録防止）。
                    $('#cont-id').val(res.data.id);
                }
                if (res.data && res.data.version != null) {
                    $('#cont-version').val(res.data.version);
                }
                const findings = (res.data && res.data.complianceFindings) || [];
                const hasWarning = (res.data && res.data.negativeProfit) || findings.length > 0;
                if (hasWarning) {
                    // 警告(粗利逆転・労務コンプライアンスリスク)はブロックしない。保存済みだが
                    // モーダルは閉じずバナー表示し、利用者に内容を確認させる(labor-compliance-check)。
                    $('#complianceWarning').removeClass('d-none').text(res.message);
                    // 保存は済んでいるので、未保存の確認を出さない（#1561の同型）。
                    if (SES.unsavedGuard) {
                        SES.unsavedGuard.markSaved(document.getElementById('contractModal'));
                    }
                } else {
                    bootstrap.Modal.getOrCreateInstance(document.getElementById('contractModal')).hide();
                    $('#contract-form')[0].reset();
                    $('#cont-id').val('');
                }
            } else {
                Toast.error(res.message || SES.i18n.t('js.contract.error.register'));
            }
        },
        error: function(err) {
            console.error(err);
            const msg = err.responseJSON && err.responseJSON.message ? err.responseJSON.message : SES.i18n.t('js.common.error_network');
            Toast.error(msg);
        }
    });
}

// 状態遷移。解約は解約日、終了は実終了日の入力ダイアログを挟む（#768）。
// 終了も日付を明示させないと、月末前の事務処理で end_date が業務日へ
// 前倒しされ、その月の残りの日の日次入力が期間外で拒否されてしまう。
function changeContractStatus(id, currentStatus, currentEndDate) {
    const transitions = STATUS_TRANSITIONS[currentStatus] || [];
    if (transitions.length === 0) {
        return;
    }
    const inputOptions = {};
    transitions.forEach(s => { inputOptions[s] = statusLabel(s); });

    Swal.fire({
        title: SES.i18n.t('contract.action.changeStatus'),
        text: SES.i18n.t('contract.statusRequest.guide'),
        input: 'select',
        inputOptions: inputOptions,
        inputPlaceholder: '...',
        showCancelButton: true,
        confirmButtonColor: '#0d6efd',
        cancelButtonColor: '#6c757d',
        confirmButtonText: SES.i18n.t('common.confirm'),
        cancelButtonText: SES.i18n.t('js.project.delete.cancel')
    }).then((result) => {
        if (!result.isConfirmed || !result.value) return;
        const newStatus = result.value;
        if (newStatus === '解約') {
            promptCancelDate(id);
        } else if (newStatus === '終了') {
            promptEndDate(id, currentEndDate);
        } else {
            postStatusChange(id, newStatus, null);
        }
    });
}

function promptCancelDate(id) {
    // ローカル日付(JSTなど)で今日を組み立てる。toISOString()はUTCのため0:00〜9:00に前日になる問題を回避。
    const d = new Date();
    const today = `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
    Swal.fire({
        title: SES.i18n.t('contract.cancel.title'),
        text: SES.i18n.t('contract.cancel.datePrompt'),
        input: 'date',
        inputValue: today,
        showCancelButton: true,
        confirmButtonColor: '#dc3545',
        cancelButtonColor: '#6c757d',
        confirmButtonText: SES.i18n.t('contract.action.cancel'),
        cancelButtonText: SES.i18n.t('js.project.delete.cancel'),
        inputValidator: (value) => {
            // #929 ピッカーで text 化された手入力（2026/12/22 等）を ISO へ正規化してから判定する
            const normalized = window.SesDatePicker ? SesDatePicker.normalize('date', value) : value;
            if (!normalized) return SES.i18n.t('error.contract.cancelDateRequired') || '';
            const input = document.querySelector('.swal2-input');
            if (input) input.value = normalized;
        }
    }).then((result) => {
        if (!result.isConfirmed || !result.value) return;
        postStatusChange(id, '解約', result.value);
    });
}

function promptEndDate(id, currentEndDate) {
    // 既定値は元の終了日（満了どおりの終了が通常の流れ）。元の終了日が
    // 無い契約だけ今日を既定にし、実終了日を明示してもらう。
    const d = new Date();
    const today = `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
    const defaultDate = /^\d{4}-\d{2}-\d{2}$/.test(currentEndDate || '') ? currentEndDate : today;
    Swal.fire({
        title: SES.i18n.t('contract.end.title'),
        text: SES.i18n.t('contract.end.datePrompt'),
        input: 'date',
        inputValue: defaultDate,
        showCancelButton: true,
        confirmButtonColor: '#0d6efd',
        cancelButtonColor: '#6c757d',
        confirmButtonText: SES.i18n.t('contract.action.setEnded'),
        cancelButtonText: SES.i18n.t('js.project.delete.cancel'),
        inputValidator: (value) => {
            const normalized = window.SesDatePicker ? SesDatePicker.normalize('date', value) : value;
            if (!normalized) return SES.i18n.t('error.contract.endDateRequired') || '';
            const input = document.querySelector('.swal2-input');
            if (input) input.value = normalized;
        }
    }).then((result) => {
        if (!result.isConfirmed || !result.value) return;
        postStatusChange(id, '終了', result.value);
    });
}

function postStatusChange(id, newStatus, cancelDate) {
    // #723: 稼働開始の申請前に、既存の compliance-check で不足項目を見せる。
    // 事前確認ができない場合（権限なし等）は申請を止めず、サーバ側の検査に委ねる。
    if (newStatus === '稼動中') {
        preCheckBpCompliance(id).then(function (proceed) {
            return proceed ? confirmContractOverlap(id) : false;
        }).then(function (proceed) {
            if (proceed) {
                doPostStatusChange(id, newStatus, cancelDate);
            }
        });
        return;
    }
    doPostStatusChange(id, newStatus, cancelDate);
}

// 同じ要員の稼働中の契約と期間が重なるときは注意を出す（#1274）。
// 兼務はあり得るため止めない。確認できない場合（通信エラー等）もそのまま進める。
function confirmContractOverlap(id) {
    return $.get('/api/contracts/' + id + '/overlaps').then(function (res) {
        const data = (res && res.data) || {};
        const contracts = data.contracts || [];
        const hidden = Number(data.hiddenCount || 0);
        if (contracts.length === 0 && hidden === 0) return true;
        const items = contracts.map(function (c) {
            return '<li>' + SES.escapeHtml(c.contractNo + ' (' + (c.startDate || '') + ' ～ ' + (c.endDate || '') + ')') + '</li>';
        });
        if (hidden > 0) items.push('<li>' + SES.escapeHtml(SES.i18n.t('contract.overlap.hidden', [hidden])) + '</li>');
        return Swal.fire({
            icon: 'warning',
            title: SES.i18n.t('contract.overlap.title'),
            html: '<p>' + SES.escapeHtml(SES.i18n.t('contract.overlap.text')) + '</p><ul class="text-start">' + items.join('') + '</ul>',
            showCancelButton: true,
            confirmButtonText: SES.i18n.t('common.continue'),
            cancelButtonText: SES.i18n.t('common.cancel')
        }).then(function (result) { return result.isConfirmed; });
    }, function () { return $.Deferred().resolve(true).promise(); });
}

// BP所属がある場合だけ不足項目を表示して false を返す。それ以外（所属なし・
// 確認不能）は true（申請へ進む）。サーバ側でも同じ検査で止まるため、
// ここで止められなくても必須明示事項が欠けたまま稼働開始はできない。
function preCheckBpCompliance(id) {
    // #1532: BP会社権限のAPIを画面から直接呼ばない（HRで403の知らせが出て
    // 事前確認も働かなかった）。契約の閲覧範囲で確認できる事前確認APIを使う。
    // 確認不能（通信エラー等）の時は先へ進む。サーバー側の検査は別にある。
    return $.get('/api/contracts/' + id + '/bp-compliance-precheck').then(function (res) {
        const findings = ((res && res.data) || []).filter(function (f) {
            return f && String(f.severity).toUpperCase() === 'ERROR';
        });
        if (findings.length === 0) return true;
        const items = findings.map(function (f) {
            const labelKey = 'error.contract.bpCompliance.finding.' + f.code;
            const label = SES.i18n.t(labelKey);
            return '<li>' + SES.escapeHtml(label !== labelKey ? label : (f.message || f.code)) + '</li>';
        }).join('');
        return Swal.fire({
            icon: 'warning',
            title: SES.i18n.t('contract.bpCompliance.section'),
            html: '<p>' + SES.escapeHtml(SES.i18n.t('contract.bpCompliance.missingBeforeActivation'))
                + '</p><ul class="text-start">' + items + '</ul>'
                + '<p class="small mb-0">' + SES.escapeHtml(SES.i18n.t('contract.bpCompliance.howToFix')) + '</p>',
            confirmButtonText: SES.i18n.t('common.confirm')
        }).then(function () { return false; });
    }).catch(function () { return true; });
}

function doPostStatusChange(id, newStatus, cancelDate) {
    $.ajax({
        url: '/api/contracts/' + id + '/status',
        method: 'PUT',
        contentType: 'application/json',
        data: JSON.stringify({ status: newStatus, cancelDate: cancelDate }),
        success: function(res) {
            if (res.code === 200) {
                Toast.success(SES.i18n.t('approval.requestSubmitted', '申請を受け付けました。承認完了後に反映されます。'));
                loadContracts(contractCurrentPage);
            } else {
                Toast.error(res.message || SES.i18n.t('js.contract.error.register'));
            }
        },
        error: function(err) {
            console.error(err);
            // 不正遷移(409)などのAPIメッセージをそのままトースト表示する
            const msg = err.responseJSON && err.responseJSON.message ? err.responseJSON.message : SES.i18n.t('js.common.error_network');
            Toast.error(msg);
        }
    });
}

// 現在の検索条件(#searchForm)を反映してExcel出力する。
async function exportContracts() {
    const salesVal = $('#search-salesUserId').val();
    const params = {
        status: $('#searchForm [name="status"]').val(),
        customerId: $('#search-customerId').val(),
        // #284: 'none'（未設定）をそのまま送ると Long 変換で400。一覧検索と同じ変換にする
        salesUserId: salesVal === 'none' ? null : salesVal,
        salesUnassigned: salesVal === 'none' ? true : null,
        contractNo: $('#searchForm [name="contractNo"]').val(),
        endDateFrom: $('#searchForm [name="endDateFrom"]').val(),
        endDateTo: $('#searchForm [name="endDateTo"]').val()
    };
    await SES.download('/api/contracts/export?' + $.param(params, true), '契約一覧.xlsx');
}

function deleteContract(id) {
    Swal.fire({
        title: SES.i18n.t('js.project.delete.title'),
        text: SES.i18n.t('js.contract.delete.text'),
        icon: 'warning',
        showCancelButton: true,
        confirmButtonColor: '#dc3545',
        cancelButtonColor: '#6c757d',
        confirmButtonText: SES.i18n.t('js.project.delete.confirm'),
        cancelButtonText: SES.i18n.t('js.project.delete.cancel')
    }).then((result) => {
        if (result.isConfirmed) {
            $.ajax({
                url: '/api/contracts/' + id,
                method: 'DELETE',
                success: function(res) {
                    if (res.code === 200) {
                        Toast.success(SES.i18n.t('js.project.delete.success'));
                        loadContracts(contractCurrentPage);
                    } else {
                        Toast.error(res.message || SES.i18n.t('js.project.delete.error'));
                    }
                },
                error: function(err) {
                    console.error(err);
                    // HTTP応答がある失敗（削除できない理由など）は共通処理が理由を
                    // 1件だけ出す。応答自体が無い通信失敗のときだけここで出す（#1104）。
                    if (!err || !err.status) {
                        Toast.error(SES.i18n.t('js.common.error_network'));
                    }
                }
            });
        }
    });
}
