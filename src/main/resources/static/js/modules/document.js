/**
 * 法定文書台帳モジュール JS (T024)
 */
$(document).ready(function () {
    if ($('#documentTable').length) {
        loadDocuments(1);

        $('#searchForm').on('submit', function (e) {
            e.preventDefault();
            loadDocuments(1);
        });
    }

    if ($('#disposalTable').length) {
        initDisposalList();
    }

    if ($('#documentId').length && $('#documentId').val()) {
        loadDocumentDetail($('#documentId').val());
    }
});

function documentRangeError(query) {
    if (query.startDate && query.endDate && query.endDate < query.startDate) return 'validation.dateRange';
    if (query.minAmount && query.maxAmount && Number(query.maxAmount) < Number(query.minAmount)) {
        return 'error.document.amountRange';
    }
    return null;
}

function loadDocuments(page) {
    const formData = $('#searchForm').serializeArray();
    let queryParams = { page: page, pageSize: 20 };
    $.each(formData, function (_, item) {
        if (item.value) {
            queryParams[item.name] = item.value;
        }
    });

    // 期間・金額の前後が逆だと必ず0件になるため、0件と見分けられるように理由を出す（#1820）
    const rangeError = documentRangeError(queryParams);
    if (rangeError) {
        const reason = SES.i18n.t(rangeError);
        SES.toast.error(reason);
        // 前の条件の結果を、今の条件の結果と見誤らせない
        $('#documentTableBody').html('<tr><td colspan="10" class="text-center py-4 text-warning">' + escapeHtml(reason) + '</td></tr>');
        $('#paginationInfo').text('');
        $('#paginationNav').empty();
        return;
    }

    $.ajax({
        url: '/api/documents',
        type: 'GET',
        data: queryParams,
        success: function (res) {
            if (res.code === 200) {
                renderTable(res.data);
            } else {
                SES.toast.error(res.message || SES.i18n.t('js.common.error_fetch', 'データの取得に失敗しました'));
            }
        },
        error: function (xhr) {
            // サーバーのエラーメッセージは common.js のグローバル処理が1件だけ表示する。
            // HTTP応答がある失敗（403等）を「通信エラー」と重ねて誤表示しない（#850・#455）。
            // 応答自体が無い通信失敗のときだけここで出す。
            if (!xhr || !xhr.status) {
                SES.toast.error(SES.i18n.t('common.msg.networkError', '通信エラーが発生しました'));
            }
        }
    });
}

function renderTable(pageData) {
    const $tbody = $('#documentTableBody');
    $tbody.empty();

    if (!pageData.records || pageData.records.length === 0) {
        $tbody.append('<tr><td colspan="10" class="text-center py-4 text-muted">' + escapeHtml(SES.i18n.t('document.list.empty', '条件に該当する文書が見つかりません')) + '</td></tr>');
        $('#paginationInfo').text(SES.i18n.t('common.page.totalZero', '全 0 件'));
        $('#paginationNav').empty();
        return;
    }

    $.each(pageData.records, function (_, doc) {
        const typeBadge = '<span class="badge bg-body-secondary text-body border fw-normal text-nowrap">' + escapeHtml(doc.documentTypeName || doc.documentType) + '</span>';
        const statusBadge = getStatusBadge(doc.status);
        const holdBadge = doc.legalHoldFlag === 1
            ? '<span class="status-badge status-warning text-nowrap"><i class="bi bi-shield-lock me-1"></i>' + escapeHtml(SES.i18n.t('document.detail.holdActive', 'Hold中')) + '</span>'
            : '<span class="status-badge status-secondary text-nowrap">' + escapeHtml(SES.i18n.t('document.detail.holdNone', 'なし')) + '</span>';

        const amountFormatted = doc.amount ? '¥' + Number(doc.amount).toLocaleString() : '-';

        const tr = `
            <tr>
                <td class="text-nowrap">${doc.id}</td>
                <td class="text-nowrap">${typeBadge}</td>
                <td style="max-width: 280px;">
                    <div class="fw-bold">${escapeHtml(doc.title || '-')}</div>
                    <small class="text-muted text-break">${escapeHtml(doc.documentNo || '')}</small>
                </td>
                <td>${escapeHtml(doc.counterpartyNameSnapshot || '-')}</td>
                <td class="text-nowrap">${doc.transactionDate || '-'}</td>
                <td class="text-end text-nowrap fw-bold">${amountFormatted}</td>
                <td class="text-nowrap">${statusBadge}</td>
                <td class="text-nowrap">${doc.retentionUntil || '<span class="text-muted small">' + escapeHtml(SES.i18n.t('document.detail.retentionShort', '未確定')) + '</span>'}</td>
                <td class="text-nowrap">${holdBadge}</td>
                <td class="text-end text-nowrap">
                    <a href="/document/detail/${doc.id}" class="btn btn-outline-primary btn-sm text-nowrap"><i class="bi bi-eye me-1"></i>${escapeHtml(SES.i18n.t('common.detail', '詳細'))}</a>
                </td>
            </tr>
        `;
        $tbody.append(tr);
    });

    $('#paginationInfo').text(SES.i18n.t('common.page.infoWithPages', [pageData.total, pageData.current, pageData.pages]));
    renderPagination(pageData);
}

function getStatusBadge(status) {
    switch (status) {
        case 'DRAFT': return '<span class="status-badge status-info text-nowrap">' + escapeHtml(SES.i18n.t('document.statusBadge.draft', '下書き')) + '</span>';
        case 'CONFIRMED': return '<span class="status-badge status-success text-nowrap">' + escapeHtml(SES.i18n.t('document.statusBadge.confirmed', '確定')) + '</span>';
        case 'AMENDED': return '<span class="status-badge status-warning text-nowrap">' + escapeHtml(SES.i18n.t('document.statusBadge.amended', '訂正済')) + '</span>';
        case 'CANCELLED': return '<span class="status-badge status-secondary text-nowrap">' + escapeHtml(SES.i18n.t('document.statusBadge.cancelled', '取消')) + '</span>';
        case 'DISPOSED': return '<span class="status-badge status-danger text-nowrap">' + escapeHtml(SES.i18n.t('document.statusBadge.disposed', '廃棄済')) + '</span>';
        case 'ARCHIVED': return '<span class="status-badge status-secondary text-nowrap">' + escapeHtml(SES.i18n.t('document.status.archived', 'アーカイブ済')) + '</span>';
        default: return '<span class="status-badge status-secondary text-nowrap">' + escapeHtml(status || '-') + '</span>';
    }
}

function renderPagination(pageData) {
    const $nav = $('#paginationNav');
    $nav.empty();
    if (pageData.pages <= 1) return;

    let $ul = $('<ul class="pagination pagination-sm mb-0"></ul>');

    // 前へ
    let prevDisabled = pageData.current === 1 ? 'disabled' : '';
    $ul.append(`<li class="page-item ${prevDisabled}"><a class="page-link" href="#" onclick="loadDocuments(${pageData.current - 1}); return false;">${escapeHtml(SES.i18n.t('common.page.prev', '前へ'))}</a></li>`);

    for (let i = 1; i <= pageData.pages; i++) {
        let active = i === pageData.current ? 'active' : '';
        $ul.append(`<li class="page-item ${active}"><a class="page-link" href="#" onclick="loadDocuments(${i}); return false;">${i}</a></li>`);
    }

    // 次へ
    let nextDisabled = pageData.current === pageData.pages ? 'disabled' : '';
    $ul.append(`<li class="page-item ${nextDisabled}"><a class="page-link" href="#" onclick="loadDocuments(${pageData.current + 1}); return false;">${escapeHtml(SES.i18n.t('common.page.next', '次へ'))}</a></li>`);

    $nav.append($ul);
}

// 税務用ZIP一括エクスポート（#309）。現在の検索条件で /api/documents/export/zip を呼び、
// 失敗時はサーバのエラーメッセージ（件数上限・同時実行上限等）を toast で表示する。
function exportZip() {
    const params = new URLSearchParams();
    $.each($('#searchForm').serializeArray(), function (_, item) {
        if (item.value) {
            params.set(item.name, item.value);
        }
    });
    const query = params.toString();
    fetch('/api/documents/export/zip' + (query ? '?' + query : ''), {
        headers: { 'Accept': 'application/zip' }
    }).then(function (res) {
        if (!res.ok) {
            return res.json().catch(function () { return null; }).then(function (body) {
                throw new Error((body && body.message)
                    || SES.i18n.t('document.export.failed', 'ZIPエクスポートに失敗しました'));
            });
        }
        return res.blob();
    }).then(function (blob) {
        const url = URL.createObjectURL(blob);
        const a = document.createElement('a');
        a.href = url;
        a.download = 'tax_documents_export.zip';
        document.body.appendChild(a);
        a.click();
        a.remove();
        URL.revokeObjectURL(url);
    }).catch(function (e) {
        SES.toast.error(SES.errorText(e, SES.i18n.t('document.export.failed', 'ZIPエクスポートに失敗しました')));
    });
}

function resetSearch() {
    $('#searchForm')[0].reset();
    loadDocuments(1);
}

function loadDocumentDetail(id) {
    $.ajax({
        url: '/api/documents/' + id,
        type: 'GET',
        success: function (res) {
            if (res.code === 200) {
                renderDetail(res.data);
            } else {
                renderDetailLoadFailed();
                SES.toast.error(res.message || SES.i18n.t('document.msg.detailFetchFailed', '詳細データの取得に失敗しました'));
            }
        },
        error: function (xhr) {
            renderDetailLoadFailed();
            // サーバーのエラーメッセージは common.js のグローバル処理が1件だけ表示する。
            // HTTP応答がある失敗（403等）を「通信エラー」と重ねて誤表示しない（#850・#455）。
            // 応答自体が無い通信失敗のときだけここで出す。
            if (!xhr || !xhr.status) {
                SES.toast.error(SES.i18n.t('common.msg.networkError', '通信エラーが発生しました'));
            }
        }
    });
}

// 詳細取得に失敗したら版履歴の「読み込み中...」を失敗表示へ切り替える（#850）。
function renderDetailLoadFailed() {
    $('#versionTableBody').html('<tr><td colspan="7" class="text-center py-4 text-muted">'
        + escapeHtml(SES.i18n.t('document.msg.detailFetchFailed', '詳細データの取得に失敗しました'))
        + '</td></tr>');
}

// 業務リンク種別の表示名（#312）。未知の種別はコードをそのまま表示する。
function linkTypeLabel(targetType) {
    switch (targetType) {
        case 'CONTRACT': return SES.i18n.t('document.linkType.contract', '契約');
        case 'SALES_ORDER': return SES.i18n.t('document.linkType.salesOrder', '注文');
        case 'QUOTATION': return SES.i18n.t('document.linkType.quotation', '見積');
        case 'INVOICE': return SES.i18n.t('document.linkType.invoice', '請求書');
        case 'ENGINEER': return SES.i18n.t('document.linkType.engineer', '要員');
        case 'PROJECT': return SES.i18n.t('document.linkType.project', '案件');
        case 'CUSTOMER': return SES.i18n.t('document.linkType.customer', '顧客');
        case 'BP': return SES.i18n.t('document.linkType.bp', 'BP会社');
        case 'BP_PAYMENT': return SES.i18n.t('document.linkType.bpPayment', 'BP支払');
        case 'WORK_RECORD': return SES.i18n.t('document.linkType.workRecord', '稼働実績');
        case 'SERVICE_REQUEST': return SES.i18n.t('document.linkType.serviceRequest', 'サービスリクエスト');
        case 'CERTIFICATION_RECORD': return SES.i18n.t('document.linkType.certificationRecord', '資格記録');
        case 'RESUME_INGESTION': return SES.i18n.t('document.linkType.resumeIngestion', '履歴・スキルシート取込');
        case 'ASSET_ASSIGNMENT': return SES.i18n.t('document.linkType.assetAssignment', '資産貸与');
        case 'ASSET_LOST_INCIDENT': return SES.i18n.t('document.linkType.assetLostIncident', '資産紛失');
        case 'EXPENSE_REQUEST': return SES.i18n.t('document.linkType.expenseRequest', '経費申請');
        case 'IMPORT_JOB': return SES.i18n.t('document.linkType.importJob', '取込ジョブ');
        default: return targetType || '-';
    }
}

// 版の取得経路の表示名（#312）。未知の経路はコードをそのまま表示する。
function sourceTypeLabel(sourceType) {
    switch (sourceType) {
        case 'GENERATED':
        case 'LABOR_CONDITION_NOTICE': return SES.i18n.t('document.sourceType.generated', 'システム発行');
        case 'RECEIVED': return SES.i18n.t('document.sourceType.received', '受領');
        case 'MANUAL': return SES.i18n.t('document.sourceType.manual', '手動登録');
        case 'CLOUDSIGN_SIGNED': return SES.i18n.t('document.sourceType.cloudsignSigned', '電子署名済');
        case 'CLOUDSIGN_CERT': return SES.i18n.t('document.sourceType.cloudsignCert', '合意締結証明');
        case 'COMPLIANCE_DELIVERY_RENDITION': return SES.i18n.t('document.sourceType.complianceDeliveryRendition', 'コンプライアンス交付');
        case 'EML': return SES.i18n.t('document.sourceType.eml', 'メール取込');
        case 'PASTE': return SES.i18n.t('document.sourceType.paste', '貼り付け取込');
        default: return sourceType || '-';
    }
}

function retentionUntilText(doc) {
    if (doc.retentionUntil) {
        return doc.retentionUntil;
    }
    const confirmed = doc.status === 'CONFIRMED' || doc.status === 'AMENDED';
    if (confirmed && doc.retentionYears != null) {
        if (doc.retentionStartRule === 'RESIGNATION_DATE') {
            return SES.i18n.t('document.detail.retentionPendingResignation', [doc.retentionYears]);
        }
        if (doc.retentionStartRule === 'CLOSED_AT') {
            return SES.i18n.t('document.detail.retentionPendingContractEnd', [doc.retentionYears]);
        }
        if (doc.retentionStartRule === 'DISPATCH_END') {
            return SES.i18n.t('document.detail.retentionPendingDispatchEnd', [doc.retentionYears]);
        }
    }
    return SES.i18n.t('document.detail.retentionUndecided', '未確定 (確定後に自動算出)');
}

function renderDetail(doc) {
    $('#docTitleHeader').text(doc.title || SES.i18n.t('document.detail.title', '文書詳細'));
    $('#detailDocId').text(doc.id);
    $('#detailDocType').html('<span class="badge bg-secondary">' + (doc.documentTypeName || doc.documentType) + '</span>');
    $('#detailDocNo').text(doc.documentNo || '-');
    $('#detailTitle').text(doc.title || '-');
    $('#detailCounterparty').text(doc.counterpartyNameSnapshot || '-');
    $('#detailTransactionDate').text(doc.transactionDate || '-');
    $('#detailAmount').text(doc.amount ? '¥' + Number(doc.amount).toLocaleString() : '-');
    $('#detailStatus').html(getStatusBadge(doc.status));
    $('#detailRetentionUntil').text(retentionUntilText(doc));
    $('#detailLegalHold').html(doc.legalHoldFlag === 1 ? '<span class="badge bg-warning text-dark"><i class="bi bi-shield-lock me-1"></i>' + escapeHtml(SES.i18n.t('document.detail.holdActive', 'Hold中')) + '</span>' : '<span class="badge bg-light text-dark">' + escapeHtml(SES.i18n.t('document.detail.holdNone', 'なし')) + '</span>');

    // ボタンの状態制御。操作できない人には出さない（#1507。サーバー側でも拒否する）
    $('#toggleHoldBtn').toggleClass('d-none', !doc.operable);
    $('#requestDisposalBtn').toggleClass('d-none', !doc.operable);
    $('#toggleHoldBtn').attr('data-legal-hold', doc.legalHoldFlag === 1 ? '1' : '0');
    if (doc.legalHoldFlag === 1) {
        $('#toggleHoldBtn').removeClass('btn-warning').addClass('btn-outline-warning').html('<i class="bi bi-shield-slash me-1"></i>' + escapeHtml(SES.i18n.t('document.button.releaseLegalHold', '法的ホールド解除')));
        $('#requestDisposalBtn').prop('disabled', true);
    } else {
        $('#toggleHoldBtn').removeClass('btn-outline-warning').addClass('btn-warning').html('<i class="bi bi-shield-lock me-1"></i>' + escapeHtml(SES.i18n.t('document.button.legalHold', '法的ホールド設定')));
        // 保存期限未経過・未確定の文書は廃棄申請できない（#791。サーバー側でも拒否する）
        const today = doc.serverToday || SES.util.getLocalDateString();
        $('#requestDisposalBtn').prop('disabled',
            doc.status === 'DISPOSED' || !doc.retentionUntil || doc.retentionUntil > today
            || isOpenDisposal(doc.disposalRequestStatus));
    }

    // 廃棄申請の状況（#986）。廃棄済の文書は状態のバッジで分かるため、進行中のときだけ添える。
    $('#detailDisposal').html(isOpenDisposal(doc.disposalRequestStatus)
        ? '<span class="status-badge status-warning text-nowrap">' + escapeHtml(doc.disposalRequestStatus === 'APPROVED'
            ? SES.i18n.t('document.disposal.approvedWaiting', '廃棄承認済み（未実行）')
            : SES.i18n.t('document.disposal.inProgress', '廃棄申請中')) + '</span>' : '');
    $('#detailDisposalLink').toggleClass('d-none', !doc.disposalRequestId)
        .attr('href', '/document/disposal?requestId=' + encodeURIComponent(doc.disposalRequestId || ''));

    // 版履歴レンダリング
    const $vBody = $('#versionTableBody');
    $vBody.empty();
    if (doc.versions && doc.versions.length > 0) {
        $.each(doc.versions, function (_, v) {
            const scanBadge = v.scanStatus === 'CLEAN' ? '<span class="badge bg-success">CLEAN</span>' : '<span class="badge bg-danger">' + v.scanStatus + '</span>';
            const tr = `
                <tr>
                    <td class="fw-bold">v${v.versionNo}</td>
                    <td>${escapeHtml(v.originalName || '-')}</td>
                    <td>${formatBytes(v.sizeBytes)}</td>
                    <td><code class="small" title="${v.sha256}">${v.sha256 ? v.sha256.substring(0, 12) + '...' : '-'}</code></td>
                    <td><span class="badge bg-light text-dark">${escapeHtml(sourceTypeLabel(v.sourceType))}</span></td>
                    <td>${scanBadge}</td>
                    <td class="text-center">
                        ${doc.status === 'DISPOSED'
                            ? '<span class="text-muted small">' + escapeHtml(SES.i18n.t('error.document.disposedFileGone', '廃棄済のためファイルはありません')) + '</span>'
                            : `<button type="button" class="btn btn-outline-success btn-sm btn-version-download" data-version="${v.versionNo}" data-name="${escapeHtml(v.originalName || 'document.pdf')}"><i class="bi bi-download"></i> DL</button>`}
                    </td>
                </tr>
            `;
            $vBody.append(tr);
        });
        // 直接遷移するとエラー時に JSON の文字だけのページになるため、共通 download で理由を出す（#1003）。
        $vBody.find('.btn-version-download').on('click', function () {
            SES.download('/api/documents/' + encodeURIComponent(doc.id) + '/versions/'
                + encodeURIComponent($(this).data('version')) + '/download', $(this).attr('data-name'));
        });
    } else {
        $vBody.append('<tr><td colspan="7" class="text-center py-3 text-muted">' + escapeHtml(SES.i18n.t('document.detail.noVersions', '版履歴がありません')) + '</td></tr>');
    }

    // 業務リンク
    const $linkList = $('#linkList');
    $linkList.empty();
    if (doc.links && doc.links.length > 0) {
        $.each(doc.links, function (_, link) {
            // 内部コード・内部IDではなく業務表示名で表示する（#312）
            const label = linkTypeLabel(link.targetType) + (link.targetName ? ' ' + link.targetName : '');
            const labelHtml = link.targetUrl
                ? '<a href="' + escapeHtml(link.targetUrl) + '">' + escapeHtml(label) + '</a>'
                : escapeHtml(label);
            $linkList.append(`<li class="list-group-item d-flex justify-content-between align-items-center">
                <span><i class="bi bi-link me-2 text-primary"></i>${labelHtml}</span>
                <span class="badge bg-light text-dark small">${link.createdAt ? link.createdAt.substring(0, 10) : ''}</span>
            </li>`);
        });
    } else {
        $linkList.append('<li class="list-group-item text-muted small">' + escapeHtml(SES.i18n.t('document.detail.noLinks', '紐付けエンティティなし')) + '</li>');
    }
}

function toggleLegalHold() {
    const id = $('#documentId').val();
    // 現在Hold中でなければ設定、Hold中なら解除（文言でなく data 属性で判定する。#678）
    const setHold = $('#toggleHoldBtn').attr('data-legal-hold') !== '1';

    Swal.fire({
        title: setHold ? SES.i18n.t('document.legalHold.setConfirmTitle', '法的ホールドを設定しますか？')
            : SES.i18n.t('document.legalHold.releaseConfirmTitle', '法的ホールドを解除しますか？'),
        text: setHold ? SES.i18n.t('document.legalHold.setConfirmText', 'ホールド中の文書は保存期限が過ぎても自動廃棄されません。')
            : SES.i18n.t('document.legalHold.releaseConfirmText', 'ホールドを解除します。'),
        icon: 'warning',
        showCancelButton: true,
        confirmButtonText: SES.i18n.t('document.legalHold.execute', '実行'),
        cancelButtonText: SES.i18n.t('common.btn.cancel', 'キャンセル')
    }).then((result) => {
        if (result.isConfirmed) {
            $.ajax({
                url: `/api/documents/${id}/legal-hold?hold=${setHold}&reason=画面操作`,
                type: 'POST',
                success: function (res) {
                    if (res.code === 200) {
                        SES.toast.success(setHold ? SES.i18n.t('document.legalHold.setDone', '法的ホールドを設定しました')
                            : SES.i18n.t('document.legalHold.releaseDone', '法的ホールドを解除しました'));
                        loadDocumentDetail(id);
                    } else {
                        SES.toast.error(res.message || SES.i18n.t('document.msg.operationFailed', '操作に失敗しました'));
                    }
                },
                error: function (xhr) {
                    // #850: HTTP応答がある失敗は共通処理のサーバー文言だけにし、通信エラーと重ねない
                    if (!xhr || !xhr.status) {
                        SES.toast.error(SES.i18n.t('common.msg.networkError', '通信エラーが発生しました'));
                    }
                }
            });
        }
    });
}

function openDisposalModal() {
    $('#disposalReason').val('');
    const modal = new bootstrap.Modal(document.getElementById('disposalModal'));
    modal.show();
}

function submitDisposalRequest() {
    const id = $('#documentId').val();
    const reason = $('#disposalReason').val().trim();
    if (!reason) {
        SES.toast.error(SES.i18n.t('document.disposal.reasonRequired', '廃棄申請理由を入力してください'));
        return;
    }

    $.ajax({
        url: `/api/documents/${id}/disposal?reason=${encodeURIComponent(reason)}`,
        type: 'POST',
        success: function (res) {
            if (res.code === 200) {
                bootstrap.Modal.getInstance(document.getElementById('disposalModal')).hide();
                SES.toast.success(SES.i18n.t('document.disposal.sent', '廃棄申請を送信しました'));
                loadDocumentDetail(id);
            } else {
                SES.toast.error(res.message || SES.i18n.t('document.disposal.sendFailed', '申請送信に失敗しました'));
            }
        },
        error: function (xhr) {
            // サーバーのエラーメッセージは common.js のグローバル処理が1件だけ表示する。
            // HTTP応答がある失敗（403等）を「通信エラー」と重ねて誤表示しない（#850・#455）。
            // 応答自体が無い通信失敗のときだけここで出す。
            if (!xhr || !xhr.status) {
                SES.toast.error(SES.i18n.t('common.msg.networkError', '通信エラーが発生しました'));
            }
        }
    });
}

function isOpenDisposal(status) {
    return status === 'PENDING' || status === 'APPROVED';
}

/* ---- 廃棄申請の一覧（#986） ---- */
const DISPOSAL_BADGES = { PENDING: 'warning', APPROVED: 'info', REJECTED: 'secondary', DISPOSED: 'danger', FAILED: 'danger' };
let disposalPage = 1;
let disposalRequestId = null;

function initDisposalList() {
    const requestId = new URLSearchParams(location.search).get('requestId');
    disposalRequestId = /^\d+$/.test(requestId || '') ? requestId : null;
    if (disposalRequestId) {
        $('#disposalStatus').val('');
    }
    $('#disposalStatus').on('change', function () { showAllDisposals(); });
    $('#disposalShowAll').on('click', function () { $('#disposalStatus').val(''); showAllDisposals(); });
    $('#disposalTableBody').on('click', 'button[data-action]', function () {
        handleDisposal($(this).data('action'), $(this).data('id'));
    });
    loadDisposals(1);
}

function showAllDisposals() {
    disposalRequestId = null;
    history.replaceState(null, '', location.pathname);
    loadDisposals(1);
}

function loadDisposals(page) {
    disposalPage = page;
    $('#disposalOnlyOne').toggleClass('d-none', !disposalRequestId);
    const params = { page: page, pageSize: 20 };
    if ($('#disposalStatus').val()) params.status = $('#disposalStatus').val();
    if (disposalRequestId) params.requestId = disposalRequestId;
    $.get('/api/documents/disposal', params).done(function (res) {
        if (res.code === 200) {
            renderDisposals(res.data);
        } else {
            SES.toast.error(res.message);
        }
    }).fail(function (xhr) {
        $('#disposalTableBody').html('<tr><td colspan="8" class="text-center py-4 text-muted">'
            + escapeHtml(SES.i18n.t('js.common.error_fetch', 'データの取得に失敗しました')) + '</td></tr>');
        if (!xhr || !xhr.status) SES.toast.error(SES.i18n.t('common.msg.networkError', '通信エラーが発生しました'));
    });
}

function renderDisposals(data) {
    const rows = (data && data.records) || [];
    $('#disposalTableBody').html(rows.map(function (row) {
        const requester = row.systemRequest ? SES.i18n.t('document.disposal.requesterSystem', 'システム')
            : (row.requesterName || SES.i18n.t('document.disposal.requesterUnknown', '不明なユーザー'));
        return `<tr>
            <td class="text-nowrap">${escapeHtml((row.createdAt || '').substring(0, 10) || '-')}</td>
            <td style="min-width: 180px;"><a href="/document/detail/${row.documentId}">${escapeHtml(row.documentTitle || row.documentNo || '#' + row.documentId)}</a></td>
            <td class="text-nowrap">${escapeHtml(row.documentTypeName || '-')}</td>
            <td class="text-nowrap">${escapeHtml(row.retentionUntil || '-')}</td>
            <td class="text-nowrap">${escapeHtml(requester)}</td>
            <td class="text-break" style="min-width: 200px;">${escapeHtml(row.reason || '-')}</td>
            <td class="text-nowrap"><span class="status-badge status-${DISPOSAL_BADGES[row.status] || 'secondary'} text-nowrap">${escapeHtml(SES.i18n.t('document.disposal.status.' + row.status, row.status))}</span></td>
            <td class="text-end">${disposalActions(row)}</td>
        </tr>`;
    }).join('') || '<tr><td colspan="8" class="text-center py-4 text-muted">'
        + escapeHtml(SES.i18n.t('document.disposal.empty', '該当する廃棄申請はありません')) + '</td></tr>');
    const pages = (data && data.pages) || 1;
    const $nav = $('#disposalPager').empty();
    if (pages > 1) {
        const button = function (label, target, enabled) {
            return $('<button type="button" class="btn btn-outline-secondary btn-sm">').text(label)
                .prop('disabled', !enabled).on('click', function () { loadDisposals(target); });
        };
        $nav.append(button(SES.i18n.t('common.page.prev', '前へ'), data.current - 1, data.current > 1),
            $('<span class="small text-muted mx-2">').text(data.current + ' / ' + pages),
            button(SES.i18n.t('common.page.next', '次へ'), data.current + 1, data.current < pages));
    }
}

function disposalActions(row) {
    const button = function (action, style, label) {
        return `<button type="button" class="btn btn-${style} btn-sm text-nowrap ms-1 mb-1" data-action="${action}" data-id="${row.id}">${escapeHtml(label)}</button>`;
    };
    const reject = button('reject', 'outline-secondary', SES.i18n.t('document.disposal.reject', '却下'));
    if (row.status === 'APPROVED') return button('execute', 'danger', SES.i18n.t('document.disposal.execute', '廃棄を実行'));
    if (row.status !== 'PENDING') return '';
    // 本人の申請はサーバーが承認を拒否するため、ボタンの代わりに理由を出す。却下（取り下げ）はできる。
    return (row.requestedByMe
        ? '<div class="small text-muted">' + escapeHtml(SES.i18n.t('document.disposal.ownRequest', '自分の申請のため、別の管理者が承認します')) + '</div>'
        : button('approve', 'primary', SES.i18n.t('document.disposal.approve', '承認'))) + reject;
}

function handleDisposal(action, id) {
    const dialogs = {
        approve: { title: SES.i18n.t('document.disposal.approveConfirm', 'この廃棄申請を承認しますか？'),
            text: SES.i18n.t('document.disposal.approveText', '承認しただけでは廃棄されません。'), icon: 'question',
            confirmButtonText: SES.i18n.t('document.disposal.approve', '承認') },
        reject: { title: SES.i18n.t('document.disposal.rejectConfirm', 'この廃棄申請を却下しますか？'), icon: 'question',
            input: 'textarea', inputLabel: SES.i18n.t('document.disposal.rejectReason', '却下の理由'),
            inputAttributes: { maxlength: 300 },
            inputValidator: function (value) {
                return value && value.trim() ? undefined : SES.i18n.t('document.disposal.rejectReasonRequired', '却下の理由を入力してください');
            },
            confirmButtonText: SES.i18n.t('document.disposal.reject', '却下') },
        execute: { title: SES.i18n.t('document.disposal.executeConfirm', 'この文書を廃棄しますか？'),
            text: SES.i18n.t('document.disposal.executeText', 'この操作は取り消せません。'), icon: 'warning',
            confirmButtonColor: '#dc3545', confirmButtonText: SES.i18n.t('document.disposal.execute', '廃棄を実行') }
    };
    const done = { approve: SES.i18n.t('document.disposal.approved', '廃棄申請を承認しました'),
        reject: SES.i18n.t('document.disposal.rejected', '廃棄申請を却下しました'),
        execute: SES.i18n.t('document.disposal.executed', '文書を廃棄しました') };
    if (!dialogs[action]) return;
    Swal.fire(Object.assign({ showCancelButton: true,
        cancelButtonText: SES.i18n.t('common.btn.cancel', 'キャンセル') }, dialogs[action])).then(function (result) {
        if (!result.isConfirmed) return;
        $.ajax({
            url: '/api/documents/disposal/' + encodeURIComponent(id) + '/' + action, type: 'POST',
            data: action === 'reject' ? { reason: result.value.trim() } : {}
        }).done(function (res) {
            if (res.code === 200) SES.toast.success(done[action]);
            else SES.toast.error(res.message);
        }).fail(function (xhr) {
            // HTTP応答がある失敗の理由は common.js の共通処理が出す。
            if (!xhr || !xhr.status) SES.toast.error(SES.i18n.t('common.msg.networkError', '通信エラーが発生しました'));
        }).always(function () { loadDisposals(disposalPage); });
    });
}

function formatBytes(bytes) {
    if (!bytes || bytes === 0) return '0 B';
    const k = 1024;
    const sizes = ['B', 'KB', 'MB', 'GB'];
    const i = Math.floor(Math.log(bytes) / Math.log(k));
    return parseFloat((bytes / Math.pow(k, i)).toFixed(1)) + ' ' + sizes[i];
}

function escapeHtml(str) {
    if (!str) return '';
    return str.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');
}
