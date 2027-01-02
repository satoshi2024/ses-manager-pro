/**
 * 資産台帳管理モジュール (asset.js)
 */
$(function () {
    'use strict';

    let currentPage = 1;
    let searchTimer = null;
    let assetLoadSeq = 0;
    const pageSize = 10;
    // 内部コードは画面に出さず表示名で表示する（#297/#685）。
    const CATEGORY_LABELS = {
        PC: SES.i18n.t('asset.category.PC'), MONITOR: SES.i18n.t('asset.category.MONITOR'),
        SMARTPHONE: SES.i18n.t('asset.category.SMARTPHONE'), TABLET: SES.i18n.t('asset.category.TABLET'),
        SECURITY_KEY: SES.i18n.t('asset.category.SECURITY_KEY'), OTHER: SES.i18n.t('asset.category.OTHER')
    };
    const STATUS_LABELS = {
        IN_STOCK: SES.i18n.t('asset.status.IN_STOCK'), ASSIGNED: SES.i18n.t('asset.status.ASSIGNED'),
        UNDER_MAINTENANCE: SES.i18n.t('asset.status.UNDER_MAINTENANCE'), LOST: SES.i18n.t('asset.status.LOST'),
        DISPOSED: SES.i18n.t('asset.status.DISPOSED'), RESERVED: SES.i18n.t('asset.status.RESERVED')
    };
    const EVENT_TYPE_LABELS = {
        CREATED: SES.i18n.t('asset.event.CREATED'), UPDATED: SES.i18n.t('asset.event.UPDATED'),
        ASSIGNED: SES.i18n.t('asset.event.ASSIGNED'), RETURNED: SES.i18n.t('asset.event.RETURNED'),
        TRANSFERRED: SES.i18n.t('asset.event.TRANSFERRED'), STATUS_CHANGED: SES.i18n.t('asset.event.STATUS_CHANGED'),
        REPAIRED: SES.i18n.t('asset.event.REPAIRED'), RESERVATION_CANCELLED: SES.i18n.t('asset.event.RESERVATION_CANCELLED'),
        REPORTED_LOST: SES.i18n.t('asset.event.REPORTED_LOST'), LOST_INCIDENT_UPDATED: SES.i18n.t('asset.event.LOST_INCIDENT_UPDATED'),
        REMOTE_WIPED: SES.i18n.t('asset.event.REMOTE_WIPED'), DISPOSED: SES.i18n.t('asset.event.DISPOSED'), FOUND: SES.i18n.t('asset.event.FOUND'),
        WAIVED: SES.i18n.t('asset.event.WAIVED'), INVENTORIED: SES.i18n.t('asset.event.INVENTORIED')
    };
    const ASSIGNMENT_STATUS_LABELS = {
        ACTIVE: SES.i18n.t('asset.assignmentStatus.ACTIVE'), RETURNED: SES.i18n.t('asset.assignmentStatus.RETURNED'),
        OVERDUE: SES.i18n.t('asset.assignmentStatus.OVERDUE'), WAIVED: SES.i18n.t('asset.assignmentStatus.WAIVED')
    };
    const ASSIGNEE_TYPE_LABELS = {
        ENGINEER: SES.i18n.t('asset.assigneeType.engineer', '要員'),
        USER: SES.i18n.t('asset.assigneeType.user', '社内ユーザー')
    };
    const ASSET_OTHER = SES.i18n.t('asset.other', 'その他');
    function statusLabel(status) {
        if (!status) return '-';
        // 未知の内部コードをそのまま出さず、フォールバック文言にする。
        return STATUS_LABELS[status] || ASSET_OTHER;
    }
    // 履歴要約に残る内部コード（貸与先 ENGINEER#123・状態 IN_STOCK -> ASSIGNED 等）を
    // 表示名へ置き換える。名称解決できない旧イベントも内部コードのまま出さない。
    // ただし資産番号・名称・理由などの利用者入力に状態コードと同じ綴り（例: IT29-PC-LOST）が
    // あっても置き換えない（#1005）。状態コードは状態変更要約の定型部分だけを対象にし、
    // 解決した貸与先名はプレースホルダで退避してから戻す。
    function historySummaryLabel(e) {
        let summary = String(e.eventSummary || '');
        const protectedTexts = [];
        function protect(text) {
            protectedTexts.push(String(text));
            return '\u0000' + (protectedTexts.length - 1) + '\u0000';
        }
        if (e.assigneeId && e.assigneeName) {
            summary = summary.split(`${e.assigneeType}#${e.assigneeId}`).join(protect(e.assigneeName));
        }
        if (e.assigneeId && !e.assigneeName) {
            // 名称解決できない貸与先だけを表示名へ。番号・名称中の同形の文字列は触らない。
            summary = summary.split(`${e.assigneeType}#${e.assigneeId}`)
                .join(protect(assigneeLabel(e.assigneeType, null)));
        }
        summary = summary.replace(/^(ステータスを変更しました: )([A-Z_]+) -> ([A-Z_]+)/,
            function (match, prefix, fromCode, toCode) {
                return prefix + (STATUS_LABELS[fromCode] || ASSET_OTHER)
                    + ' -> ' + (STATUS_LABELS[toCode] || ASSET_OTHER);
            });
        return summary.replace(/\u0000(\d+)\u0000/g, function (match, index) {
            return protectedTexts[Number(index)];
        });
    }
    function assigneeLabel(type, name) {
        const typeText = ASSIGNEE_TYPE_LABELS[type] || SES.i18n.t('asset.history.assignee', '貸与先');
        return name ? SES.i18n.t('asset.assigneeWithType', [name, typeText])
            : SES.i18n.t('asset.assigneeUnknown', [typeText]);
    }
    let assetModal = null;
    let assignModal = null;
    let returnModal = null;
    let historyModal = null;

    if (document.getElementById('assetModal')) {
        assetModal = new bootstrap.Modal(document.getElementById('assetModal'));
    }
    if (document.getElementById('assignModal')) {
        assignModal = new bootstrap.Modal(document.getElementById('assignModal'));
    }

    // 貸与先は番号直打ちではなく氏名で選ぶ（#1158）。
    function loadAssignTargetOptions() {
        const type = $('#assignType').val();
        const select = $('#assignTargetId');
        select.empty().append('<option value="">' + escapeHtml(SES.i18n.t('asset.assigneeSelectPlaceholder', '氏名で選択してください')) + '</option>');
        $.ajax({
            url: type === 'USER' ? '/api/autocomplete/assignable-users' : '/api/engineers/options?includeOnLeave=true',
            method: 'GET',
            success: function (res) {
                if (res.code !== 200 || !Array.isArray(res.data)) return;
                res.data.forEach(function (o) {
                    const name = o.name || o.realName || o.username || '';
                    if (o.id && name) select.append('<option value="' + o.id + '">' + escapeHtml(name) + '</option>');
                });
            }
        });
    }
    $('#assignType').on('change', loadAssignTargetOptions);
    if (document.getElementById('returnModal')) {
        returnModal = new bootstrap.Modal(document.getElementById('returnModal'));
    }
    if (document.getElementById('historyModal')) {
        historyModal = new bootstrap.Modal(document.getElementById('historyModal'));
    }

    // 紛失の対応（#988）。モーダルは対応を記録できる role にだけ描画されるため、その有無でボタンを出し分ける。
    const lostIncidentModal = document.getElementById('lostIncidentModal')
        ? new bootstrap.Modal(document.getElementById('lostIncidentModal')) : null;
    // 紛失報告（#1004）。モーダルは報告できる role にだけ描画されるため、その有無でボタンを出し分ける。
    const reportLostModal = document.getElementById('reportLostModal')
        ? new bootstrap.Modal(document.getElementById('reportLostModal')) : null;
    const LOST_DATETIMES = { lostWipeRequestedAt: 'remoteWipeRequestedAt', lostWipeExecutedAt: 'remoteWipeExecutedAt',
        lostWipeConfirmedAt: 'remoteWipeConfirmedAt' };
    // 読み込んだ値。入力欄は分までしか持たないため、触っていない日時は秒を落とさず元の値を送り返す。
    let lostIncident = null;
    // 資産編集開始時に取得した版（#1693）。
    let editingAssetVersion = null;

    function toInputDateTime(value) {
        return value ? String(value).replace(' ', 'T').substring(0, 16) : '';
    }

    function lostDateValue(id, field, length) {
        const value = $('#' + id).val();
        if (!value) return null;
        const loaded = lostIncident && lostIncident[field];
        if (loaded && toInputDateTime(loaded).substring(0, length) === value) return loaded;
        return length === 10 ? value + 'T00:00:00' : value + ':00';
    }

    function openLostIncident(id, tag) {
        $.get(`/api/assets/${id}/lost-incident`).done(function (res) {
            if (res.code !== 200) {
                SES.toast.error(res.message || SES.i18n.t('asset.lostIncident.loadFailed', '紛失の対応を読み込めませんでした'));
                return;
            }
            lostIncident = res.data;
            $('#lostAssetId').val(id);
            $('#lostIncidentTitle').text(SES.i18n.t('asset.lostIncident.title', [tag]));
            $('#lostReportedAt').text(SES.i18n.t('asset.lostIncident.reportedAt',
                [toInputDateTime(lostIncident.reportedAt).replace('T', ' ') || '-']));
            $('#lostDetails').val(lostIncident.incidentDetails || '');
            $('#lostWipeStatus').val(lostIncident.remoteWipeStatus || 'NOT_REQUESTED');
            Object.keys(LOST_DATETIMES).forEach(function (key) {
                $('#' + key).val(toInputDateTime(lostIncident[LOST_DATETIMES[key]]));
            });
            $('#lostPoliceNumber').val(lostIncident.policeReportNumber || '');
            $('#lostInsuranceStatus').val(lostIncident.insuranceClaimStatus || 'NOT_APPLIED');
            $('#lostInsuranceClaimedAt').val(toInputDateTime(lostIncident.insuranceClaimedAt).substring(0, 10));
            lostIncidentModal.show();
        }).fail(function (xhr) {
            if (!xhr || !xhr.status) SES.toast.error(SES.i18n.t('asset.lostIncident.loadFailed', '紛失の対応を読み込めませんでした'));
        });
    }

    $('#lostIncidentForm').on('submit', function (e) {
        e.preventDefault();
        // 関連文書は送らない（送らなければサーバーは今の関連を変えない）。
        const payload = {
            replaceAll: true,
            // 編集開始時に取得した版（#1693）。他の人が先に保存していたら409になる。
            version: lostIncident ? lostIncident.version : null,
            incidentDetails: $('#lostDetails').val().trim(),
            remoteWipeStatus: $('#lostWipeStatus').val(),
            policeReportNumber: $('#lostPoliceNumber').val().trim(),
            insuranceClaimStatus: $('#lostInsuranceStatus').val(),
            insuranceClaimedAt: lostDateValue('lostInsuranceClaimedAt', 'insuranceClaimedAt', 10)
        };
        Object.keys(LOST_DATETIMES).forEach(function (key) {
            payload[LOST_DATETIMES[key]] = lostDateValue(key, LOST_DATETIMES[key], 16);
        });
        const $save = $('#lostIncidentSave').prop('disabled', true);
        $.ajax({
            url: `/api/assets/${$('#lostAssetId').val()}/lost-incident`,
            method: 'PUT',
            contentType: 'application/json',
            data: JSON.stringify(payload)
        }).done(function (res) {
            if (res.code === 200) {
                lostIncidentModal.hide();
                SES.toast.success(SES.i18n.t('asset.lostIncident.saved', '紛失の対応を保存しました'));
            } else {
                SES.toast.error(res.message || SES.i18n.t('asset.msg.saveFailed', '保存に失敗しました。'));
            }
        }).fail(function (xhr) {
            // HTTP応答がある失敗の理由は common.js の共通処理が出す。
            if (!xhr || !xhr.status) SES.toast.error(SES.i18n.t('asset.msg.saveFailed', '保存に失敗しました。'));
        }).always(function () { $save.prop('disabled', false); });
    });

    $('#reportLostForm').on('submit', function (e) {
        e.preventDefault();
        const details = $('#reportLostDetails').val().trim();
        if (!details) {
            SES.toast.error(SES.i18n.t('error.asset.lostDetailsRequired', '発生日時・場所・状況詳細を入力してください'));
            return;
        }
        const id = $('#reportLostAssetId').val();
        const tag = $('#reportLostAssetTag').val();
        const $submit = $('#reportLostSubmit').prop('disabled', true);
        $.ajax({
            url: `/api/assets/${id}/report-lost`,
            method: 'POST',
            contentType: 'application/json',
            data: JSON.stringify({ reason: details }),
            headers: SES.csrf.header()
        }).done(function (res) {
            if (res.code === 200) {
                reportLostModal.hide();
                SES.toast.success(SES.i18n.t('asset.reportLost.saved', '紛失を報告しました'));
                loadAssets(currentPage);
                // 対応を記録できる role は続けて「紛失の対応」を開く（#1004）。
                if (lostIncidentModal) openLostIncident(id, tag);
            } else {
                SES.toast.error(res.message || SES.i18n.t('asset.reportLost.failed', '紛失の報告に失敗しました'));
            }
        }).fail(function (xhr) {
            if (!xhr || !xhr.status) SES.toast.error(SES.i18n.t('asset.reportLost.failed', '紛失の報告に失敗しました'));
        }).always(function () { $submit.prop('disabled', false); });
    });

    // 初期化。通知から開いた時（?assetId=）は、対象の管理番号で絞って行を示す（#991）。
    let focusAssetId = new URLSearchParams(window.location.search).has('assetId')
        ? SES.focusTarget.id('assetId') : null;
    if (focusAssetId) {
        SES.focusTarget.load('/api/assets/' + focusAssetId).then(function (asset) {
            if (asset) $('#searchKeyword').val(asset.assetTag);
            else focusAssetId = null;
            loadAssets(1);
        });
    } else {
        loadAssets(1);
    }

    // 検索イベント
    $('#searchForm').on('submit', function (e) {
        e.preventDefault();
        loadAssets(1);
    });

    // 入力を止めたら検索する。検索ボタンを押さないと全件のまま残り、効いていないように見えた（#1835）
    $('#searchKeyword').on('input', function (e) {
        if (e.originalEvent && e.originalEvent.isComposing) return;
        clearTimeout(searchTimer);
        searchTimer = setTimeout(function () { loadAssets(1); }, 300);
    });

    $('#btnResetSearch').on('click', function () {
        $('#searchKeyword').val('');
        $('#searchCategory').val('');
        $('#searchStatus').val('');
        loadAssets(1);
    });

    // 新規登録モーダル
    $('#btnOpenCreateModal').on('click', function () {
        $('#assetForm')[0].reset();
        editingAssetVersion = null;
        $('#assetId').val('');
        $('#inputAssetTag').prop('readonly', false);
        $('#assetModalTitle').text(SES.i18n.t('asset.new', '資産新規登録'));
        assetModal.show();
    });

    // 資産保存
    $('#assetForm').on('submit', function (e) {
        e.preventDefault();
        const id = $('#assetId').val();
        const payload = {
            assetTag: $('#inputAssetTag').val().trim(),
            assetName: $('#inputAssetName').val().trim(),
            category: $('#inputCategory').val(),
            serialNo: $('#inputSerialNo').val().trim(),
            location: $('#inputLocation').val().trim(),
            purchaseDate: $('#inputPurchaseDate').val() || null,
            purchasePrice: $('#inputPurchasePrice').val() || null,
            leaseExpiry: $('#inputLeaseExpiry').val() || null,
            note: $('#inputNote').val().trim()
        };
        // 編集時のみ開始時の版を送る（#1693。新規登録では送らない）。
        if (id) payload.version = editingAssetVersion;

        const isEdit = !!id;
        const url = isEdit ? `/api/assets/${id}` : '/api/assets';
        const method = isEdit ? 'PUT' : 'POST';

        // 送信中は保存ボタンを無効化し、二度押しで2件目を送らない（#1162）
        const $submit = $(this).find('button[type="submit"]');
        if ($submit.prop('disabled')) { return; }
        $submit.prop('disabled', true);
        $.ajax({
            url: url,
            method: method,
            contentType: 'application/json',
            data: JSON.stringify(payload),
            headers: SES.csrf.header(),
            success: function (res) {
                if (res.code === 200) {
                    assetModal.hide();
                    SES.toast.success(isEdit ? SES.i18n.t('asset.msg.updated', '資産情報を更新しました。') : SES.i18n.t('asset.msg.created', '資産を登録しました。'));
                    loadAssets(currentPage);
                } else {
                    SES.toast.error(res.message || SES.i18n.t('asset.msg.saveFailed', '保存に失敗しました。'));
                }
            },
            error: function (xhr) {
                const msg = xhr.responseJSON ? xhr.responseJSON.message : SES.i18n.t('asset.msg.error', 'エラーが発生しました。');
                SES.toast.error(msg);
            },
            complete: function () {
                $submit.prop('disabled', false);
            }
        });
    });

    // 貸与確定
    $('#assignForm').on('submit', function (e) {
        e.preventDefault();
        const payload = {
            assetId: $('#assignAssetId').val(),
            assigneeType: $('#assignType').val(),
            assigneeId: $('#assignTargetId').val(),
            startDate: $('#assignStartDate').val(),
            expectedReturnDate: $('#assignExpectedReturnDate').val() || null,
            note: $('#assignNote').val().trim()
        };

        $.ajax({
            url: '/api/asset-assignments',
            method: 'POST',
            contentType: 'application/json',
            data: JSON.stringify(payload),
            headers: SES.csrf.header(),
            success: function (res) {
                if (res.code === 200) {
                    assignModal.hide();
                    SES.toast.success(SES.i18n.t('asset.msg.assigned', '資産を貸与しました。'));
                    loadAssets(currentPage);
                } else {
                    SES.toast.error(res.message || SES.i18n.t('asset.msg.assignFailed', '貸与に失敗しました。'));
                }
            },
            error: function (xhr) {
                const msg = xhr.responseJSON ? xhr.responseJSON.message : SES.i18n.t('asset.msg.assignError', '貸与エラーが発生しました。');
                SES.toast.error(msg);
            }
        });
    });

    // 返却確定
    $('#returnForm').on('submit', function (e) {
        e.preventDefault();
        const id = $('#returnAssignmentId').val();
        const payload = {
            actualReturnDate: $('#returnActualDate').val(),
            note: $('#returnNote').val().trim()
        };

        $.ajax({
            url: `/api/asset-assignments/${id}/return`,
            method: 'POST',
            contentType: 'application/json',
            data: JSON.stringify(payload),
            headers: SES.csrf.header(),
            success: function (res) {
                if (res.code === 200) {
                    returnModal.hide();
                    SES.toast.success(SES.i18n.t('asset.msg.returned', '資産の返却を確認しました。'));
                    loadAssets(currentPage);
                } else {
                    SES.toast.error(res.message || SES.i18n.t('asset.msg.returnFailed', '返却処理に失敗しました。'));
                }
            },
            error: function (xhr) {
                const msg = xhr.responseJSON ? xhr.responseJSON.message : SES.i18n.t('asset.msg.returnError', '返却処理エラーが発生しました。');
                SES.toast.error(msg);
            }
        });
    });

    // 一覧とCSV出力で共有する検索条件（#1012。条件の定義を二重に持たない）。
    function currentSearchParams() {
        return {
            keyword: $('#searchKeyword').val().trim(),
            category: $('#searchCategory').val(),
            status: $('#searchStatus').val()
        };
    }

    // 現在の絞り込みをCSV出力リンクへ反映する。空の条件は付けない。
    function updateAssetExportLink() {
        const params = new URLSearchParams();
        const search = currentSearchParams();
        Object.keys(search).forEach(function (key) {
            if (search[key]) params.set(key, search[key]);
        });
        const query = params.toString();
        $('#btnExportCsv').attr('href', '/api/assets/export' + (query ? '?' + query : ''));
    }

    // 一覧読み込み
    function loadAssets(page) {
        clearTimeout(searchTimer);
        const seq = ++assetLoadSeq;
        currentPage = page;
        // リセット・通知からの初期表示など、入力イベントを通らない変更も出力へ追随させる。
        updateAssetExportLink();
        const params = Object.assign({
            page: page,
            size: pageSize
        }, currentSearchParams());

        $.ajax({
            url: '/api/assets',
            method: 'GET',
            data: params,
            success: function (res) {
                if (seq !== assetLoadSeq) return;
                if (res.code === 200) {
                    renderTable(res.data.records);
                    if (focusAssetId) {
                        const button = document.querySelector(`#assetTableBody [data-id="${focusAssetId}"]`);
                        focusAssetId = null;
                        SES.focusTarget.row(button ? button.closest('tr') : null);
                    }
                    renderPagination(res.data);
                }
            }
        });
    }

    // 「保管場所 / 貸与先」列: 貸与中は貸与先名、そうでなければ保管場所を表示する（#840）。
    // 氏名が解決できない貸与中（scope外・削除済み等）は内部コードを出さず汎用ラベルにする。
    function locationOrAssigneeLabel(a) {
        if (a.currentAssigneeName) {
            return a.currentAssigneeName;
        }
        if (a.status === 'ASSIGNED' || a.currentAssigneeType) {
            const typeLabel = ASSIGNEE_TYPE_LABELS[a.currentAssigneeType];
            return typeLabel
                ? SES.i18n.t('asset.assigneeUnknown', [typeLabel], typeLabel)
                : SES.i18n.t('asset.history.assignee', '貸与先');
        }
        return a.location || '-';
    }

    function renderTable(records) {
        const tbody = $('#assetTableBody');
        tbody.empty();

        if (!records || records.length === 0) {
            tbody.append('<tr><td colspan="8" class="text-center py-4 text-muted">' + escapeHtml(SES.i18n.t('asset.empty', '該当する資産がありません')) + '</td></tr>');
            return;
        }

        records.forEach(function (a) {
            const statusBadge = getStatusBadge(a.status);
            const tr = $(`
                <tr>
                    <td><strong class="text-info">${escapeHtml(a.assetTag)}</strong></td>
                    <td class="prose-cell">
                        <div class="fw-bold">${escapeHtml(a.assetName)}</div>
                        <small class="text-muted">${escapeHtml(a.note || '')}</small>
                    </td>
                    <td><span class="badge bg-dark border border-secondary">${escapeHtml(CATEGORY_LABELS[a.category] || a.category)}</span></td>
                    <td class="small text-nowrap">${escapeHtml(a.serialNo || '-')}</td>
                    <td>${statusBadge}</td>
                    <td>${escapeHtml(locationOrAssigneeLabel(a))}</td>
                    <td class="small">
                        <div>${a.purchaseDate || '-'}</div>
                        <div class="text-muted">${a.purchasePrice ? escapeHtml(SES.i18n.t('asset.priceYen', [Number(a.purchasePrice).toLocaleString()])) : '-'}</div>
                    </td>
                    <td class="text-end text-nowrap">
                        <div class="btn-group btn-group-sm text-nowrap">
                            ${a.status === 'IN_STOCK' ? `<button class="btn btn-outline-primary btn-sm text-nowrap btn-assign" data-id="${a.id}" data-tag="${escapeHtml(a.assetTag)}" data-name="${escapeHtml(a.assetName)}">${escapeHtml(SES.i18n.t('asset.action.assign', '貸与'))}</button>` : ''}
                            ${a.status === 'ASSIGNED' || a.status === 'LOST' ? `<button class="btn btn-outline-success btn-sm text-nowrap btn-return-open" data-id="${a.id}">${escapeHtml(SES.i18n.t('asset.action.return', '返却'))}</button>` : ''}
                            <button class="btn btn-outline-secondary btn-sm text-nowrap btn-edit" data-id="${a.id}">${escapeHtml(SES.i18n.t('common.edit', '編集'))}</button>
                            <button class="btn btn-outline-info btn-sm text-nowrap btn-history" data-id="${a.id}" data-tag="${escapeHtml(a.assetTag)}">${escapeHtml(SES.i18n.t('asset.action.history', '履歴'))}</button>
                            ${a.status !== 'LOST' && a.status !== 'DISPOSED' && reportLostModal ? `<button class="btn btn-outline-danger btn-sm text-nowrap btn-report-lost" data-id="${a.id}" data-tag="${escapeHtml(a.assetTag)}">${escapeHtml(SES.i18n.t('asset.action.reportLost', '紛失報告'))}</button>` : ''}
                            ${a.status === 'LOST' && lostIncidentModal ? `<button class="btn btn-outline-danger btn-sm text-nowrap btn-lost-incident" data-id="${a.id}" data-tag="${escapeHtml(a.assetTag)}">${escapeHtml(SES.i18n.t('asset.action.lostIncident', '紛失の対応'))}</button>` : ''}
                            ${a.status === 'LOST' ? `<button class="btn btn-outline-warning btn-sm text-nowrap btn-found-restore" data-id="${a.id}">${escapeHtml(SES.i18n.t('asset.action.found', '発見・復帰'))}</button>` : ''}
                            ${a.status !== 'DISPOSED' && a.status !== 'ASSIGNED' ? `<button class="btn btn-outline-danger btn-sm text-nowrap btn-dispose" data-id="${a.id}">${escapeHtml(SES.i18n.t('asset.action.dispose', '廃棄'))}</button>` : ''}
                        </div>
                    </td>
                </tr>
            `);
            tbody.append(tr);
        });

        $('.btn-lost-incident').on('click', function () {
            openLostIncident($(this).data('id'), $(this).attr('data-tag'));
        });

        $('.btn-report-lost').on('click', function () {
            $('#reportLostAssetId').val($(this).data('id'));
            $('#reportLostAssetTag').val($(this).attr('data-tag'));
            $('#reportLostTitle').text(SES.i18n.t('asset.reportLost.title', [$(this).attr('data-tag')]));
            $('#reportLostDetails').val('');
            reportLostModal.show();
        });

        // 貸与ボタン
        $('.btn-assign').on('click', function () {
            const id = $(this).data('id');
            const tag = $(this).data('tag');
            const name = $(this).data('name');
            $('#assignAssetId').val(id);
            $('#assignAssetSummary').val(`${tag} - ${name}`);
            $('#assignStartDate').val(SES.util.getLocalDateString());
            loadAssignTargetOptions();
            assignModal.show();
        });

        // 返却ボタン
        $('.btn-return-open').on('click', function () {
            const assetId = $(this).data('id');
            $.ajax({
                url: `/api/assets/${assetId}/assignments`,
                method: 'GET',
                success: function (res) {
                    if (res.code === 200 && res.data.length > 0) {
                        const active = res.data.find(x => x.status === 'ACTIVE' || x.status === 'OVERDUE');
                        if (active) {
                            $('#returnAssignmentId').val(active.id);
                            $('#returnActualDate').val(SES.util.getLocalDateString());
                            returnModal.show();
                        } else {
                            SES.toast.error(SES.i18n.t('asset.msg.noActiveAssignment', '有効な貸与レコードが見つかりません。'));
                        }
                    }
                }
            });
        });

        // 編集ボタン
        $('.btn-edit').on('click', function () {
            const id = $(this).data('id');
            $.ajax({
                url: `/api/assets/${id}`,
                method: 'GET',
                success: function (res) {
                    if (res.code === 200) {
                        const a = res.data;
                        editingAssetVersion = a.version != null ? a.version : null;
                        $('#assetId').val(a.id);
                        $('#inputAssetTag').val(a.assetTag).prop('readonly', true);
                        $('#inputAssetName').val(a.assetName);
                        // 選択肢に無い現在値（旧区分等）でも編集保存で消えないよう選択肢へ補う。
                        if (a.category && !$('#inputCategory option[value="' + a.category + '"]').length) {
                            $('#inputCategory').append($('<option>').val(a.category).text(a.category));
                        }
                        $('#inputCategory').val(a.category);
                        $('#inputSerialNo').val(a.serialNo);
                        $('#inputLocation').val(a.location);
                        $('#inputPurchaseDate').val(a.purchaseDate);
                        $('#inputPurchasePrice').val(a.purchasePrice);
                        $('#inputLeaseExpiry').val(a.leaseExpiry);
                        $('#inputNote').val(a.note);
                        $('#assetModalTitle').text(SES.i18n.t('asset.editTitle', '資産情報編集'));
                        assetModal.show();
                    }
                }
            });
        });

        // 履歴ボタン
        $('.btn-history').on('click', function () {
            const id = $(this).data('id');
            const tag = $(this).data('tag');
            $('#historyModalTitle').text(SES.i18n.t('asset.history.titleWithTag', [tag]));

            $.ajax({
                url: `/api/assets/${id}/events`,
                method: 'GET',
                success: function (res) {
                    const eBody = $('#historyEventsBody');
                    eBody.empty();
                    if (res.data && res.data.length > 0) {
                        res.data.forEach(function (e) {
                            const summary = historySummaryLabel(e);
                            eBody.append(`<tr><td><small>${e.eventTime ? e.eventTime.replace('T', ' ').substring(0, 19) : '-'}</small></td><td><span class="badge bg-secondary">${escapeHtml(EVENT_TYPE_LABELS[e.eventType] || ASSET_OTHER)}</span></td><td>${escapeHtml(statusLabel(e.fromStatus))} → ${escapeHtml(statusLabel(e.toStatus))}</td><td>${escapeHtml(summary)}</td></tr>`);
                        });
                    } else {
                        eBody.append('<tr><td colspan="4" class="text-center text-muted">' + escapeHtml(SES.i18n.t('asset.history.noEvents', 'イベント履歴なし')) + '</td></tr>');
                    }
                }
            });

            $.ajax({
                url: `/api/assets/${id}/assignments`,
                method: 'GET',
                success: function (res) {
                    const aBody = $('#historyAssignmentsBody');
                    aBody.empty();
                    if (res.data && res.data.length > 0) {
                        res.data.forEach(function (as) {
                            aBody.append(`<tr><td>${escapeHtml(assigneeLabel(as.assigneeType, as.assigneeName))}</td><td>${as.startDate || '-'}</td><td>${as.expectedReturnDate || '-'}</td><td>${as.actualReturnDate || '<span class="text-warning">' + escapeHtml(STATUS_LABELS.ASSIGNED) + '</span>'}</td><td><span class="badge bg-dark">${escapeHtml(ASSIGNMENT_STATUS_LABELS[as.status] || ASSET_OTHER)}</span></td></tr>`);
                        });
                    } else {
                        aBody.append('<tr><td colspan="5" class="text-center text-muted">' + escapeHtml(SES.i18n.t('asset.history.noAssignments', '貸与履歴なし')) + '</td></tr>');
                    }
                }
            });

            historyModal.show();
        });

        // 発見・復帰ボタン（紛失資産が見つかった場合。貸与が残れば貸与中へ戻る）
        $('.btn-found-restore').on('click', function () {
            const id = $(this).data('id');
            Swal.fire({
                title: SES.i18n.t('asset.found.title', '発見・復帰しますか？'),
                text: SES.i18n.t('asset.found.text', '紛失中の資産を復帰します。未返却の貸与が残っている場合は貸与中へ戻ります。'),
                icon: 'question',
                showCancelButton: true,
                confirmButtonText: SES.i18n.t('asset.found.confirm', '復帰する'),
                cancelButtonText: SES.i18n.t('common.btn.cancel', 'キャンセル')
            }).then((result) => {
                if (!result.isConfirmed) {
                    return;
                }
                $.ajax({
                    url: `/api/assets/${id}/restore-stock`,
                    method: 'POST',
                    contentType: 'application/json',
                    data: JSON.stringify({ reason: SES.i18n.t('asset.action.found', '発見・復帰') }),
                    headers: SES.csrf.header(),
                    success: function (res) {
                        if (res.code === 200) {
                            loadAssets(currentPage);
                        } else {
                            SES.toast.error(res.message || SES.i18n.t('error.saveFailed'));
                        }
                    },
                    error: function (xhr) {
                        SES.toast.error((xhr.responseJSON && xhr.responseJSON.message) || SES.i18n.t('error.saveFailed'));
                    }
                });
            });
        });

        // 廃棄ボタン
        $('.btn-dispose').on('click', function () {
            const id = $(this).data('id');
            Swal.fire({
                title: SES.i18n.t('asset.dispose.title', '資産を廃棄しますか？'),
                text: SES.i18n.t('asset.dispose.text', 'この操作を行うとステータスが「廃棄済」に変更されます。'),
                icon: 'warning',
                input: 'textarea',
                inputLabel: SES.i18n.t('asset.dispose.reason'),
                inputAttributes: { maxlength: '200' },
                inputValidator: value => (value || '').trim()
                    ? undefined : SES.i18n.t('error.asset.disposeReasonRequired'),
                showCancelButton: true,
                confirmButtonText: SES.i18n.t('asset.dispose.confirm', '廃棄する'),
                cancelButtonText: SES.i18n.t('common.btn.cancel', 'キャンセル'),
                confirmButtonColor: '#d33'
            }).then((result) => {
                if (result.isConfirmed) {
                    $.ajax({
                        url: `/api/assets/${id}/dispose`,
                        method: 'POST',
                        contentType: 'application/json',
                        data: JSON.stringify({ reason: result.value.trim() }),
                        headers: SES.csrf.header(),
                        success: function (res) {
                            if (res.code === 200) {
                                SES.toast.success(SES.i18n.t('asset.msg.disposed', '資産を廃棄処理しました。'));
                                loadAssets(currentPage);
                            } else {
                                SES.toast.error(res.message || SES.i18n.t('asset.msg.disposeFailed', '廃棄に失敗しました。'));
                            }
                        },
                        error: function (xhr) {
                            SES.toast.error((xhr.responseJSON && xhr.responseJSON.message)
                                || SES.i18n.t('asset.msg.disposeFailed', '廃棄に失敗しました。'));
                        }
                    });
                }
            });
        });
    }

    function getStatusBadge(status) {
        switch (status) {
            case 'IN_STOCK':
                return '<span class="badge bg-success">' + escapeHtml(STATUS_LABELS.IN_STOCK) + '</span>';
            case 'ASSIGNED':
                return '<span class="badge bg-primary">' + escapeHtml(STATUS_LABELS.ASSIGNED) + '</span>';
            case 'UNDER_MAINTENANCE':
                return '<span class="badge bg-warning text-dark">' + escapeHtml(STATUS_LABELS.UNDER_MAINTENANCE) + '</span>';
            case 'LOST':
                return '<span class="badge bg-danger">' + escapeHtml(STATUS_LABELS.LOST) + '</span>';
            case 'DISPOSED':
                return '<span class="badge bg-secondary">' + escapeHtml(STATUS_LABELS.DISPOSED) + '</span>';
            case 'RESERVED':
                return '<span class="badge bg-info text-dark">' + escapeHtml(STATUS_LABELS.RESERVED) + '</span>';
            default:
                // 未知の内部コードをそのまま出さない。
                return '<span class="badge bg-dark">' + escapeHtml(ASSET_OTHER) + '</span>';
        }
    }

    function renderPagination(pageData) {
        $('#paginationInfo').text(!pageData.total ? SES.i18n.t('common.page.totalZero', '全 0 件')
            : SES.i18n.t('common.page.infoWithPages', [pageData.total, pageData.current, pageData.pages || 1]));
        const p = $('#pagination');
        p.empty();

        if (pageData.pages <= 1) return;

        if (pageData.current > 1) {
            p.append(`<li class="page-item"><a class="page-link bg-dark text-white border-secondary" href="javascript:void(0)" onclick="loadAssets(${pageData.current - 1})">${escapeHtml(SES.i18n.t('common.page.prev', '前へ'))}</a></li>`);
        }

        for (let i = 1; i <= pageData.pages; i++) {
            if (i === pageData.current) {
                p.append(`<li class="page-item active"><span class="page-link bg-primary border-primary">${i}</span></li>`);
            } else if (i === 1 || i === pageData.pages || Math.abs(i - pageData.current) <= 2) {
                p.append(`<li class="page-item"><a class="page-link bg-dark text-white border-secondary" href="javascript:void(0)" onclick="loadAssets(${i})">${i}</a></li>`);
            }
        }

        if (pageData.current < pageData.pages) {
            p.append(`<li class="page-item"><a class="page-link bg-dark text-white border-secondary" href="javascript:void(0)" onclick="loadAssets(${pageData.current + 1})">${escapeHtml(SES.i18n.t('common.page.next', '次へ'))}</a></li>`);
        }
    }

    function escapeHtml(str) {
        if (!str) return '';
        return String(str)
            .replace(/&/g, '&amp;')
            .replace(/</g, '&lt;')
            .replace(/>/g, '&gt;')
            .replace(/"/g, '&quot;')
            .replace(/'/g, '&#039;');
    }

    window.loadAssets = loadAssets;
});
