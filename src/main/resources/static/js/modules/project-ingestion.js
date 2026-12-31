/**
 * 案件メール取込モジュール
 */
(function () {
    'use strict';

    const IS_REVIEW_PAGE = typeof JOB_ID !== 'undefined' && JOB_ID != null;
    let currentPage = 1;
    let hasInProgress = false;

    function t(key, fallback) {
        return SES.i18n.t(key, fallback);
    }

    // 取込ジョブのステータス（DB値は日本語のまま）を表示言語の文言にする（#557）。
    // 履歴書取込と同じ6状態のため、同じ表示キーを使う。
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

    // サーバーが返した利用者向けメッセージ（ApiResult.message）を優先し、無ければ画面側の文言を出す。
    // 固定文言だけを出すと「ファイルが空です」等の原因が利用者に伝わらない（#554）。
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
            url: '/api/project-ingestions',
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
        const tbody = $('#pi-table-body');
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
            const nameCol = row.sourceType === 'EML' 
                ? `<i class="bi bi-file-earmark-text me-1"></i>${SES.escapeHtml(row.originalFileName || '-')}`
                : `<i class="bi bi-clipboard me-1"></i>${SES.escapeHtml(t('projectIngestion.source.paste', 'テキスト貼付'))}`;
            tbody.append(`
                <tr>
                    <td class="ps-4">${nameCol}</td>
                    <td class="prose-cell"><span class="badge ${badgeClass}">${SES.escapeHtml(statusLabel(row.status))}</span>${errorDetail}</td>
                    <td class="text-nowrap">${row.createdAt ? SES.escapeHtml(String(row.createdAt).replace('T', ' ').substring(0, 16)) : '-'}</td>
                    <td class="text-end pe-4">
<div class="d-inline-flex flex-nowrap justify-content-end align-items-center gap-1">${row.status === '要確認' ? `<a href="/project-ingestion/review/${row.id}" class="btn btn-sm btn-outline-primary text-nowrap">${SES.escapeHtml(t('projectIngestion.review', 'レビュー'))}</a>` : ''}
                        ${row.status === '失敗' ? `<a href="/project-ingestion/review/${row.id}" class="btn btn-sm btn-outline-primary text-nowrap">${SES.escapeHtml(t('mailIngestion.manualEntry', '手入力で登録'))}</a>` : ''}
                        ${row.status === '失敗' ? `<button class="btn btn-sm btn-outline-warning text-nowrap" onclick="reparseJob(${row.id})">${SES.escapeHtml(t('projectIngestion.reparse', '再解析'))}</button>` : ''}
                        ${row.status === '確定済' && row.convertedProjectId && SES.menu.can('project') ? `<a href="/project/detail?id=${row.convertedProjectId}" class="btn btn-sm btn-outline-success text-nowrap">${SES.escapeHtml(t('projectIngestion.action.projectDetail', '案件詳細'))}</a>` : ''}
                    </div>
</td>
                </tr>
            `);
        });
    }

    function renderPagination(pageData, callback) {
        const container = $('#pi-pagination');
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
            url: '/api/project-ingestions/' + id + '/reparse',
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
            url: '/api/project-ingestions/upload',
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
            url: '/api/project-ingestions/paste',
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
    // 顧客候補の読込完了フラグ。読込前・読込失敗のまま一時保存/確定すると
    // 保存済みの顧客選択が customerId:null で黙って上書きされるため、完了まで止める。
    let customerOptionsLoaded = false;

    // 顧客候補を読み込み、レビュー保存済みの選択（customerId）を保持する（#290）。
    // 候補に無い現在値（担当変更等で候補から外れた場合）も選択肢として残し、黙って消さない。
    function loadCustomerOptions(selectedId) {
        customerOptionsLoaded = false;
        $.ajax({
            url: '/api/customers/options',
            success: function (res) {
                const sel = $('#rv-customerId');
                sel.empty();
                const placeholder = document.createElement('option');
                placeholder.value = '';
                placeholder.textContent = t('projectIngestion.field.selectCustomer', '顧客を選択してください');
                sel.append(placeholder);
                let found = false;
                (res.data || []).forEach(function (c) {
                    const opt = document.createElement('option');
                    opt.value = c.id;
                    opt.textContent = c.name;
                    sel.append(opt);
                    if (selectedId != null && String(c.id) === String(selectedId)) found = true;
                });
                if (selectedId != null && selectedId !== '' && !found) {
                    const opt = document.createElement('option');
                    opt.value = selectedId;
                    opt.textContent = SES.i18n.t('projectIngestion.customerIdLabel', [selectedId], '顧客ID: {0}');
                    sel.append(opt);
                }
                if (selectedId != null) sel.val(String(selectedId));
                customerOptionsLoaded = true;
            },
            error: function (err) { if (!err || !err.status) Toast.error(t('projectIngestion.msg.customerFetchFailed', '顧客一覧の取得に失敗しました。')); }
        });
    }

    function loadJob() {
        $.ajax({
            url: '/api/project-ingestions/' + JOB_ID,
            success: function (res) {
                if (res.code !== 200) { Toast.error(res.message); return; }
                currentJob = res.data;
                populateForm(currentJob);
            }
        });
    }

    // 原本の種別は内部値（PASTE / EML）をそのまま出さず、一覧と同じ利用者向け文言にする（#556、BP取込の #299 と同じ）。
    function sourceTypeLabel(sourceType) {
        if (sourceType === 'EML') return SES.i18n.t('projectIngestion.source.eml', 'EMLファイル');
        return SES.i18n.t('projectIngestion.source.paste', 'テキスト貼付');
    }

    function populateForm(job) {
        let parsed = null;
        if (job.parsedJson) {
            try { parsed = JSON.parse(job.parsedJson); } catch (e) {}
        }

        const prj = (parsed && parsed.project) ? parsed.project : {};
        $('#rv-name').val(prj.name || '');
        loadCustomerOptions(prj.customerId != null ? prj.customerId : null);
        $('#rv-minUnitPrice').val(prj.minUnitPrice != null ? prj.minUnitPrice : '');
        $('#rv-maxUnitPrice').val(prj.maxUnitPrice != null ? prj.maxUnitPrice : '');
        $('#rv-location').val(prj.location || '');
        setRemoteType(prj.remoteAllowed);
        $('#rv-startDate').val(prj.startDate || '');
        $('#rv-endDate').val(prj.endDate || '');
        $('#rv-commercialFlow').val(prj.commercialFlow || '');
        $('#rv-headCount').val(prj.headCount != null ? prj.headCount : '');
        $('#rv-endClientName').val(prj.endClientName || '');
        $('#rv-description').val(prj.description || '');
        $('#rv-reviewNote').val(job.reviewNote || '');
        
        $('#rv-rawText').val(job.rawText || '');
        $('#rv-sourceType').text(sourceTypeLabel(job.sourceType));

        const warningTexts = (parsed && parsed.warnings) ? parsed.warnings.slice() : [];
        if (job.status === '失敗') {
            // 解析失敗でも原本を見ながら手入力して確定できる（#1188）
            warningTexts.unshift(t('mailIngestion.failedManualNotice',
                '解析に失敗しました。原本を見ながら手入力して確定できます。再解析もできます。')
                + (job.errorMessage ? '（' + job.errorMessage + '）' : ''));
        }
        if (warningTexts.length > 0) {
            $('#pi-warnings').text(warningTexts.join(' / ')).removeClass('d-none');
        }

        const skills = (parsed && parsed.skills) ? parsed.skills : [];
        renderSkills(skills);
    }

    function renderSkills(skills) {
        const container = $('#rv-skills-container');
        container.empty();
        skills.forEach(function (sk, i) {
            container.append(`
                <div class="d-flex gap-2 mb-2 skill-row">
                    <input type="text" class="form-control bg-dark border-secondary text-light skill-name" value="${SES.escapeHtml(sk.name || '')}" maxlength="100" placeholder="${SES.escapeHtml(t('mailIngestion.skillName', 'スキル名'))}">
                    <button type="button" class="btn btn-sm btn-outline-danger" onclick="$(this).closest('.skill-row').remove()">${SES.escapeHtml(t('common.delete', '削除'))}</button>
                </div>
            `);
        });
    }

    // リモート可否は t_project.remote_type の ENUM から選ぶ（#554）。解析結果は自由文のため、
    // 判別できる表現だけを区分へ寄せ、判別できない値は未選択にして原文をヒントに残す（黙って捨てない）。
    const REMOTE_TYPES = ['フル出社', 'フルリモート', 'ハイブリッド'];
    function normalizeRemoteType(raw) {
        const v = String(raw == null ? '' : raw).trim();
        if (!v) return '';
        if (REMOTE_TYPES.indexOf(v) >= 0) return v;
        if (/不可|常駐|フル出社|完全出社|出社のみ/.test(v)) return 'フル出社';
        if (/一部|ハイブリッド|併用|週\s*[0-9０-９一二三四五]/.test(v)) return 'ハイブリッド';
        if (/フルリモート|完全リモート|フル在宅|完全在宅/.test(v)) return 'フルリモート';
        return null;
    }

    function setRemoteType(raw) {
        const normalized = normalizeRemoteType(raw);
        const hint = $('#rv-remoteHint');
        $('#rv-remoteAllowed').val(normalized || '');
        if (normalized === null) {
            hint.text(SES.i18n.t('projectIngestion.remoteHint.unmatched', [String(raw).trim()],
                '解析結果のリモート可否「{0}」は選択肢に無いため未選択にしました。該当する区分を選んでください。'))
                .removeClass('d-none');
        } else {
            hint.addClass('d-none').text('');
        }
    }

    // 確定前に t_project の列長と同じ上限で検査する（サーバー側 ProjectIngestionServiceImpl と同じ上限、#554）。
    const LENGTH_LIMITS = [
        { selector: '#rv-name', field: 'name', max: 200,
            key: 'error.projectIngestion.validation.nameTooLong', fallback: '案件名は200文字以内で入力してください' },
        { selector: '#rv-location', field: 'location', max: 200,
            key: 'error.projectIngestion.validation.locationTooLong', fallback: '勤務地は200文字以内で入力してください' },
        { selector: '#rv-commercialFlow', field: 'commercialFlow', max: 50,
            key: 'error.projectIngestion.validation.commercialFlowTooLong', fallback: '商流は50文字以内で入力してください' },
        { selector: '#rv-endClientName', field: 'endClientName', max: 200,
            key: 'error.projectIngestion.validation.endClientNameTooLong', fallback: 'エンド顧客名は200文字以内で入力してください' },
        { selector: '#rv-description', field: 'description', max: 10000,
            key: 'error.projectIngestion.validation.descriptionTooLong', fallback: '備考・業務内容は10000文字以内で入力してください' }
    ];

    // 数値欄は 0 や負数も入力どおり送る（parseInt(...) || null では 0 が未入力扱いになり、
    // 募集人数 0 が既定の 1 名で登録されていた #555）。未入力だけを null にする。
    function numberOrNull(selector) {
        const raw = String($(selector).val() == null ? '' : $(selector).val()).trim();
        if (raw === '') return null;
        const n = Number(raw);
        return Number.isFinite(n) ? n : null;
    }

    // 単価・募集人数・期間の検査（案件登録と同じ規則・同じメッセージキー、#555）。
    function rangeError(prj) {
        const priceRules = [
            { selector: '#rv-minUnitPrice', value: prj.minUnitPrice,
                negative: ['error.project.validation.unitPriceMinNegative', '単価下限は0以上で入力してください'],
                digits: ['error.project.validation.unitPriceMinDigits', '単価下限は10桁以内の整数で入力してください'] },
            { selector: '#rv-maxUnitPrice', value: prj.maxUnitPrice,
                negative: ['error.project.validation.unitPriceMaxNegative', '単価上限は0以上で入力してください'],
                digits: ['error.project.validation.unitPriceMaxDigits', '単価上限は10桁以内の整数で入力してください'] }
        ];
        for (let i = 0; i < priceRules.length; i++) {
            const rule = priceRules[i];
            if (rule.value == null) continue;
            if (rule.value < 0) return { selector: rule.selector, message: SES.i18n.t(rule.negative[0], rule.negative[1]) };
            if (!Number.isInteger(rule.value) || rule.value >= 1e10) {
                return { selector: rule.selector, message: SES.i18n.t(rule.digits[0], rule.digits[1]) };
            }
        }
        if (prj.minUnitPrice != null && prj.maxUnitPrice != null && prj.minUnitPrice > prj.maxUnitPrice) {
            return { selector: '#rv-maxUnitPrice', message: SES.i18n.t('error.project.validation.unitPriceRange',
                '単価上限は下限以上の値を指定してください') };
        }
        if (prj.headCount != null && (!Number.isInteger(prj.headCount) || prj.headCount <= 0)) {
            return { selector: '#rv-headCount', message: SES.i18n.t('error.project.validation.requiredCountPositive',
                '募集人数は1名以上で入力してください') };
        }
        if (prj.startDate && prj.endDate && prj.endDate < prj.startDate) {
            return { selector: '#rv-endDate', message: SES.i18n.t('error.project.validation.dateRange',
                '終了予定日は開始日以降を指定してください') };
        }
        return null;
    }

    function clearFieldErrors() {
        $('#rv-name, #rv-customerId, #rv-minUnitPrice, #rv-maxUnitPrice, #rv-location, #rv-remoteAllowed, '
            + '#rv-startDate, #rv-endDate, #rv-commercialFlow, #rv-headCount, #rv-endClientName, #rv-description, '
            + '.skill-name').removeClass('is-invalid');
    }

    // 入力エラーを該当項目に示し、内容をトーストで伝える。エラーが無ければ true。
    function validateReviewData(data) {
        clearFieldErrors();
        let error = null;
        LENGTH_LIMITS.some(function (limit) {
            const value = data.project[limit.field];
            if (value && value.length > limit.max) {
                error = { selector: limit.selector, message: SES.i18n.t(limit.key, limit.fallback) };
                return true;
            }
            return false;
        });
        if (!error) error = rangeError(data.project);
        if (!error) {
            $('.skill-name').each(function () {
                if (!error && $(this).val().trim().length > 100) {
                    error = { element: this, message: SES.i18n.t('error.projectIngestion.validation.skillNameTooLong',
                        'スキル名は100文字以内で入力してください') };
                }
            });
        }
        if (!error) return true;
        const target = error.element ? $(error.element) : $(error.selector);
        target.addClass('is-invalid').trigger('focus');
        Toast.error(SES.errorText(error));
        return false;
    }

    function ensureCustomerOptionsLoaded() {
        if (customerOptionsLoaded) return true;
        Toast.error(t('projectIngestion.msg.customerOptionsLoading', '顧客の候補を読み込み中です。読み込み完了後に保存してください。'));
        return false;
    }

    function collectReviewData() {
        const skills = [];
        $('.skill-row').each(function () {
            const name = $(this).find('.skill-name').val().trim();
            if (name) {
                skills.push({ name: name });
            }
        });
        return {
            project: {
                name: $('#rv-name').val().trim(),
                customerId: parseInt($('#rv-customerId').val()) || null,
                minUnitPrice: numberOrNull('#rv-minUnitPrice'),
                maxUnitPrice: numberOrNull('#rv-maxUnitPrice'),
                location: $('#rv-location').val().trim() || null,
                remoteAllowed: $('#rv-remoteAllowed').val() || null,
                startDate: $('#rv-startDate').val() || null,
                endDate: $('#rv-endDate').val() || null,
                commercialFlow: $('#rv-commercialFlow').val().trim() || null,
                headCount: numberOrNull('#rv-headCount'),
                endClientName: $('#rv-endClientName').val().trim() || null,
                description: $('#rv-description').val().trim() || null
            },
            skills: skills,
            reviewNote: $('#rv-reviewNote').val().trim() || null,
            // 画面を開いた時の version（#1694）。古い画面からの保存・確定は 409。
            version: currentJob && currentJob.version != null ? currentJob.version : null
        };
    }

    /** 確定後の移動。案件の画面を開けない人は移動させず、今の画面を読み直す（#1508）。 */
    function leaveToProject(projectId) {
        if (SES.menu.can('project')) {
            location.href = '/project/detail?id=' + projectId;
        } else {
            location.reload();
        }
    }

    function notifyConfirmed(projectId) {
        Toast.success(SES.menu.can('project')
            ? t('projectIngestion.msg.confirmedToDetail', '確定しました。案件詳細へ移動します。')
            : t('projectIngestion.matching.confirmed', '案件を確定しました。'));
        setTimeout(() => leaveToProject(projectId), 2000);
    }

    function showMatchingModal(projectId) {
        // マッチング候補をAPIで取得し、SweetAlertや別モーダルで表示するか、直接提案画面へ飛ばす
        $.ajax({
            url: '/api/ai/matching/project/' + projectId,
            success: function(res) {
                if(res.code === 200 && res.data && res.data.length > 0) {
                    let html = '<div class="list-group text-start mt-3">';
                    res.data.forEach(m => {
                        html += `<div class="list-group-item bg-dark border-secondary text-light">
                            <div class="fw-bold">${SES.escapeHtml(m.engineerName)} <span class="badge bg-success float-end">${SES.escapeHtml(t('projectIngestion.matching.score', 'スコア'))}: ${m.score != null ? SES.escapeHtml(String(m.score)) : '-'}</span></div>
                            <small class="text-muted">${SES.escapeHtml(m.reason || '')}</small>
                        </div>`;
                    });
                    html += '</div>';
                    
                    Swal.fire({
                        title: t('projectIngestion.matching.title', '案件作成成功'),
                        html: SES.escapeHtml(t('projectIngestion.matching.confirmed', '案件を確定しました。')) + '<br>'
                            + SES.escapeHtml(t('projectIngestion.matching.matchedEngineers', '以下の要員がマッチしています:')) + html,
                        icon: 'success',
                        showConfirmButton: SES.menu.can('proposal'),
                        showCancelButton: true,
                        confirmButtonText: t('projectIngestion.matching.toProposal', '提案作成へ'),
                        cancelButtonText: SES.menu.can('project')
                            ? t('projectIngestion.matching.toProjectDetail', '案件詳細へ') : t('common.close', '閉じる'),
                        width: '600px'
                    }).then((result) => {
                        if (result.isConfirmed) {
                            location.href = '/proposal/kanban'; // 提案作成への導線（既存のカンバン等）
                        } else {
                            leaveToProject(projectId);
                        }
                    });
                } else {
                    notifyConfirmed(projectId);
                }
            },
            error: function() {
                notifyConfirmed(projectId);
            }
        });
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
                        <input type="text" class="form-control bg-dark border-secondary text-light skill-name" maxlength="100" placeholder="${SES.escapeHtml(t('mailIngestion.skillName', 'スキル名'))}">
                        <button type="button" class="btn btn-sm btn-outline-danger" onclick="$(this).closest('.skill-row').remove()">${SES.escapeHtml(t('common.delete', '削除'))}</button>
                    </div>
                `);
            });

            $('#btn-save-review').on('click', function () {
                if (!ensureCustomerOptionsLoaded()) return;
                const data = collectReviewData();
                $.ajax({
                    url: '/api/project-ingestions/' + JOB_ID + '/review',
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
                Swal.fire({ title: t('projectIngestion.reparse', '再解析'), text: SES.i18n.t('projectIngestion.reparseConfirm',
                    '原本テキストを読み直して再解析します。編集中の内容は上書きされます。'), icon: 'question',
                    showCancelButton: true, confirmButtonText: t('projectIngestion.reparse', '再解析'),
                    cancelButtonText: t('common.cancel', 'キャンセル') })
                    .then(function (result) {
                        if (!result.isConfirmed) return;
                        $.ajax({
                            url: '/api/project-ingestions/' + JOB_ID + '/reparse',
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
                            url: '/api/project-ingestions/' + JOB_ID + '/reject',
                            method: 'POST',
                            contentType: 'application/json',
                            data: JSON.stringify({ reason: result.value || '' }),
                            headers: SES.csrf.header(),
                            success: function (res) {
                                if (res.code === 200) { Toast.success(t('mailIngestion.msg.rejected', '却下しました。')); setTimeout(() => location.href = '/project-ingestion', 1500); }
                                else Toast.error(res.message);
                            }
                        });
                    });
            });

            $('#btn-confirm').on('click', function () {
                if (!ensureCustomerOptionsLoaded()) return;
                const data = collectReviewData();
                if (!data.project.name) { Toast.error(t('error.project.nameRequired', '案件名は必須です。')); return; }
                if (!data.project.customerId) { Toast.error(SES.i18n.t('error.project.validation.customerRequired', '顧客を選択してください')); return; }
                if (!validateReviewData(data)) return;
                Swal.fire({ title: t('projectIngestion.confirm', '確定'),
                    text: t('projectIngestion.msg.confirmText', '案件を登録します。よろしいですか？'), icon: 'info',
                    showCancelButton: true, confirmButtonText: t('projectIngestion.confirm', '確定'),
                    cancelButtonText: t('common.cancel', 'キャンセル') })
                    .then(function (result) {
                        if (!result.isConfirmed) return;
                        $.ajax({
                            url: '/api/project-ingestions/' + JOB_ID + '/confirm',
                            method: 'POST',
                            contentType: 'application/json',
                            data: JSON.stringify(data),
                            headers: SES.csrf.header(),
                            success: function (res) {
                                if (res.code === 200) {
                                    showMatchingModal(res.data);
                                } else {
                                    Toast.error(res.message || t('mailIngestion.msg.confirmFailed', '確定に失敗しました。'));
                                }
                            },
                            // 400（入力エラー）等はサーバーの項目別メッセージを示す（#554）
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
