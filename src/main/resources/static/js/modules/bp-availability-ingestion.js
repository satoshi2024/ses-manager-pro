/**
 * 外部要員在庫メール取込モジュール
 */
(function () {
    'use strict';

    const IS_REVIEW_PAGE = typeof JOB_ID !== 'undefined' && JOB_ID != null;
    let currentPage = 1;
    let hasInProgress = false;

    function t(key, fallback) {
        return SES.i18n.t(key, fallback);
    }

    // 取込ジョブのステータス（DB値は日本語のまま）を表示言語の文言にする（#560）。
    // 案件・履歴書の取込と同じ6状態のため、同じ表示キーを使う。
    const STATUS_LABEL_KEYS = {
        '取込待ち': 'resumeIngestion.status.pending',
        '抽出中': 'resumeIngestion.status.parsing',
        '要確認': 'resumeIngestion.status.review',
        '確定済': 'resumeIngestion.status.done',
        '却下': 'resumeIngestion.status.rejected',
        '失敗': 'resumeIngestion.status.failed'
    };
    function statusLabel(status) {
        const key = STATUS_LABEL_KEYS[status];
        return key ? t(key, status) : (status || '');
    }

    // サーバーが返した利用者向けメッセージ（ApiResult.message）を優先して示す（#558）。
    function xhrMessage(xhr, fallback) {
        const payload = xhr && xhr.responseJSON;
        return (payload && payload.message) || fallback;
    }

    /* ================================================================
     * 一覧画面
     * ================================================================ */
    function loadList(page) {
        currentPage = page || 1;
        const status = $('#filterStatus').val();
        $.ajax({
            url: '/api/bp-availability-ingestions',
            data: { current: currentPage, size: 10, status: status },
            success: function (res) {
                if (res.code !== 200) {
                    Toast.error(res.message || t('mailIngestion.msg.fetchFailed', '取得に失敗しました。'));
                    return;
                }
                renderTable(res.data.records);
                renderPagination(res.data, loadList);
            }
        });
    }

    function renderTable(rows) {
        const tbody = $('#bpi-table-body');
        tbody.empty();
        hasInProgress = Array.isArray(rows) && rows.some(r => r.status === '取込待ち' || r.status === '抽出中');
        if (!rows || rows.length === 0) {
            tbody.append(`<tr><td colspan="4" class="text-center text-muted py-4">${SES.escapeHtml(t('common.noData', 'データがありません'))}</td></tr>`);
            return;
        }
        rows.forEach(function (row) {
            const badgeClass = statusBadge(row.status);
            const errorDetail = (row.status === '失敗' && row.errorMessage)
                ? `<div class="small text-danger mt-1">${SES.escapeHtml(row.errorMessage)}</div>`
                : '';
            const nameCol = row.fileExt !== 'PASTE' 
                ? `<i class="bi bi-file-earmark-text me-1"></i>${SES.escapeHtml(row.originalFileName || '-')}`
                : `<i class="bi bi-clipboard me-1"></i>${SES.escapeHtml(t('mailIngestion.paste', 'テキスト貼付'))}`;
            tbody.append(`
                <tr>
                    <td class="ps-4">${nameCol}</td>
                    <td><span class="badge ${badgeClass}">${SES.escapeHtml(statusLabel(row.status))}</span>${errorDetail}</td>
                    <td class="text-nowrap">${row.createdAt ? SES.escapeHtml(String(row.createdAt).replace('T', ' ').substring(0, 16)) : '-'}</td>
                    <td class="text-end pe-4">
<div class="d-inline-flex flex-nowrap justify-content-end align-items-center gap-1">${row.status === '要確認' ? `<a href="/bp-availability-ingestion/review/${row.id}" class="btn btn-sm btn-outline-primary text-nowrap">${SES.escapeHtml(t('projectIngestion.review', 'レビュー'))}</a>` : ''}
                        ${row.status === '失敗' ? `<a href="/bp-availability-ingestion/review/${row.id}" class="btn btn-sm btn-outline-primary text-nowrap">${SES.escapeHtml(t('mailIngestion.manualEntry', '手入力で登録'))}</a>` : ''}
                        ${row.status === '失敗' ? `<button class="btn btn-sm btn-outline-warning text-nowrap" onclick="reparseJob(${row.id})">${SES.escapeHtml(t('projectIngestion.reparse', '再解析'))}</button>` : ''}
                    </div>
</td>
                </tr>
            `);
        });
    }

    function renderPagination(pageData, callback) {
        const container = $('#bpi-pagination');
        container.empty();
        const total = pageData.total || 0;
        const size = pageData.size || 10;
        const current = pageData.current || 1;
        const pages = Math.ceil(total / size);
        const totalLabel = SES.escapeHtml(SES.i18n.t('common.page.totalCount', [total], '全 {0} 件'));
        if (pages <= 1) { container.append(`<small class="text-muted">${totalLabel}</small>`); return; }
        let nav = `<small class="text-muted">${totalLabel}</small><nav><ul class="pagination pagination-sm mb-0">`;
        for (let i = 1; i <= Math.min(pages, 10); i++) {
            nav += `<li class="page-item${i === current ? ' active' : ''}"><a class="page-link" href="#" onclick="${callback.name}(${i});return false;">${i}</a></li>`;
        }
        nav += '</ul></nav>';
        container.html(nav);
    }

    function statusBadge(status) {
        const map = {
            '取込待ち': 'bg-secondary',
            '抽出中': 'bg-info text-dark',
            '要確認': 'bg-warning text-dark',
            '確定済': 'bg-success',
            '却下': 'bg-dark',
            '失敗': 'bg-danger'
        };
        return map[status] || 'bg-secondary';
    }

    function reparseJob(id) {
        $.ajax({
            url: '/api/bp-availability-ingestions/' + id + '/reparse',
            method: 'POST',
            headers: SES.csrf.header(),
            success: function (res) {
                if (res.code === 200) {
                    Toast.success(t('mailIngestion.msg.reparseStarted', '再解析を開始しました。'));
                    loadList(currentPage);
                } else {
                    Toast.error(res.message || t('mailIngestion.msg.failed', '失敗しました。'));
                }
            }
        });
    }

    function uploadEml() {
        const file = document.getElementById('emlFile').files[0];
        if (!file) { Toast.error(t('mailIngestion.msg.selectFile', 'ファイルを選択してください。')); return; }
        const fd = new FormData();
        fd.append('file', file);

        $('#btn-do-upload').prop('disabled', true).text(t('common.processing', '処理中...'));
        $.ajax({
            url: '/api/bp-availability-ingestions/upload',
            method: 'POST',
            data: fd,
            processData: false,
            contentType: false,
            headers: SES.csrf.header(),
            success: function (res) {
                if (res.code === 200) {
                    bootstrap.Modal.getInstance(document.getElementById('uploadModal')).hide();
                    Toast.success(t('mailIngestion.msg.uploaded', 'アップロードしました。解析中...'));
                    loadList(1);
                } else {
                    Toast.error(res.message || t('mailIngestion.msg.uploadFailed', 'アップロードに失敗しました。'));
                }
            },
            error: function (xhr) { Toast.error(xhrMessage(xhr, t('mailIngestion.msg.uploadFailed', 'アップロードに失敗しました。'))); },
            complete: function () {
                $('#btn-do-upload').prop('disabled', false).text(t('projectIngestion.upload', 'アップロード'));
            }
        });
    }

    function pasteText() {
        const text = $('#pasteText').val().trim();
        if (!text) { Toast.error(t('mailIngestion.msg.enterText', 'テキストを入力してください。')); return; }

        $('#btn-do-paste').prop('disabled', true).text(t('common.processing', '処理中...'));
        $.ajax({
            url: '/api/bp-availability-ingestions/paste',
            method: 'POST',
            contentType: 'application/json',
            data: JSON.stringify({ text: text }),
            headers: SES.csrf.header(),
            success: function (res) {
                if (res.code === 200) {
                    bootstrap.Modal.getInstance(document.getElementById('pasteModal')).hide();
                    Toast.success(t('mailIngestion.msg.pasted', '取り込みました。解析中...'));
                    loadList(1);
                } else {
                    Toast.error(res.message || t('mailIngestion.msg.pasteFailed', '取込に失敗しました。'));
                }
            },
            error: function (xhr) { Toast.error(xhrMessage(xhr, t('mailIngestion.msg.pasteFailed', '取込に失敗しました。'))); },
            complete: function () {
                $('#btn-do-paste').prop('disabled', false).text(t('mailIngestion.startImport', '取込開始'));
            }
        });
    }

    /* ================================================================
     * レビュー画面
     * ================================================================ */
    let currentJob = null;
    // 所属BP候補の読込完了フラグ。読込前・読込失敗のまま確定/一時保存すると
    // 保存済みの所属BPが（未設定）として黙って消えるため、完了まで止める。
    let bpCompanyOptionsLoaded = false;

    function loadJob() {
        $.ajax({
            url: '/api/bp-availability-ingestions/' + JOB_ID,
            success: function (res) {
                if (res.code !== 200) { Toast.error(res.message); return; }
                currentJob = res.data;
                populateForm(currentJob);
            }
        });
    }

    // 所属BPの候補を読み込む（#292）。レビュー保存済みの選択を復元し、
    // 未選択でも解析結果の会社名と一致するBP会社があれば自動で選択する。
    // 一致しない場合は解析結果名をヒント表示し、黙って捨てない。
    function loadBpCompanyOptions(data) {
        bpCompanyOptionsLoaded = false;
        $.ajax({
            url: '/api/bp-availabilities/bp-company-options',
            success: function (res) {
                const sel = $('#rv-bpCompanyId');
                sel.empty();
                sel.append('<option value="">' + SES.escapeHtml(t('bpAvailability.unset', '（未設定）')) + '</option>');
                let selectedId = data.bpCompanyId != null ? String(data.bpCompanyId) : '';
                let found = false;
                const nameMatches = [];
                (res.data || []).forEach(function (c) {
                    const opt = document.createElement('option');
                    opt.value = c.id;
                    opt.textContent = c.name;
                    sel.append(opt);
                    if (selectedId && String(c.id) === selectedId) found = true;
                    if (!selectedId && data.bpCompany && c.name === data.bpCompany) {
                        nameMatches.push(c);
                    }
                });
                // 同名のBP会社が複数ある場合は最後の一致を黙って選ばず、
                // 未選択のままユーザーに選ばせる（下のヒント表示）。
                if (nameMatches.length === 1) {
                    selectedId = String(nameMatches[0].id);
                    found = true;
                }
                if (selectedId && !found) {
                    const opt = document.createElement('option');
                    opt.value = selectedId;
                    opt.textContent = data.bpCompany
                        || SES.i18n.t('bpAvailability.bpCompanyIdLabel', [selectedId], 'BP会社ID: {0}');
                    sel.append(opt);
                }
                sel.val(selectedId);
                const hint = $('#rv-bpCompanyHint');
                if (nameMatches.length > 1 && !sel.val()) {
                    hint.text(SES.i18n.t('bpAvailabilityIngestion.hint.bpCompanyAmbiguous', [data.bpCompany],
                        '解析結果の所属BP「{0}」と同名のBP会社が複数あります。所属BPを選んでください。'))
                        .removeClass('d-none');
                } else if (data.bpCompany && !sel.val()) {
                    hint.text(SES.i18n.t('bpAvailabilityIngestion.hint.bpCompanyUnmatched', [data.bpCompany],
                        '解析結果の所属BP「{0}」に一致するBP会社がありません。所属BPを選ぶか、未設定のまま確定してください。'))
                        .removeClass('d-none');
                } else {
                    hint.addClass('d-none').text('');
                }
                bpCompanyOptionsLoaded = true;
            },
            error: function (err) { if (!err || !err.status) Toast.error(t('bpAvailability.msg.bpCompanyFetchFailed', 'BP会社一覧の取得に失敗しました。')); }
        });
    }

    // 原本の種別は内部値（PASTE / 拡張子）をそのまま出さず、利用者向け文言にする（#299）。
    function sourceTypeLabel(fileExt) {
        if (!fileExt || fileExt === 'PASTE') return t('mailIngestion.paste', 'テキスト貼付');
        return SES.i18n.t('bpAvailabilityIngestion.source.file', [fileExt.toLowerCase()], '{0}ファイル');
    }

    function populateForm(job) {
        let parsed = null;
        if (job.parsedJson) {
            try { parsed = JSON.parse(job.parsedJson); } catch (e) {}
        }

        const data = parsed && parsed.availability ? parsed.availability : (parsed || {});
        $('#rv-initialName').val(data.initialName || '');
        loadBpCompanyOptions(data);
        $('#rv-unitPrice').val(data.unitPrice != null ? data.unitPrice : '');
        $('#rv-experienceYears').val(data.experienceYears != null ? data.experienceYears : '');
        $('#rv-availableFrom').val(data.availableFrom || '');
        $('#rv-remarks').val(data.remarks || '');
        $('#rv-reviewNote').val(job.reviewNote || '');
        
        $('#rv-rawText').val(job.extractedText || '');
        $('#rv-sourceType').text(sourceTypeLabel(job.fileExt));

        const warningTexts = (parsed && parsed.warnings) ? parsed.warnings.slice() : [];
        if (job.status === '失敗') {
            // 解析失敗でも原本を見ながら手入力して確定できる（#1188）
            warningTexts.unshift(t('mailIngestion.failedManualNotice',
                '解析に失敗しました。原本を見ながら手入力して確定できます。再解析もできます。')
                + (job.errorMessage ? '（' + job.errorMessage + '）' : ''));
        }
        if (warningTexts.length > 0) {
            $('#bpi-warnings').text(warningTexts.join(' / ')).removeClass('d-none');
        }

        const skills = data.skills || [];
        renderSkills(skills);
    }

    function renderSkills(skills) {
        const container = $('#rv-skills-container');
        container.empty();
        skills.forEach(function (sk, i) {
            container.append(`
                <div class="d-flex gap-2 mb-2 skill-row">
                    <input type="text" class="form-control bg-dark border-secondary text-light skill-name" value="${SES.escapeHtml(typeof sk === 'object' ? sk.name : sk)}" placeholder="${SES.escapeHtml(t('mailIngestion.skillName', 'スキル名'))}">
                    <button type="button" class="btn btn-sm btn-outline-danger" onclick="$(this).closest('.skill-row').remove()">${SES.escapeHtml(t('common.delete', '削除'))}</button>
                </div>
            `);
        });
    }

    function ensureBpCompanyOptionsLoaded() {
        if (bpCompanyOptionsLoaded) return true;
        Toast.error(t('bpAvailabilityIngestion.msg.bpCompanyOptionsLoading', '所属BPの候補を読み込み中です。読み込み完了後に保存してください。'));
        return false;
    }

    function collectReviewData() {
        const skills = [];
        $('.skill-row').each(function () {
            const name = $(this).find('.skill-name').val().trim();
            if (name) {
                skills.push(name); // ReviewedBpAvailabilityDto expects List<String>
            }
        });
        return {
            initialName: $('#rv-initialName').val().trim() || null,
            bpCompanyId: parseInt($('#rv-bpCompanyId').val()) || null,
            bpCompany: $('#rv-bpCompanyId').val()
                ? $('#rv-bpCompanyId option:selected').text().trim() : null,
            unitPrice: numberOrNull('#rv-unitPrice'),
            experienceYears: numberOrNull('#rv-experienceYears'),
            availableFrom: $('#rv-availableFrom').val() || null,
            remarks: $('#rv-remarks').val().trim() || null,
            skills: skills,
            reviewNote: $('#rv-reviewNote').val().trim() || null,
            // 画面を開いた時の version（#1694）。古い画面からの保存・確定は 409。
            version: currentJob && currentJob.version != null ? currentJob.version : null
        };
    }

    // 確定前の入力検査（在庫編集・サーバー側 BpAvailabilityFieldRules と同じ上限・同じメッセージキー、#558）。
    // 数値欄は 0 も入力どおり送り、未入力だけを null にする（parseInt(...) || null では 0 が消える、#559）。
    function numberOrNull(selector) {
        const value = $(selector).val();
        const raw = String(value == null ? '' : value).trim();
        if (raw === '') return null;
        const n = Number(raw);
        return Number.isFinite(n) ? n : null;
    }

    function reviewFieldError(data) {
        if (data.initialName && data.initialName.length > 50) {
            return { selector: '#rv-initialName', message: SES.i18n.t('error.bpAvailability.validation.initialNameTooLong',
                'イニシャルは50文字以内で入力してください') };
        }
        if (data.unitPrice != null && data.unitPrice < 0) {
            return { selector: '#rv-unitPrice', message: SES.i18n.t('error.bpAvailability.validation.unitPriceNegative',
                '単価は0以上で入力してください') };
        }
        if (data.experienceYears != null && data.experienceYears < 0) {
            return { selector: '#rv-experienceYears', message: SES.i18n.t('error.bpAvailability.validation.experienceYearsNegative',
                '経験年数は0以上で入力してください') };
        }
        if (data.remarks && data.remarks.length > 500) {
            return { selector: '#rv-remarks', message: SES.i18n.t('error.bpAvailability.validation.remarksTooLong',
                '備考は500文字以内で入力してください') };
        }
        return null;
    }

    function validateReviewData(data) {
        $('#rv-initialName, #rv-unitPrice, #rv-experienceYears, #rv-remarks').removeClass('is-invalid');
        const fieldError = reviewFieldError(data);
        if (!fieldError) return true;
        $(fieldError.selector).addClass('is-invalid').trigger('focus');
        Toast.error(fieldError.message);
        return false;
    }

    /* ================================================================
     * 初期化
     * ================================================================ */
    $(function () {
        if (IS_REVIEW_PAGE) {
            loadJob();

            $('#btn-add-skill').on('click', function () {
                $('#rv-skills-container').append(`
                    <div class="d-flex gap-2 mb-2 skill-row">
                        <input type="text" class="form-control bg-dark border-secondary text-light skill-name" placeholder="${SES.escapeHtml(t('mailIngestion.skillName', 'スキル名'))}">
                        <button type="button" class="btn btn-sm btn-outline-danger" onclick="$(this).closest('.skill-row').remove()">${SES.escapeHtml(t('common.delete', '削除'))}</button>
                    </div>
                `);
            });

            $('#btn-save-review').on('click', function () {
                if (!ensureBpCompanyOptionsLoaded()) return;
                const data = collectReviewData();
                $.ajax({
                    url: '/api/bp-availability-ingestions/' + JOB_ID + '/review',
                    method: 'PUT',
                    contentType: 'application/json',
                    data: JSON.stringify(data),
                    headers: SES.csrf.header(),
                    success: function (res) {
                        if (res.code === 200) {
                            // 一時保存でサーバの version が 1 進むため、続けて確定できるよう合わせる（#1694）
                            if (currentJob && currentJob.version != null) currentJob.version += 1;
                            Toast.success(t('mailIngestion.msg.draftSaved', '一時保存しました。'));
                        }
                        else Toast.error(res.message);
                    },
                    error: function (xhr) { Toast.error(xhrMessage(xhr, t('mailIngestion.msg.draftSaveFailed', '一時保存に失敗しました。'))); }
                });
            });

            $('#btn-reparse').on('click', function () {
                // 再解析の文言は現行の解析（原本の読み直し）に合わせる（#560、案件取込 #556 と同じ）
                Swal.fire({ title: t('projectIngestion.reparse', '再解析'),
                    text: t('projectIngestion.reparseConfirm', '原本テキストを読み直して再解析します。編集中の内容は上書きされます。'),
                    icon: 'question', showCancelButton: true, confirmButtonText: t('projectIngestion.reparse', '再解析'),
                    cancelButtonText: t('common.cancel', 'キャンセル') })
                    .then(function (result) {
                        if (!result.isConfirmed) return;
                        $.ajax({
                            url: '/api/bp-availability-ingestions/' + JOB_ID + '/reparse',
                            method: 'POST',
                            headers: SES.csrf.header(),
                            success: function (res) {
                                if (res.code === 200) { Toast.success(t('mailIngestion.msg.reparseStarted', '再解析を開始しました。')); setTimeout(() => location.reload(), 3000); }
                                else Toast.error(res.message);
                            }
                        });
                    });
            });

            $('#btn-reject').on('click', function () {
                Swal.fire({ title: t('projectIngestion.reject', '却下'), input: 'text',
                    inputLabel: t('mailIngestion.rejectReason', '却下理由'), showCancelButton: true,
                    confirmButtonText: t('projectIngestion.reject', '却下'), cancelButtonText: t('common.cancel', 'キャンセル'),
                    confirmButtonColor: '#dc3545' })
                    .then(function (result) {
                        if (!result.isConfirmed) return;
                        $.ajax({
                            url: '/api/bp-availability-ingestions/' + JOB_ID + '/reject',
                            method: 'POST',
                            contentType: 'application/json',
                            data: JSON.stringify({ reason: result.value || '' }),
                            headers: SES.csrf.header(),
                            success: function (res) {
                                if (res.code === 200) { Toast.success(t('mailIngestion.msg.rejected', '却下しました。')); setTimeout(() => location.href = '/bp-availability-ingestion', 1500); }
                                else Toast.error(res.message);
                            }
                        });
                    });
            });

            $('#btn-confirm').on('click', function () {
                if (!ensureBpCompanyOptionsLoaded()) return;
                const data = collectReviewData();
                if (!data.initialName) { Toast.error(t('error.bpAvailability.nameRequired', 'イニシャルは必須です。')); return; }
                if (!validateReviewData(data)) return;
                Swal.fire({ title: t('projectIngestion.confirm', '確定'),
                    text: t('bpAvailabilityIngestion.msg.confirmText', '外部要員在庫に登録します。よろしいですか？'), icon: 'info',
                    showCancelButton: true, confirmButtonText: t('projectIngestion.confirm', '確定'),
                    cancelButtonText: t('common.cancel', 'キャンセル') })
                    .then(function (result) {
                        if (!result.isConfirmed) return;
                        $.ajax({
                            url: '/api/bp-availability-ingestions/' + JOB_ID + '/confirm',
                            method: 'POST',
                            contentType: 'application/json',
                            data: JSON.stringify(data),
                            headers: SES.csrf.header(),
                            success: function (res) {
                                if (res.code === 200) {
                                    // 行き先を開けない人は移動させず、今の画面を読み直す（#1508）
                                    if (SES.menu.can('bp-availability')) {
                                        Toast.success(t('bpAvailabilityIngestion.msg.confirmedToList', '確定しました。在庫一覧へ移動します。'));
                                        setTimeout(() => location.href = '/bp-availability/list', 2000);
                                    } else {
                                        Toast.success(t('bpAvailabilityIngestion.msg.confirmedOnly', '確定しました。'));
                                        setTimeout(() => location.reload(), 2000);
                                    }
                                } else {
                                    Toast.error(res.message || t('mailIngestion.msg.confirmFailed', '確定に失敗しました。'));
                                }
                            },
                            // 400（入力エラー）等はサーバーの項目別メッセージを示す（#558）
                            error: function (xhr) { Toast.error(xhrMessage(xhr, t('mailIngestion.msg.confirmFailed', '確定に失敗しました。'))); }
                        });
                    });
            });

        } else {
            loadList(1);
            $('#btn-upload').on('click', function () {
                $('#emlFile').val('');
                new bootstrap.Modal(document.getElementById('uploadModal')).show();
            });
            $('#btn-do-upload').on('click', uploadEml);

            $('#btn-paste').on('click', function () {
                $('#pasteText').val('');
                new bootstrap.Modal(document.getElementById('pasteModal')).show();
            });
            $('#btn-do-paste').on('click', pasteText);

            setInterval(function () {
                if (hasInProgress) {
                    loadList(currentPage);
                }
            }, 3000);
        }
    });

    window.loadList = loadList;
    window.reparseJob = reparseJob;

}());
