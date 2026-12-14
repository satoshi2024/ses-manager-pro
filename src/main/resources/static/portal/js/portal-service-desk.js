/**
 * 顧客ポータル サービスデスク・問い合わせ管理 JS
 *
 * 文言は portal/customer/index.html が server 側の locale で解決して渡す
 * window.PORTAL_SERVICE_DESK_MESSAGES から取る（portal画面は /js/i18n.js を読み込まない。RB-I18N P3-N2-8）。
 * 詳細・返信は専用のpage routeを持たず、一覧と同じ画面のモーダルで詳細APIから描画する（P3-N2-9）。
 */
(function (window, $) {
    'use strict';

    const PORTAL_CSRF_COOKIE = 'XSRF-TOKEN-PORTAL';
    const PORTAL_CSRF_HEADER = 'X-XSRF-TOKEN-PORTAL';

    const STATUS_BADGES = {
        RECEIVED: ['bg-primary', 'portal.serviceDesk.status.received'],
        IN_PROGRESS: ['bg-info text-dark', 'portal.serviceDesk.status.inProgress'],
        WAITING_CUSTOMER: ['bg-warning text-dark', 'portal.serviceDesk.status.waitingCustomer'],
        RESOLVED: ['bg-success', 'portal.serviceDesk.status.resolved'],
        CLOSED: ['bg-secondary', 'portal.serviceDesk.status.closed']
    };

    const CATEGORY_KEYS = {
        CONTRACT: 'servicedesk.category.contract',
        BILLING: 'servicedesk.category.billing',
        ATTENDANCE: 'servicedesk.category.attendance',
        QUALITY: 'servicedesk.category.quality',
        SYSTEM: 'servicedesk.category.system',
        OTHER: 'servicedesk.category.other'
    };

    /** 文言を引く。未登録keyはkey名をそのまま返す（{0}等は引数で置換する）。 */
    function t(key, ...args) {
        const messages = window.PORTAL_SERVICE_DESK_MESSAGES || {};
        const template = typeof messages[key] === 'string' && messages[key] ? messages[key] : key;
        return template.replace(/\{(\d+)\}/g, function (match, index) {
            return args[index] === undefined ? match : String(args[index]);
        });
    }

    function readCookie(name) {
        const match = document.cookie.match(new RegExp('(?:^|; )' + name + '=([^;]*)'));
        return match ? decodeURIComponent(match[1]) : null;
    }

    function csrfHeader() {
        const token = readCookie(PORTAL_CSRF_COOKIE);
        const headers = {};
        if (token) {
            headers[PORTAL_CSRF_HEADER] = token;
        }
        return headers;
    }

    function escapeHtml(str) {
        if (str === null || str === undefined || str === '') return '';
        return String(str)
            .replace(/&/g, '&amp;')
            .replace(/</g, '&lt;')
            .replace(/>/g, '&gt;')
            .replace(/"/g, '&quot;')
            .replace(/'/g, '&#039;');
    }

    function formatDateTime(dtStr) {
        if (!dtStr) return '-';
        return dtStr.replace('T', ' ').substring(0, 16);
    }

    function categoryLabel(category) {
        if (!category) return '-';
        return CATEGORY_KEYS[category] ? t(CATEGORY_KEYS[category]) : String(category);
    }

    function getStatusBadge(status) {
        const badge = STATUS_BADGES[status];
        if (!badge) {
            return `<span class="badge bg-secondary">${escapeHtml(status || '-')}</span>`;
        }
        return `<span class="badge ${badge[0]}">${escapeHtml(t(badge[1]))}</span>`;
    }

    function init() {
        // タブ切り替えイベント
        $('#tabBtnServiceDesk').on('click', function () {
            loadRequests();
        });

        if ($('#tab-service-desk').hasClass('active') || !$('#tab-service-desk').hasClass('d-none')) {
            loadRequests();
        }

        // 起票モーダルを開き直したら添付再試行の状態は捨てる（別問い合わせへの誤添付防止。
        // 添付は起票済み問い合わせの詳細モーダルからも追加できる）。
        $('#portalNewRequestModal').on('show.bs.modal', function () {
            // 送信中に閉じて開き直した場合に再有効化・pendingクリアすると二重起票になるため、
            // in-flightでない場合だけ初期化する。前回完了後に閉じた場合は連続起票できる（#582）。
            if (!submittingNewRequest) {
                createdRequestIdPendingAttachment = null;
                $('#btnSubmitPortalReq').prop('disabled', false);
            }
            $('#portalReqModalError').addClass('d-none').text('');
        });

        // 新規起票フォーム submit
        $('#portalNewRequestForm').on('submit', function (e) {
            e.preventDefault();
            submitNewRequest();
        });

        // CSATフォーム submit
        $('#portalCsatForm').on('submit', function (e) {
            e.preventDefault();
            submitCsat();
        });

        // 添付アップロード（詳細モーダル）。再実行・成功時は前回のエラーを残さない（#584）。
        $('#btnUploadPortalAttachment').on('click', function () {
            $('#portalAttachmentError').addClass('d-none').text('');
            uploadAttachment($('#portalReplyRequestId').val(), $('#portalAttachmentFile')[0], function () {
                $('#portalAttachmentError').addClass('d-none').text('');
                $('#portalAttachmentFile').val('');
                loadDetail($('#portalReplyRequestId').val());
            }, function (message) {
                $('#portalAttachmentError').removeClass('d-none').text(message);
            });
        });
        $('#portalAttachmentFile').on('change', function () {
            $('#portalAttachmentError').addClass('d-none').text('');
        });

        // 返信フォーム submit（詳細モーダル）
        $('#portalReplyForm').on('submit', function (e) {
            e.preventDefault();
            submitReply();
        });
    }

    function loadRequests() {
        const $list = $('#serviceDeskList');
        $list.html(`<div class="text-muted small py-3">${escapeHtml(t('common.loading'))}</div>`);

        $.ajax({
            url: '/api/portal/customer/service-desk/requests',
            type: 'GET',
            headers: csrfHeader(),
            success: function (res) {
                if (res.code === 200) {
                    renderRequests(res.data.records || []);
                } else {
                    $list.html(`<div class="alert alert-danger">${escapeHtml(res.message || t('portal.serviceDesk.loadFailed'))}</div>`);
                }
            },
            error: function () {
                $list.html(`<div class="alert alert-danger">${escapeHtml(t('portal.serviceDesk.networkError'))}</div>`);
            }
        });
    }

    function renderRequests(records) {
        const $list = $('#serviceDeskList').empty();
        if (records.length === 0) {
            $list.html(`<div class="text-muted small py-4 text-center">${escapeHtml(t('portal.serviceDesk.empty'))}</div>`);
            return;
        }

        records.forEach(function (r) {
            let csatAction = '';
            if (r.csatAnswerable) {
                csatAction = `
                    <button type="button" class="btn btn-sm btn-outline-warning btn-open-csat ms-2" data-id="${escapeHtml(r.id)}" data-no="${escapeHtml(r.requestNo)}">
                        ${escapeHtml(t('portal.serviceDesk.csat.answer'))}
                    </button>
                `;
            } else if (r.csatScore) {
                csatAction = `
                    <span class="badge bg-light text-dark ms-2">${escapeHtml(t('portal.serviceDesk.csat.rated', '★'.repeat(r.csatScore)))}</span>
                `;
            }

            const item = `
                <div class="portal-list-item card mb-3 p-3 border shadow-sm">
                    <div class="d-flex justify-content-between align-items-start flex-wrap gap-2">
                        <div style="min-width: 0; flex: 1 1 auto;">
                            <div class="d-flex align-items-center gap-2 mb-1 flex-wrap">
                                <strong class="text-primary">${escapeHtml(r.requestNo)}</strong>
                                ${getStatusBadge(r.status)}
                                <span class="badge bg-secondary">${escapeHtml(categoryLabel(r.category))}</span>
                            </div>
                            <h5 class="mb-1 fw-bold">
                                <button type="button" class="btn btn-link p-0 text-dark text-decoration-none text-start fw-bold btn-open-detail" style="overflow-wrap: anywhere;" data-id="${escapeHtml(r.id)}">${escapeHtml(r.subject)}</button>
                            </h5>
                            <p class="text-muted small mb-0 text-truncate" style="max-width: min(600px, 100%);">${escapeHtml(r.description)}</p>
                        </div>
                        <div class="text-end">
                            <div class="text-muted small mb-2">${escapeHtml(t('portal.serviceDesk.createdAt', formatDateTime(r.createdAt)))}</div>
                            <button type="button" class="btn btn-sm btn-outline-primary btn-open-detail" data-id="${escapeHtml(r.id)}">
                                ${escapeHtml(t('portal.serviceDesk.detailReply'))}
                            </button>
                            ${csatAction}
                        </div>
                    </div>
                </div>
            `;
            $list.append(item);
        });

        $list.find('.btn-open-detail').on('click', function () {
            openDetail($(this).data('id'));
        });

        $list.find('.btn-open-csat').on('click', function () {
            const reqId = $(this).data('id');
            $('#csatRequestId').val(reqId);
            $('#portalCsatModalError').addClass('d-none').text('');
            $('#portalCsatForm')[0].reset();
            bootstrap.Modal.getOrCreateInstance($('#portalCsatModal')[0]).show();
        });
    }

    /** 詳細モーダルを開く。表示中の内容は毎回消してからAPIの応答で描き直す（前の問い合わせの内容を残さない）。 */
    function openDetail(requestId) {
        clearDetail();
        $('#portalReplyRequestId').val(requestId);
        bootstrap.Modal.getOrCreateInstance($('#portalRequestDetailModal')[0]).show();
        loadDetail(requestId);
    }

    function clearDetail() {
        $('#portalRequestDetailError').addClass('d-none').text('');
        $('#portalReplyError').addClass('d-none').text('');
        $('#portalReplyText').val('');
        $('#portalRequestDetailNo, #portalRequestDetailSubject, #portalRequestDetailCategory, #portalRequestDetailCreatedAt, #portalRequestDetailCsatStars, #portalRequestDetailCsatComment').text('');
        $('#portalRequestDetailStatus').empty();
        $('#portalRequestDetailDescription').text(t('common.loading'));
        $('#portalRequestDetailComments').empty();
        $('#portalRequestDetailAttachments').empty();
        $('#portalAttachmentError').addClass('d-none').text('');
        $('#portalAttachmentFile').val('');
        $('#portalRequestDetailCsat').addClass('d-none');
    }

    function loadDetail(requestId) {
        $.ajax({
            url: `/api/portal/customer/service-desk/requests/${encodeURIComponent(requestId)}`,
            type: 'GET',
            headers: csrfHeader(),
            success: function (res) {
                if (String($('#portalReplyRequestId').val()) !== String(requestId)) return;
                if (res.code === 200 && res.data) {
                    renderDetail(res.data);
                } else {
                    showDetailError(res.message || t('portal.serviceDesk.detail.loadFailed'));
                }
            },
            error: function (xhr) {
                if (String($('#portalReplyRequestId').val()) !== String(requestId)) return;
                showDetailError(xhr.responseJSON && xhr.responseJSON.message
                    ? xhr.responseJSON.message : t('portal.serviceDesk.networkError'));
            }
        });
    }

    function showDetailError(message) {
        $('#portalRequestDetailDescription').text('');
        $('#portalRequestDetailError').removeClass('d-none').text(message);
    }

    function renderDetail(data) {
        $('#portalRequestDetailNo').text(data.requestNo || '');
        $('#portalRequestDetailStatus').html(getStatusBadge(data.status));
        $('#portalRequestDetailSubject').text(data.subject || '');
        $('#portalRequestDetailCategory').text(t('portal.serviceDesk.detail.category', categoryLabel(data.category)));
        $('#portalRequestDetailCreatedAt').text(t('portal.serviceDesk.createdAt', formatDateTime(data.createdAt)));
        $('#portalRequestDetailDescription').text(data.description || '');
        renderAttachments(data.id, data.attachments);

        const $comments = $('#portalRequestDetailComments').empty();
        const comments = data.comments || [];
        if (comments.length === 0) {
            $comments.html(`<div class="text-muted small py-2">${escapeHtml(t('portal.serviceDesk.detail.noComments'))}</div>`);
        } else {
            comments.forEach(function (c) {
                const isCustomer = c.authorType === 'PORTAL_USER';
                const label = isCustomer ? t('portal.serviceDesk.detail.authorCustomer') : t('portal.serviceDesk.detail.authorSupport');
                $comments.append(`
                    <div class="card mb-2 p-3 ${isCustomer ? 'bg-light' : 'bg-primary-subtle'} border">
                        <div class="d-flex justify-content-between align-items-center mb-1 flex-wrap gap-1">
                            <strong class="text-dark">${escapeHtml(c.authorName)} ${escapeHtml(label)}</strong>
                            <span class="text-muted small">${escapeHtml(formatDateTime(c.createdAt))}</span>
                        </div>
                        <div style="white-space: pre-wrap;">${escapeHtml(c.commentText)}</div>
                    </div>
                `);
            });
        }

        if (data.csatScore) {
            const score = Math.max(0, Math.min(5, Number(data.csatScore) || 0));
            $('#portalRequestDetailCsatStars').text('★'.repeat(score) + '☆'.repeat(5 - score));
            $('#portalRequestDetailCsatComment').text(data.csatComment || t('portal.serviceDesk.detail.noCsatComment'));
            $('#portalRequestDetailCsat').removeClass('d-none');
        }
    }

    function formatFileSize(bytes) {
        const size = Number(bytes);
        if (!Number.isFinite(size) || size < 0) return '';
        if (size < 1024) return size + ' B';
        if (size < 1024 * 1024) return (size / 1024).toFixed(1) + ' KB';
        return (size / (1024 * 1024)).toFixed(1) + ' MB';
    }

    function renderAttachments(requestId, attachments) {
        const $box = $('#portalRequestDetailAttachments').empty();
        const list = attachments || [];
        if (list.length === 0) {
            $box.html(`<div class="text-muted small py-1">${escapeHtml(t('portal.serviceDesk.attachment.empty'))}</div>`);
            return;
        }
        list.forEach(function (a) {
            const href = `/api/portal/customer/service-desk/requests/${encodeURIComponent(requestId)}`
                + `/attachments/${encodeURIComponent(a.attachmentId)}/download`;
            $box.append(`
                <div class="d-flex justify-content-between align-items-center border rounded px-2 py-1 mb-1">
                    <span class="text-truncate">${escapeHtml(a.fileName || '')}
                        <span class="text-muted small">${escapeHtml(formatFileSize(a.fileSize))}</span></span>
                    <a class="btn btn-sm btn-outline-primary ms-2" href="${href}" target="_blank" rel="noopener">${escapeHtml(t('portal.serviceDesk.attachment.download'))}</a>
                </div>`);
        });
    }

    /** 添付を1件アップロードする。成功/失敗はcallbackで通知し、失敗時も入力（ファイル選択）を消さない。 */
    function uploadAttachment(requestId, fileInput, onSuccess, onFailure) {
        const file = fileInput && fileInput.files && fileInput.files[0];
        if (!requestId) { onFailure(t('portal.serviceDesk.attachment.uploadFailed')); return; }
        if (!file) { onFailure(t('portal.serviceDesk.attachment.selectFile')); return; }
        const formData = new FormData();
        formData.append('file', file);
        $('#btnUploadPortalAttachment').prop('disabled', true);
        $.ajax({
            url: `/api/portal/customer/service-desk/requests/${encodeURIComponent(requestId)}/attachments`,
            type: 'POST',
            data: formData,
            processData: false,
            contentType: false,
            headers: csrfHeader(),
            success: function (res) {
                if (res.code === 200) { onSuccess(); }
                else { onFailure(res.message || t('portal.serviceDesk.attachment.uploadFailed')); }
            },
            error: function (xhr) {
                onFailure(xhr.responseJSON && xhr.responseJSON.message
                    ? xhr.responseJSON.message : t('portal.serviceDesk.attachment.uploadFailed'));
            },
            complete: function () { $('#btnUploadPortalAttachment').prop('disabled', false); }
        });
    }

    function submitReply() {
        const requestId = $('#portalReplyRequestId').val();
        const text = $('#portalReplyText').val();
        if (!requestId) return;
        if (!text || !text.trim()) {
            $('#portalReplyError').removeClass('d-none').text(t('portal.serviceDesk.detail.replyRequired'));
            $('#portalReplyText').focus();
            return;
        }

        $('#btnSubmitPortalReply').prop('disabled', true);
        $('#portalReplyError').addClass('d-none').text('');

        $.ajax({
            url: `/api/portal/customer/service-desk/requests/${encodeURIComponent(requestId)}/comments`,
            type: 'POST',
            contentType: 'application/json',
            data: JSON.stringify({ commentText: text }),
            headers: csrfHeader(),
            success: function (res) {
                $('#btnSubmitPortalReply').prop('disabled', false);
                if (res.code === 200) {
                    $('#portalReplyText').val('');
                    loadDetail(requestId);
                    loadRequests();
                } else {
                    $('#portalReplyError').removeClass('d-none').text(res.message || t('portal.serviceDesk.detail.replyFailed'));
                }
            },
            error: function (xhr) {
                $('#btnSubmitPortalReply').prop('disabled', false);
                const msg = xhr.responseJSON && xhr.responseJSON.message
                    ? xhr.responseJSON.message : t('portal.serviceDesk.detail.replyFailed');
                $('#portalReplyError').removeClass('d-none').text(msg);
            }
        });
    }

    // 起票済みだが添付だけ失敗した問い合わせID。再送信で問い合わせを二重起票せず添付だけ再試行する。
    let createdRequestIdPendingAttachment = null;

    // 起票（添付アップロード含む）の送信中フラグ。ボタン無効化だけではEnter送信や
    // モーダル開き直しで二重起票できるため、submit入口でも弾き、全ての終端で解除する。
    let submittingNewRequest = false;

    function submitNewRequest() {
        if (submittingNewRequest) return;
        submittingNewRequest = true;
        const fileInput = $('#portalNewAttachment')[0];
        const hasFile = !!(fileInput && fileInput.files && fileInput.files[0]);

        function finishCreate() {
            submittingNewRequest = false;
            createdRequestIdPendingAttachment = null;
            $('#btnSubmitPortalReq').prop('disabled', false);
            bootstrap.Modal.getInstance($('#portalNewRequestModal')[0]).hide();
            $('#portalNewRequestForm')[0].reset();
            loadRequests();
        }

        function uploadThenFinish(requestId) {
            if (!hasFile) { finishCreate(); return; }
            uploadAttachment(requestId, fileInput, finishCreate, function () {
                // 起票自体は完了していることを明示し、モーダルとファイル選択を残して再試行できるようにする。
                createdRequestIdPendingAttachment = requestId;
                submittingNewRequest = false;
                $('#btnSubmitPortalReq').prop('disabled', false);
                $('#portalReqModalError').removeClass('d-none')
                    .text(t('portal.serviceDesk.attachment.createdUploadFailed'));
                loadRequests();
            });
        }

        $('#btnSubmitPortalReq').prop('disabled', true);
        $('#portalReqModalError').addClass('d-none').text('');

        if (createdRequestIdPendingAttachment) {
            uploadThenFinish(createdRequestIdPendingAttachment);
            return;
        }

        const payload = {
            category: $('#portalNewCategory').val(),
            priority: $('#portalNewPriority').val(),
            subject: $('#portalNewSubject').val(),
            description: $('#portalNewDescription').val()
        };

        $.ajax({
            url: '/api/portal/customer/service-desk/requests',
            type: 'POST',
            contentType: 'application/json',
            data: JSON.stringify(payload),
            headers: csrfHeader(),
            success: function (res) {
                if (res.code === 200 && res.data && res.data.id) {
                    uploadThenFinish(res.data.id);
                } else {
                    submittingNewRequest = false;
                    $('#btnSubmitPortalReq').prop('disabled', false);
                    $('#portalReqModalError').removeClass('d-none').text(res.message || t('portal.serviceDesk.createFailed'));
                }
            },
            error: function (xhr) {
                submittingNewRequest = false;
                $('#btnSubmitPortalReq').prop('disabled', false);
                const msg = xhr.responseJSON ? xhr.responseJSON.message : t('portal.serviceDesk.createError');
                $('#portalReqModalError').removeClass('d-none').text(msg);
            }
        });
    }

    function submitCsat() {
        const reqId = $('#csatRequestId').val();
        const score = $('input[name="csatScore"]:checked').val();
        const feedback = $('#csatCommentInput').val();

        $('#btnSubmitCsat').prop('disabled', true);
        $('#portalCsatModalError').addClass('d-none').text('');

        $.ajax({
            url: `/api/portal/customer/service-desk/requests/${encodeURIComponent(reqId)}/csat`,
            type: 'POST',
            contentType: 'application/json',
            data: JSON.stringify({ score: parseInt(score, 10), feedbackComment: feedback }),
            headers: csrfHeader(),
            success: function (res) {
                $('#btnSubmitCsat').prop('disabled', false);
                if (res.code === 200) {
                    bootstrap.Modal.getInstance($('#portalCsatModal')[0]).hide();
                    loadRequests();
                } else {
                    $('#portalCsatModalError').removeClass('d-none').text(res.message || t('portal.serviceDesk.csat.sendFailed'));
                }
            },
            error: function (xhr) {
                $('#btnSubmitCsat').prop('disabled', false);
                const msg = xhr.responseJSON ? xhr.responseJSON.message : t('portal.serviceDesk.csat.sendFailed');
                $('#portalCsatModalError').removeClass('d-none').text(msg);
            }
        });
    }

    window.PortalServiceDesk = {
        init: init,
        loadRequests: loadRequests,
        openDetail: openDetail
    };
})(window, jQuery);
