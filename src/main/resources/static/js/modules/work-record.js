let workRecordCurrentPage = 1;
let workRecordPageSize = 50;
let workRecordLastPage = 1;
let workRecordFocusContractId = null;

/** 対象の行を示す。後ろのページにある時は見つかるまで順に送る。 */
function focusWorkRecord() {
    if (!workRecordFocusContractId) return;
    const input = document.querySelector(`#work-record-table-body [data-contract-id="${workRecordFocusContractId}"]`);
    if (!input && workRecordCurrentPage < workRecordLastPage) {
        loadWorkRecords(workRecordCurrentPage + 1);
        return;
    }
    workRecordFocusContractId = null;
    SES.focusTarget.row(input ? input.closest('tr') : null);
}
// 表に表示中の対象月。対象月欄だけ変えて検索していない状態で、表示中の行を別の月へ
// 保存・確定しないための正本（#619）。
let workRecordDisplayedMonth = null;
// 絞り込み無しで0件だった月（確定する実績が無い。#1821）
let workRecordMonthEmpty = false;

$(document).ready(function() {
    const query = new URLSearchParams(window.location.search);
    // 当月デフォルトは空の場合のみ入れる（f.workMonthの復元値を上書きしない。#1238）
    if (!$('#workMonth').val()) {
        const now = new Date();
        $('#workMonth').val(now.getFullYear() + '-' + String(now.getMonth() + 1).padStart(2, '0'));
    }
    // 通知から開いた時（?month=&contractId=）は対象の月にし、対象の契約の行を示す（#991）。
    // ただし f.workMonth（#1238の復元）がある場合はそちらを優先する。
    if (!query.has('f.workMonth')
            && /^\d{4}-(0[1-9]|1[0-2])$/.test(query.get('month') || '')) $('#workMonth').val(query.get('month'));
    if (query.has('contractId')) workRecordFocusContractId = SES.focusTarget.id('contractId');
    loadWorkRecords(1);
});

function applyWorkRecordFilters() {
    loadWorkRecords(1);
}

function changeWorkRecordPageSize(size) {
    workRecordPageSize = Number(size) || 50;
    loadWorkRecords(1);
}

function loadWorkRecords(requestedPage) {
    const month = $('#workMonth').val();
    if (!month) return;

    if (requestedPage != null) {
        workRecordCurrentPage = Math.max(1, Number(requestedPage) || 1);
    }

    const keyword = $('#workRecordKeyword').val() || '';
    const status = $('#workRecordStatus').val() || '';

    // 表を入れ替える時点で表示中の月は無くなる。取得失敗後も前の月が残ると、
    // 見えていない月を月次確定できてしまうため、成功するまで確定先を持たない。
    workRecordDisplayedMonth = null;
    $('#work-record-table-body').html('<tr><td colspan="9" class="text-center text-muted py-4"><div class="spinner-border spinner-border-sm me-2"></div>' + SES.i18n.t('common.msg.loading') + '</td></tr>');

    $.ajax({
        url: '/api/work-records/grid/page',
        method: 'GET',
        data: {
            month: month,
            current: workRecordCurrentPage,
            size: workRecordPageSize,
            keyword: keyword,
            status: status
        },
        success: function(res) {
            if (res.code === 200 && res.data) {
                const pageData = res.data;
                const records = pageData.records || [];
                const total = pageData.total || 0;
                const totalPages = Math.max(1, pageData.pages || 1);
                workRecordLastPage = totalPages;

                if (records.length === 0 && total > 0 && workRecordCurrentPage > totalPages) {
                    loadWorkRecords(totalPages);
                    return;
                }

                workRecordDisplayedMonth = month;
                workRecordMonthEmpty = total === 0 && !keyword && !status;
                renderWorkRecords(records, month);
                renderWorkRecordPagination(pageData);
                focusWorkRecord();
            } else {
                Toast.error(res.message || SES.i18n.t('common.msg.fetchFail'));
                $('#work-record-table-body').html('<tr><td colspan="9" class="text-center text-muted py-4">' + SES.i18n.t('common.msg.fetchFail') + '</td></tr>');
            }
        },
        error: function(err) {
            console.error(err);
            if (!err || !err.status) {
                Toast.error(SES.i18n.t('common.msg.networkError'));
            }
            $('#work-record-table-body').html('<tr><td colspan="9" class="text-center text-muted py-4">' + SES.i18n.t('common.msg.networkError') + '</td></tr>');
        }
    });

    loadPendingApprovalSummary(month);
}

function renderWorkRecordPagination(pageData) {
    const total = pageData.total || 0;
    const current = pageData.current || 1;
    const pages = Math.max(1, pageData.pages || 1);
    const size = pageData.size || 50;

    const start = total === 0 ? 0 : (current - 1) * size + 1;
    const end = Math.min(current * size, total);

    $('#work-record-page-info').text(SES.pagination.infoText(total, start, end));

    const $pagination = $('#work-record-pagination');
    $pagination.empty();

    if (pages <= 1) return;

    $pagination.append(`
        <li class="page-item ${current === 1 ? 'disabled' : ''}">
            <a class="page-link" href="#" onclick="loadWorkRecords(${current - 1}); return false;">${SES.i18n.t('common.page.prev')}</a>
        </li>
    `);

    for (let i = 1; i <= pages; i++) {
        if (i === 1 || i === pages || (i >= current - 2 && i <= current + 2)) {
            $pagination.append(`
                <li class="page-item ${i === current ? 'active' : ''}">
                    <a class="page-link" href="#" onclick="loadWorkRecords(${i}); return false;">${i}</a>
                </li>
            `);
        } else if ((i === 2 && current > 4) || (i === pages - 1 && current < pages - 3)) {
            $pagination.append('<li class="page-item disabled"><span class="page-link">...</span></li>');
        }
    }

    $pagination.append(`
        <li class="page-item ${current === pages ? 'disabled' : ''}">
            <a class="page-link" href="#" onclick="loadWorkRecords(${current + 1}); return false;">${SES.i18n.t('common.page.next')}</a>
        </li>
    `);
}

// 承認滞留の可視化（読み取り専用/トラックA3）: 提出済件数と滞留日数のサマリを表示する。
function loadPendingApprovalSummary(month) {
    $.ajax({
        url: '/api/work-records/pending-approval-summary',
        method: 'GET',
        data: { month: month },
        success: function(res) {
            if (res.code === 200) {
                renderPendingApprovalSummary(res.data);
            } else {
                $('#pending-approval-card').hide();
            }
        },
        error: function(err) {
            console.error(err);
            $('#pending-approval-card').hide();
        }
    });
}

function renderPendingApprovalSummary(summary) {
    const card = $('#pending-approval-card');
    const body = $('#pending-approval-table-body');
    body.empty();

    if (!summary || summary.submittedCount === 0) {
        card.hide();
        return;
    }

    $('#pending-approval-summary').text(SES.i18n.t('workRecord.pending.summary', {
        count: summary.submittedCount,
        days: summary.maxPendingDays != null ? summary.maxPendingDays : 0
    }));

    (summary.items || []).forEach(item => {
        const tr = `
            <tr>
                <td>
                    <div class="fw-bold text-white">${SES.escapeHtml(item.engineerName || '-')}</div>
                    <div class="small text-muted">${SES.escapeHtml(item.projectName || '-')}</div>
                </td>
                <td class="font-monospace text-muted">${SES.escapeHtml(item.contractNo || '-')}</td>
                <td class="text-end tabular-nums text-nowrap">${SES.i18n.t('workRecord.pending.daysValue', { days: item.daysPending })}</td>
            </tr>
        `;
        body.append(tr);
    });

    card.show();
}

function renderWorkRecordActions(item) {
    if (!item || !item.workRecordId) {
        return '<span class="text-muted small">-</span>';
    }
    // 英語等の長いボタン文言でも操作列の外へはみ出さず、列内で折り返す（#666）。
    let html = '<div class="d-flex flex-wrap justify-content-end align-items-center gap-1">';
    // ログイン紐付けの無い要員は本人が提出できないため、管理側で代理提出する（#733）。
    if ((item.status === '入力中' || item.status === '差戻し') && !item.engineerAccountLinked) {
        html += `<button type="button" class="btn btn-sm btn-outline-primary text-nowrap" onclick="submitWorkRecordOnBehalf(${item.workRecordId})">${SES.escapeHtml(SES.i18n.t('workRecord.proxySubmit'))}</button>`;
    }
    // 確定済みの行は管理者だけが理由を残して1件ずつ解除できる（#1111）。
    // 権限の印はテンプレート側で管理者にだけ描画される。最終判定はサーバ側（403）。
    if (item.status === '確定' && document.getElementById('work-record-reopen-permission')) {
        html += `<button type="button" class="btn btn-sm btn-outline-warning text-nowrap" data-work-record-id="${item.workRecordId}" data-engineer-name="${SES.escapeHtml(item.engineerName || '-')}" onclick="reopenWorkRecord(this)">${SES.escapeHtml(SES.i18n.t('workRecord.btn.reopenOne'))}</button>`;
    }
    if (item.status === '提出済') {
        html += `<button type="button" class="btn btn-sm btn-outline-success text-nowrap" onclick="approveWorkRecord(${item.workRecordId})">${SES.escapeHtml(SES.i18n.t('workRecord.approve'))}</button>`;
        html += `<button type="button" class="btn btn-sm btn-outline-warning text-nowrap" onclick="rejectWorkRecord(${item.workRecordId})">${SES.escapeHtml(SES.i18n.t('workRecord.reject'))}</button>`;
    }
    html += `<button type="button" class="btn btn-sm btn-outline-secondary text-nowrap" onclick="showDaily(${item.workRecordId})">${SES.escapeHtml(SES.i18n.t('workRecord.btn.daily'))}</button>`;
    html += `<a class="btn btn-sm btn-outline-info text-nowrap" href="/api/work-records/${encodeURIComponent(item.workRecordId)}/report.pdf" target="_blank">PDF</a>`;
    html += '</div>';
    return html;
}

function renderWorkRecords(list, month) {
    const tbody = $('#work-record-table-body');
    tbody.empty();
    
    if (!list || list.length === 0) {
        tbody.append('<tr><td colspan="9" class="text-center text-muted py-4">' + SES.escapeHtml(SES.i18n.t('common.msg.noData'))
            + '<div class="small mt-1">' + SES.escapeHtml(SES.i18n.t('workRecord.emptyReason')) + '</div></td></tr>');
        return;
    }
    
    list.forEach(item => {
        // 保存可能なのは「未入力」「入力中」「差戻し」のみ（提出済・確定は編集不可）
        const editable = !item.status || item.status === '未入力' || item.status === '入力中' || item.status === '差戻し';
        const readonly = editable ? '' : 'readonly';
        // 読み取り専用の欄（提出済・確定）には保存handler自体を付けない（#764）。
        // クリックして離れるだけで保存が送られ、確定済みエラーになるのを防ぐ。
        const blurHandler = editable ? 'onblur="saveHours(this)"' : '';
        const hoursInput = `<input type="number" step="0.01" class="form-control form-control-sm form-control-dark bg-secondary text-white border-dark text-end tabular-nums actual-hours-input"
                                data-contract-id="${item.contractId}"
                                data-work-month="${SES.escapeHtml(month || '')}"
                                data-version="${item.version != null ? item.version : ''}"
                                data-original-value="${item.actualHours != null ? item.actualHours : ''}"
                                value="${item.actualHours != null ? item.actualHours : ''}"
                                aria-label="${SES.escapeHtml(SES.i18n.t('workRecord.table.actualHours', '実績(h)'))}：${SES.escapeHtml(item.engineerName || '')}"
                                ${readonly}
                                ${blurHandler}>`;

        const remarksInput = `<input type="text" class="form-control form-control-sm form-control-dark bg-secondary text-white border-dark remarks-input"
                                data-contract-id="${item.contractId}"
                                data-work-month="${SES.escapeHtml(month || '')}"
                                data-version="${item.version != null ? item.version : ''}"
                                data-original-value="${SES.escapeHtml(item.remarks || '')}"
                                value="${SES.escapeHtml(item.remarks || '')}"
                                aria-label="${SES.escapeHtml(SES.i18n.t('workRecord.table.remarks', '備考'))}：${SES.escapeHtml(item.engineerName || '')}"
                                ${readonly}
                                ${blurHandler}>`;

        // 紐付け有無は行に保持し、保存成功後の操作列再描画でも引き継ぐ（#733）。
        const tr = `
            <tr data-engineer-account-linked="${item.engineerAccountLinked ? 'true' : 'false'}">
                <td class="px-4 py-3" style="min-width: 200px;">
                    <div class="fw-bold text-white text-nowrap">${SES.escapeHtml(item.engineerName || '-')}</div>
                    <div class="small text-muted" style="overflow-wrap: anywhere;">${SES.escapeHtml(item.projectName || '-')}</div>
                </td>
                <td class="py-3 text-nowrap"><span class="font-monospace text-muted">${SES.escapeHtml(item.contractNo || '-')}</span></td>
                <td class="py-3 text-end tabular-nums text-muted small text-nowrap">
                    ${item.settlementHoursMin ? item.settlementHoursMin + 'h' : SES.i18n.t('workRecord.table.fixed')} ~ ${item.settlementHoursMax ? item.settlementHoursMax + 'h' : SES.i18n.t('workRecord.table.fixed')}
                </td>
                <td class="py-3 text-end tabular-nums">
                    ${hoursInput}
                </td>
                <td class="py-3 text-end tabular-nums text-nowrap text-accent-green fw-bold billing-amount-${item.contractId}">
                    ${item.billingAmount != null ? '¥' + item.billingAmount.toLocaleString() : '-'}
                </td>
                <td class="py-3 text-end tabular-nums text-nowrap text-white payment-amount-${item.contractId}">
                    ${item.paymentAmount != null ? '¥' + item.paymentAmount.toLocaleString() : '-'}
                </td>
                <td class="py-3 status-cell-${item.contractId}">
                    ${getStatusBadge(item.status)}
                </td>
                <td class="py-3">
                    ${remarksInput}
                </td>
                <td class="py-3 text-end actions-cell-${item.contractId}">
                    ${renderWorkRecordActions(item)}
                </td>
            </tr>
        `;
        tbody.append(tr);
    });
}

// 承認・差戻しの共通送信。業務エラーも通信エラーもブラウザ標準ダイアログではなく
// 画面内トーストで知らせる（#665）。
function postWorkRecordAction(url, options, successKey) {
    return fetch(url, options)
        .then(res => res.json())
        .then(data => {
            if (data.code === 200) {
                Toast.success(SES.i18n.t(successKey));
                loadWorkRecords();
            } else {
                Toast.error(data.message || SES.i18n.t('common.msg.saveFail'));
            }
        })
        .catch(error => {
            console.error(error);
            Toast.error(SES.i18n.t('common.msg.networkError'));
        });
}

function approveWorkRecord(id) {
    // 承認は確定・請求計算へ進むため、誤クリックで即時実行しない（#665）。
    return Swal.fire({
        title: SES.i18n.t('workRecord.approveConfirm.title'),
        text: SES.i18n.t('workRecord.approveConfirm.text'),
        icon: 'question',
        showCancelButton: true,
        confirmButtonColor: '#198754',
        confirmButtonText: SES.i18n.t('workRecord.approve'),
        cancelButtonText: SES.i18n.t('common.back', '戻る')
    }).then(result => {
        if (!result.isConfirmed) return;
        return postWorkRecordAction(`/api/work-records/${encodeURIComponent(id)}/approve`,
            { method: 'POST', headers: SES.csrf.header() }, 'workRecord.toast.approved');
    });
}

function submitWorkRecordOnBehalf(id) {
    return Swal.fire({
        title: SES.i18n.t('workRecord.proxySubmitConfirm.title'),
        text: SES.i18n.t('workRecord.proxySubmitConfirm.text'),
        icon: 'question',
        showCancelButton: true,
        confirmButtonText: SES.i18n.t('workRecord.proxySubmit'),
        cancelButtonText: SES.i18n.t('common.back', '戻る')
    }).then(result => {
        if (!result.isConfirmed) return;
        return postWorkRecordAction(`/api/work-records/${encodeURIComponent(id)}/submit`,
            { method: 'POST', headers: SES.csrf.header() }, 'workRecord.toast.proxySubmitted');
    });
}

function rejectWorkRecord(id) {
    // 差戻しコメントはサーバでもtrim後必須・500文字以内。入力時点で同じ条件を示す（#665）。
    return Swal.fire({
        title: SES.i18n.t('workRecord.rejectConfirm.title'),
        text: SES.i18n.t('workRecord.rejectConfirm.text'),
        icon: 'warning',
        input: 'textarea',
        inputLabel: SES.i18n.t('my.timesheet.rejectComment', '差戻しコメント'),
        inputAttributes: { maxlength: 500 },
        inputValidator: value => value && value.trim()
            ? undefined
            : SES.i18n.t('error.workRecord.rejectCommentRequired'),
        showCancelButton: true,
        confirmButtonColor: '#d97706',
        confirmButtonText: SES.i18n.t('workRecord.reject'),
        cancelButtonText: SES.i18n.t('common.back', '戻る')
    }).then(result => {
        if (!result.isConfirmed) return;
        return postWorkRecordAction(`/api/work-records/${encodeURIComponent(id)}/reject`, {
            method: 'POST',
            headers: Object.assign({ 'Content-Type': 'application/json' }, SES.csrf.header()),
            body: JSON.stringify({ comment: String(result.value || '').trim() })
        }, 'workRecord.toast.rejected');
    });
}

function getStatusBadge(status) {
    if (!status) {
        return `<span class="status-badge status-secondary">${SES.escapeHtml(SES.i18n.t('workRecord.status.未入力'))}</span>`;
    }
    let cls = 'status-secondary';
    if (status === '入力中') cls = 'status-primary';
    else if (status === '提出済') cls = 'status-info';
    else if (status === '差戻し') cls = 'status-warning';
    else if (status === '確定') cls = 'status-success';
    return `<span class="status-badge ${cls}">${SES.escapeHtml(SES.i18n.t('workRecord.status.' + status, status))}</span>`;
}

function saveHours(element) {
    // 読み取り専用の欄からは保存しない（#764。描画側でhandlerを付けないのに加え、
    // 古いDOMや直接呼出しでも確定済み・提出済の行へPUTを送らない）。
    if (element && element.readOnly) return;
    const row = $(element).closest('tr');
    const contractId = $(element).data('contract-id');
    const actualHoursStr = row.find('.actual-hours-input').val();
    const remarks = row.find('.remarks-input').val();
    // 保存先は対象月欄の現在値ではなく、この行を描画した月（#619）。
    // 欄を離れる時の保存が、変えただけの新しい月へ実績を作らないようにする。
    const month = $(element).attr('data-work-month') || workRecordDisplayedMonth;
    if (!month) return;

    // 値を変えていない欄を離れただけでは保存しない（#764）。
    // 実績時間は 40 と 40.00 のような表記違いを未変更として扱う。
    const originalHours = row.find('.actual-hours-input').attr('data-original-value') || '';
    const originalRemarks = row.find('.remarks-input').attr('data-original-value') || '';
    const currentHours = (actualHoursStr || '').trim();
    const hoursUnchanged = (currentHours === '' && originalHours.trim() === '')
        || (currentHours !== '' && originalHours.trim() !== ''
            && Number(currentHours) === Number(originalHours));
    if (hoursUnchanged && (remarks || '') === originalRemarks) return;

    if (!actualHoursStr || !actualHoursStr.trim()) {
        // 実績時間はサーバー側で必須のため、空のままでは備考だけの保存もできない。
        // 未変更の空行を通過しただけなら通知せず、備考入力や実績の消去など変更がある場合だけ
        // 保存されていないことを知らせる。入力は消さないので、実績時間を入れれば備考も一緒に保存できる。
        if (originalHours.trim() !== '' || (remarks || '') !== originalRemarks) {
            Toast.warning(SES.i18n.t('workRecord.msg.actualHoursRequiredForSave'));
        }
        return;
    }

    const data = {
        contractId: contractId,
        workMonth: month,
        actualHours: parseFloat(actualHoursStr),
        remarks: remarks
    };
    // jQueryの.data()は初回値をキャッシュするため、保存成功後に更新した属性を読めるようattrで取る（#620）。
    const versionAttr = $(element).attr('data-version');
    if (versionAttr !== undefined && versionAttr !== null && versionAttr !== '') {
        data.version = parseInt(versionAttr, 10);
    }

    $.ajax({
        url: '/api/work-records',
        method: 'PUT',
        contentType: 'application/json',
        data: JSON.stringify(data),
        success: function(res) {
            if (res.code === 200 && res.data) {
                const rec = res.data;
                row.find('.billing-amount-' + contractId).text(rec.billingAmount != null ? '¥' + rec.billingAmount.toLocaleString() : '-');
                row.find('.payment-amount-' + contractId).text(rec.paymentAmount != null ? '¥' + rec.paymentAmount.toLocaleString() : '-');
                row.find('.status-cell-' + contractId).html(getStatusBadge(rec.status));
                // 紐付けのある要員に保存後だけ代理提出ボタンが出ないよう、行の保持値を渡す（#733）。
                row.find('.actions-cell-' + contractId).html(renderWorkRecordActions({
                    workRecordId: rec.id,
                    status: rec.status,
                    engineerAccountLinked: row.attr('data-engineer-account-linked') === 'true'
                }));
                // 保存成功後に version を進め、次の編集で競合しないようにする
                if (rec.version != null) {
                    row.find('.actual-hours-input, .remarks-input').attr('data-version', rec.version);
                }
                // 保存済みの値を基準にし、空欄警告の変更検知が古い値と比較しないようにする
                row.find('.actual-hours-input').attr('data-original-value', actualHoursStr);
                row.find('.remarks-input').attr('data-original-value', remarks || '');
                if (rec.id != null) delete dailyCache[rec.id]; // 日次明細を再取得させ、古い内訳の表示を防ぐ
                Toast.success(SES.i18n.t('common.msg.saveSuccess'));
            } else {
                // 確定済み月の編集など業務エラーをユーザーに表示する
                Toast.error(res.message || SES.i18n.t('common.msg.saveFail'));
            }
        },
        error: function(err) {
            console.error(err);
            if (err.responseJSON && err.responseJSON.message) {
                Toast.error(err.responseJSON.message);
            } else {
                Toast.error(SES.i18n.t('common.msg.saveFail'));
            }
        }
    });
}

function confirmMonth() {
    // 月次確定も表示中の月に対して行う（対象月欄だけ変えた状態で別の月を確定しない。#619）。
    // 取得中・取得失敗で表示中の月が無い時は、対象月欄へ落とさず確定させない。
    const month = workRecordDisplayedMonth;
    if (!month) return;
    if (workRecordMonthEmpty) {
        Toast.info(SES.i18n.t('workRecord.confirm.empty', { month }));
        return;
    }

    Swal.fire({
        title: SES.i18n.t('workRecord.confirm.title'),
        text: SES.i18n.t('workRecord.confirm.message', { month }),
        icon: 'warning',
        showCancelButton: true,
        confirmButtonColor: '#198754',
        cancelButtonColor: '#6c757d',
        confirmButtonText: SES.i18n.t('common.btn.confirm'),
        cancelButtonText: SES.i18n.t('common.btn.cancel')
    }).then((result) => {
        if (result.isConfirmed) {
            $.ajax({
                url: '/api/work-records/confirm?month=' + month,
                method: 'POST',
                success: function(res) {
                    if (res.code === 200) {
                        Toast.success(SES.i18n.t('workRecord.msg.confirmSuccess'));
                        $('#workMonth').val(month);
                        loadWorkRecords(); // reload to reflect readonly state
                    } else {
                        Toast.error(res.message || SES.i18n.t('workRecord.msg.confirmFail'));
                    }
                },
                error: function(err) {
                    console.error(err);
                    Toast.error((err.responseJSON && err.responseJSON.message) || SES.i18n.t('workRecord.msg.confirmFail'));
                }
            });
        }
    });
}

// 確定解除（#1111）: 理由は必須・200文字以内で、サーバ側でも同じ条件で検証され監査ログに残る。
// 確認ダイアログで理由を聞き、空のままでは実行させない。
function promptWorkRecordReopenReason(title, text, confirmText) {
    return Swal.fire({
        title: title,
        text: text,
        icon: 'warning',
        input: 'textarea',
        inputLabel: SES.i18n.t('workRecord.reopen.reasonLabel'),
        inputAttributes: { maxlength: 200 },
        inputValidator: value => value && value.trim()
            ? undefined
            : SES.i18n.t('error.workRecord.reopenReasonRequired'),
        showCancelButton: true,
        confirmButtonColor: '#d97706',
        confirmButtonText: confirmText,
        cancelButtonText: SES.i18n.t('common.btn.cancel')
    }).then(result => result.isConfirmed ? String(result.value || '').trim() : null);
}

function postWorkRecordReopen(month, body) {
    return postWorkRecordAction('/api/work-records/reopen?month=' + encodeURIComponent(month), {
        method: 'POST',
        headers: Object.assign({ 'Content-Type': 'application/json' }, SES.csrf.header()),
        body: JSON.stringify(body)
    }, 'workRecord.toast.reopened');
}

// 月次確定解除: 表示中の月の確定行すべてが対象（対象月欄だけ変えた状態では解除しない。#619と同じ正本）。
function reopenMonth() {
    const month = workRecordDisplayedMonth;
    if (!month) return;
    return promptWorkRecordReopenReason(
        SES.i18n.t('workRecord.reopen.title'),
        SES.i18n.t('workRecord.reopen.text', { month }),
        SES.i18n.t('workRecord.btn.reopenMonth')
    ).then(reason => {
        if (!reason) return;
        return postWorkRecordReopen(month, { reason: reason });
    });
}

// 1件だけの確定解除: 他の確定行・そのBP支払には触れない。
function reopenWorkRecord(button) {
    const month = workRecordDisplayedMonth;
    if (!month || !button) return;
    const workRecordId = Number(button.dataset.workRecordId);
    if (!workRecordId) return;
    return promptWorkRecordReopenReason(
        SES.i18n.t('workRecord.reopenOne.title'),
        SES.i18n.t('workRecord.reopenOne.text', { month, name: button.dataset.engineerName || '-' }),
        SES.i18n.t('workRecord.btn.reopenOne')
    ).then(reason => {
        if (!reason) return;
        return postWorkRecordReopen(month, { workRecordId: workRecordId, reason: reason });
    });
}

const dailyCache = {};
function showDaily(id) {
    if (dailyCache[id]) {
        renderDailyModal(dailyCache[id]);
        return;
    }
    fetch(`/api/work-records/${id}/daily`)
        .then(res => res.json()).then(data => {
            if (data.code === 200) {
                dailyCache[id] = data.data;
                renderDailyModal(data.data);
            } else {
                Toast.error(data.message);
            }
        }).catch(err => Toast.error('Failed to load'));
}

function formatDailyTime(val) {
    if (!val) return '';
    return String(val).substring(0, 5);
}

function renderDailyModal(list) {
    let rows = list.map(d => `<tr>
        <td class="text-nowrap">${SES.escapeHtml(d.workDate || '')}</td>
        <td class="text-nowrap">${SES.escapeHtml(formatDailyTime(d.startTime))}</td>
        <td class="text-nowrap">${SES.escapeHtml(formatDailyTime(d.endTime))}</td>
        <td class="text-end text-nowrap">${d.breakMinutes || 0}</td>
        <td class="text-end text-nowrap">${d.workedHours || 0}</td>
        <td>${SES.escapeHtml(d.remarks || '')}</td>
    </tr>`).join('');
    if (!rows) rows = `<tr><td colspan="6" class="text-center text-muted">${SES.escapeHtml(SES.i18n.t('workRecord.daily.empty'))}</td></tr>`;
    const html = `<div class="table-responsive" style="max-height: 55vh; overflow-y: auto;"><table class="table table-sm table-bordered text-start mb-0">
        <thead class="table-dark sticky-top"><tr>
            <th class="text-nowrap">${SES.escapeHtml(SES.i18n.t('workRecord.daily.date'))}</th>
            <th class="text-nowrap">${SES.escapeHtml(SES.i18n.t('workRecord.daily.start'))}</th>
            <th class="text-nowrap">${SES.escapeHtml(SES.i18n.t('workRecord.daily.end'))}</th>
            <th class="text-end text-nowrap">${SES.escapeHtml(SES.i18n.t('workRecord.daily.break'))}</th>
            <th class="text-end text-nowrap">${SES.escapeHtml(SES.i18n.t('workRecord.daily.hours'))}</th>
            <th>${SES.escapeHtml(SES.i18n.t('workRecord.daily.remarks'))}</th>
        </tr></thead>
        <tbody>${rows}</tbody>
    </table></div>`;
    Swal.fire({
        title: SES.i18n.t('workRecord.daily.title'),
        html: html,
        width: 'min(820px, 94vw)',
        showConfirmButton: true,
        confirmButtonText: SES.i18n.t('common.close'),
        ...(SES.swal && typeof SES.swal.themeConfig === 'function' ? SES.swal.themeConfig() : {})
    });
}
