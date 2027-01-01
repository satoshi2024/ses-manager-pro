// 権限の無い操作のボタンは出さない（#1776）。サーバー側の403は別に効く。
function canWriteCustomer(operation) {
    return SES.action?.can('customer.' + operation) ?? true;
}

$(document).ready(function() {
    loadCustomers(SES.listState.page());
    // #320: ヘッダー「顧客を登録」から来たら登録モーダルを開く
    if (SES.util.consumeNewActionParam() && canWriteCustomer('create')) {
        editCustomer(null);
    }
});

let followUpCounts = {};
let followUpsLoadingPromise = null;

function loadFollowUps(force = false) {
    if (!force && followUpsLoadingPromise) {
        return followUpsLoadingPromise;
    }
    followUpsLoadingPromise = $.ajax({
        url: '/api/customers/follow-ups',
        method: 'GET'
    }).done(function(res) {
        followUpCounts = {};
        if (res.code === 200 && res.data) {
            let total = 0;
            res.data.forEach(f => {
                followUpCounts[f.customerId] = (followUpCounts[f.customerId] || 0) + 1;
                total++;
            });
            if (total > 0) {
                $('#total-followup-badge').text(`${total}${SES.i18n.t('customer.followUp')}`).removeClass('d-none');
            } else {
                $('#total-followup-badge').addClass('d-none');
            }
        }
    }).fail(function(err) {
        console.error('Follow-ups fetch error:', err);
    }).always(function() {
        followUpsLoadingPromise = null;
    });
    return followUpsLoadingPromise;
}

function loadCustomers(page = 1, refreshFollowUps = true) {
    if (!refreshFollowUps) {
        fetchCustomerList(page);
        return;
    }
    loadFollowUps(true).always(function() {
        fetchCustomerList(page);
    });
}

let customerListSequence = 0;

function fetchCustomerList(page) {
    const data = {
        current: page,
        size: 10,
        companyName: $('#searchCompanyName').val(),
        commercialFlow: $('#searchFlow').val(),
        trustLevel: $('#searchRank').val()
    };
    // 読み込みが終わるまで、前の条件の件数・ページ番号を出したままにしない（#1593）。
    // 後から出した検索の結果を、遅れて届いた前の応答で上書きもしない。
    const sequence = ++customerListSequence;
    $('#customer-list-footer').html(`<div class="text-muted small ps-2">${SES.escapeHtml(SES.i18n.t('common.loading'))}</div>`);
    const showFailed = () => $('#customer-list-footer').html(
        `<div class="text-muted small ps-2">${SES.escapeHtml(SES.i18n.t('common.listLoadFailed', '読み込めませんでした'))}</div>`);

    $.ajax({
        url: '/api/customers',
        method: 'GET',
        data: data,
        success: function(res) {
            if (sequence !== customerListSequence) return;
            if (res.code === 200 && res.data) {
                renderCustomers(res.data.records || res.data);
                if (res.data.total !== undefined) {
                    renderPagination(res.data, 'fetchCustomerList');
                }
            } else {
                showFailed();
                Toast.error(SES.i18n.t('error.getDataFailed'));
            }
        },
        error: function(err) {
            if (sequence !== customerListSequence) return;
            console.error(err);
            showFailed();
            if (!err || !err.status) {
                Toast.error(SES.i18n.t('error.networkError'));
            }
        }
    });
}

function renderPagination(pageData, loadFuncName) {
    const paginationContainer = $('#customer-list-footer');
    if (pageData.total === 0) {
        paginationContainer.html(`<div class="text-muted small ps-2">${SES.i18n.t('common.page.totalZero')}</div>`);
        return;
    }
    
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
        html += `<li class="page-item"><a class="page-link bg-dark border-secondary text-light" href="javascript:void(0)" onclick="${loadFuncName}(${pageData.current - 1})"><i class="bi bi-chevron-left"></i></a></li>`;
    } else {
        html += `<li class="page-item disabled"><a class="page-link bg-dark border-secondary text-muted" href="javascript:void(0)" tabindex="-1" aria-disabled="true"><i class="bi bi-chevron-left"></i></a></li>`;
    }
    
    for (let i = 1; i <= pageData.pages; i++) {
        if (i === pageData.current) {
            html += `<li class="page-item active" aria-current="page"><a class="page-link bg-primary border-primary text-white fw-bold" href="javascript:void(0)">${i}</a></li>`;
        } else if (i <= 3 || i >= pageData.pages - 2 || Math.abs(i - pageData.current) <= 1) {
            html += `<li class="page-item"><a class="page-link bg-dark border-secondary text-light" href="javascript:void(0)" onclick="${loadFuncName}(${i})">${i}</a></li>`;
        } else if (i === 4 && pageData.current > 5) {
            html += `<li class="page-item"><a class="page-link bg-dark border-secondary text-light disabled border-0"><span class="bg-transparent border-0 text-muted">...</span></a></li>`;
        } else if (i === pageData.pages - 3 && pageData.current < pageData.pages - 4) {
             html += `<li class="page-item"><a class="page-link bg-dark border-secondary text-light disabled border-0"><span class="bg-transparent border-0 text-muted">...</span></a></li>`;
        }
    }
    
    if (pageData.current < pageData.pages) {
        html += `<li class="page-item"><a class="page-link bg-dark border-secondary text-light" href="javascript:void(0)" onclick="${loadFuncName}(${pageData.current + 1})"><i class="bi bi-chevron-right"></i></a></li>`;
    } else {
        html += `<li class="page-item disabled"><a class="page-link bg-dark border-secondary text-light" href="javascript:void(0)"><i class="bi bi-chevron-right"></i></a></li>`;
    }
    
    html += `</ul></nav>`;
    paginationContainer.html(html);
}

function renderCustomers(records) {
    const tbody = $('#customer-table-body');
    tbody.empty();
    
    if (!records || records.length === 0) {
        tbody.append('<tr><td colspan="6" class="text-center text-muted py-4">' + SES.i18n.t('common.noData') + '</td></tr>');
        return;
    }
    
    records.forEach(cust => {
        // Commercial Flow Badge
        let flowBadge = `<span class="status-badge status-secondary">${cust.commercialFlow ? SES.i18n.e('customerCommercialFlow', cust.commercialFlow) : '-'}</span>`;
        if (cust.commercialFlow === 'エンド直') flowBadge = '<span class="status-badge status-primary">' + SES.i18n.e('customerCommercialFlow', cust.commercialFlow) + '</span>';
        else if (cust.commercialFlow === '元請け') flowBadge = '<span class="status-badge status-success">' + SES.i18n.e('customerCommercialFlow', cust.commercialFlow) + '</span>';
        else if (cust.commercialFlow === '二次請け') flowBadge = '<span class="status-badge status-warning">' + SES.i18n.e('customerCommercialFlow', cust.commercialFlow) + '</span>';

        // Trust Level
        let trustIcon = '';
        if (cust.trustLevel === 'S') trustIcon = '<div class="d-flex text-warning align-items-center"><i class="bi bi-star-fill me-1"></i>S</div>';
        else if (cust.trustLevel === 'A') trustIcon = '<div class="d-flex text-info align-items-center"><i class="bi bi-star-half me-1"></i>A</div>';
        else if (cust.trustLevel === 'B') trustIcon = '<div class="d-flex text-secondary align-items-center"><i class="bi bi-star me-1"></i>B</div>';
        else trustIcon = '<div class="d-flex text-danger align-items-center"><i class="bi bi-exclamation-triangle-fill me-1"></i>C</div>';

        let followUpBadge = '';
        const count = followUpCounts[cust.id];
        if (count && count > 0) {
            followUpBadge = `<span class="badge bg-danger rounded-pill" title="${SES.i18n.t('customer.followUpNeeded')}">${count}${SES.i18n.t('customer.followUp')}</span>`;
        }

        const tr = `
            <tr style="cursor: pointer;" onclick="location.href='/customer/${cust.id}'">
                <td class="ps-4 py-3 name-cell">
                    <div class="d-flex flex-wrap align-items-center gap-1 fw-bold text-light"><span>${SES.escapeHtml(cust.companyName)}</span>${followUpBadge}</div>
                    <div class="text-muted small">${SES.escapeHtml(cust.address || '')}</div>
                </td>
                <td>${flowBadge}</td>
                <td>${trustIcon}</td>
                <td>${SES.escapeHtml(cust.contactPerson || '-')}</td>
                <td class="font-monospace">${SES.escapeHtml(cust.contactPhone || '-')}</td>
                <td class="text-end pe-4" onclick="event.stopPropagation();">
                    <div class="d-flex flex-wrap justify-content-end align-items-center gap-1">
                        ${canWriteCustomer('update') ? `<button type="button" class="btn btn-sm btn-outline-info text-info border-info" title="${SES.i18n.t('common.edit', '編集')}" aria-label="${SES.i18n.t('common.edit', '編集')}" onclick="editCustomer(${cust.id})"><i class="bi bi-pencil" aria-hidden="true"></i></button>` : ''}
                        ${canWriteCustomer('delete') ? `<button type="button" class="btn btn-sm btn-outline-danger text-danger border-danger" title="${SES.i18n.t('common.delete', '削除')}" aria-label="${SES.i18n.t('common.delete', '削除')}" onclick="deleteCustomer(${cust.id}, ${cust.version != null ? cust.version : 1})"><i class="bi bi-trash" aria-hidden="true"></i></button>` : ''}
                    </div>
                </td>
            </tr>
        `;
        tbody.append(tr);
    });
}

// 担当者名・電話番号は登録時だけ入力できる（主担当として登録される）。登録後は顧客詳細の担当者で変更する。
function setCustomerContactEditable(editable) {
    $('#cust-contactPerson, #cust-contactPhone').prop('readonly', !editable);
    $('#cust-contactReadonlyNote').toggleClass('d-none', editable);
}

function editCustomer(id) {
    setCustomerContactEditable(!id);
    if (id) {
        SES.api.get(`/api/customers/${encodeURIComponent(id)}`).then(cust => {
            $('#cust-id').val(cust.id);
            $('#cust-version').val(cust.version != null ? cust.version : '');
            $('#cust-companyName').val(cust.companyName);
            customerEditingName = cust.companyName;
            $('#cust-companyNameKana').val(cust.companyNameKana || '');
            $('#cust-address').val(cust.address || '');
            $('#cust-commercialFlow').val(cust.commercialFlow);
            $('#cust-trustLevel').val(cust.trustLevel);
            $('#cust-deliveryPreference').val(cust.deliveryPreference || 'PDF');
            $('#cust-contactPerson').val(cust.contactPerson);
            $('#cust-contactPhone').val(cust.contactPhone);
            // 締め日は入力欄を出さないが、既存値を編集で消さないよう保持して送り返す。
            $('#cust-paymentClosingDay').val(cust.paymentClosingDay != null ? cust.paymentClosingDay : '');
            $('#cust-paymentMonthOffset').val(cust.paymentMonthOffset != null ? cust.paymentMonthOffset : '');
            $('#cust-paymentDay').val(cust.paymentDay != null ? cust.paymentDay : '');
            $('#cust-defaultSubject').val(cust.defaultSubject || '');
            $('#cust-bankNameOverride').val(cust.bankNameOverride || '');
            $('#cust-branchNameOverride').val(cust.branchNameOverride || '');
            $('#cust-accountTypeOverride').val(cust.accountTypeOverride || '');
            $('#cust-accountNumberOverride').val(cust.accountNumberOverride || '');
            $('#cust-accountHolderKanaOverride').val(cust.accountHolderKanaOverride || '');
            $('#cust-basicContractName').val(cust.basicContractName || '');
            $('#cust-basicContractDate').val(cust.basicContractDate || '');
            $('#customerModalTitleText').text(SES.i18n.t('customer.edit', '顧客編集'));
            $('#customerSaveButtonText').text(SES.i18n.t('common.update', '更新'));
            bootstrap.Modal.getOrCreateInstance(document.getElementById('customerModal')).show();
        }).catch(error => {
            console.error(error);
            Toast.error(SES.errorText(error, SES.i18n.t('error.getDataFailed')));
        });
    } else {
        $('#cust-id').val('');
        $('#cust-version').val('');
        $('#cust-companyName').val('');
        $('#cust-companyNameKana').val('');
        $('#cust-address').val('');
        $('#cust-commercialFlow').val('エンド直');
        $('#cust-trustLevel').val('B');
        $('#cust-deliveryPreference').val('PDF');
        $('#cust-contactPerson').val('');
        $('#cust-contactPhone').val('');
        $('#cust-paymentClosingDay').val('');
        $('#cust-paymentMonthOffset').val('');
        $('#cust-paymentDay').val('');
        $('#cust-defaultSubject').val('');
        $('#cust-bankNameOverride').val('');
        $('#cust-branchNameOverride').val('');
        $('#cust-accountTypeOverride').val('');
        $('#cust-accountNumberOverride').val('');
        $('#cust-accountHolderKanaOverride').val('');
        $('#cust-basicContractName').val('');
        $('#cust-basicContractDate').val('');
        $('#customerModalTitleText').text(SES.i18n.t('customer.new', '顧客登録'));
        $('#customerSaveButtonText').text(SES.i18n.t('common.create', '新規作成'));
        bootstrap.Modal.getOrCreateInstance(document.getElementById('customerModal')).show();
    }
}

function saveCustomer() {
    const companyName = $('#cust-companyName').val();
    if (!companyName) {
        Swal.fire({ icon: 'error', title: SES.i18n.t('common.error', 'エラー'), text: SES.i18n.t('error.customer.validation.companyNameRequired', '会社名は必須です'), ...(SES.swal && typeof SES.swal.themeConfig === 'function' ? SES.swal.themeConfig() : {}) });
        return;
    }
    
    const id = $('#cust-id').val();
    const data = {
        companyName: companyName,
        companyNameKana: $('#cust-companyNameKana').val() || null,
        address: $('#cust-address').val() || null,
        commercialFlow: $('#cust-commercialFlow').val(),
        trustLevel: $('#cust-trustLevel').val(),
        deliveryPreference: $('#cust-deliveryPreference').val(),
        paymentClosingDay: $('#cust-paymentClosingDay').val() === '' ? null : parseInt($('#cust-paymentClosingDay').val(), 10),
        paymentMonthOffset: $('#cust-paymentMonthOffset').val() === '' ? null : parseInt($('#cust-paymentMonthOffset').val(), 10),
        paymentDay: $('#cust-paymentDay').val() === '' ? null : parseInt($('#cust-paymentDay').val(), 10),
        defaultSubject: $('#cust-defaultSubject').val() || null,
        bankNameOverride: $('#cust-bankNameOverride').val() || null,
        branchNameOverride: $('#cust-branchNameOverride').val() || null,
        accountTypeOverride: $('#cust-accountTypeOverride').val() || null,
        accountNumberOverride: $('#cust-accountNumberOverride').val() || null,
        accountHolderKanaOverride: $('#cust-accountHolderKanaOverride').val() || null,
        basicContractName: $('#cust-basicContractName').val() || null,
        basicContractDate: $('#cust-basicContractDate').val() || null
    };

    if (!id) {
        data.contactPerson = $('#cust-contactPerson').val().trim() || null;
        data.contactPhone = $('#cust-contactPhone').val().trim() || null;
        if (data.contactPhone && !data.contactPerson) {
            Toast.error(SES.i18n.t('error.customer.validation.contactPersonRequired', '電話番号を登録するには担当者名を入力してください'));
            return;
        }
    }

    if (id) {
        data.id = parseInt(id);
        const versionVal = $('#cust-version').val();
        data.version = versionVal !== '' && versionVal != null ? parseInt(versionVal, 10) : null;
    }

    const nameChanged = !id || companyName !== customerEditingName;
    (nameChanged ? confirmCustomerDuplicate(companyName, id) : Promise.resolve(true))
        .then(ok => { if (ok) sendCustomer(id, data); });
}

// 編集を始めた時の会社名。名前を変えない保存では重複の確認を出さない（#1790）
let customerEditingName = null;

/** 同じ会社名の顧客があれば、登録の前に確かめる（#1790）。確認できない時は登録を止めない。 */
function confirmCustomerDuplicate(companyName, excludeId) {
    const params = { companyName: companyName };
    if (excludeId) params.excludeId = excludeId;
    return new Promise(resolve => {
        $.ajax({ url: '/api/customers/duplicates', method: 'GET', data: params }).done(res => {
            const rows = (res && res.code === 200 && res.data) || [];
            if (!rows.length) { resolve(true); return; }
            Swal.fire({
                icon: 'warning',
                title: SES.i18n.t('customer.duplicate.title'),
                html: '<p>' + SES.escapeHtml(SES.i18n.t('customer.duplicate.text')) + '</p><ul class="text-start">'
                    + rows.map(row => '<li>' + SES.escapeHtml(row.name) + '</li>').join('') + '</ul>',
                showCancelButton: true,
                confirmButtonText: SES.i18n.t('customer.duplicate.continue'),
                cancelButtonText: SES.i18n.t('common.cancel')
            }).then(result => resolve(result.isConfirmed));
        }).fail(() => resolve(true));
    });
}

function sendCustomer(id, data) {
    $.ajax({
        url: id ? '/api/customers/' + id : '/api/customers',
        method: id ? 'PUT' : 'POST',
        contentType: 'application/json',
        data: JSON.stringify(data),
        success: function(res) {
            if (res.code === 200) {
                Toast.success(id ? SES.i18n.t('success.update') : SES.i18n.t('success.create'));
                bootstrap.Modal.getOrCreateInstance(document.getElementById('customerModal')).hide();
                $('#customer-form')[0].reset();
                $('#cust-id').val('');
                $('#cust-version').val('');
                loadCustomers(1);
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

function deleteCustomer(id, version) {
    Swal.fire({
        title: SES.i18n.t('common.deleteConfirmTitle'),
        text: SES.i18n.t('confirm.deleteCustomer'),
        icon: 'warning',
        showCancelButton: true,
        confirmButtonColor: '#dc3545',
        cancelButtonColor: '#6c757d',
        confirmButtonText: SES.i18n.t('common.delete'),
        cancelButtonText: SES.i18n.t('common.cancel')
    }).then((result) => {
        if (result.isConfirmed) {
            $.ajax({
                url: '/api/customers/' + id,
                method: 'DELETE',
                data: { version: version != null ? version : 1 },
                success: function(res) {
                    if (res.code === 200) {
                        Toast.success(SES.i18n.t('success.delete'));
                        loadCustomers();
                    } else {
                        Toast.error(res.message || SES.i18n.t('error.deleteFailed'));
                    }
                },
                error: function(err) {
                    console.error(err);
                    Toast.error((err.responseJSON && err.responseJSON.message) || SES.i18n.t('error.networkError'));
                }
            });
        }
    });
}
