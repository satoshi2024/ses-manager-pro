/**
 * スキルシート取込モジュール
 * 一覧画面 (/resume-ingestion) とレビュー画面 (/resume-ingestion/review/:id) 共用
 */
(function () {
    'use strict';

    const IS_REVIEW_PAGE = typeof JOB_ID !== 'undefined' && JOB_ID != null;

    /** 表示言語の文言（#549）。args を渡すときは {0} 等へ差し込む。辞書に無いときは日本語の既定文言を使う。 */
    function t(key, fallback, args) {
        return args ? SES.i18n.t(key, args, fallback) : SES.i18n.t(key, fallback);
    }

    /** 取込ステータス（DB値は日本語のまま）の表示名。 */
    const STATUS_LABEL_KEYS = {
        '取込待ち': 'resumeIngestion.status.pending',
        '抽出中': 'resumeIngestion.status.parsing',
        '要確認': 'resumeIngestion.status.review',
        '確定済': 'resumeIngestion.status.done',
        '却下': 'resumeIngestion.status.rejected',
        '失敗': 'resumeIngestion.status.failed'
    };

    function statusLabel(status) {
        return Object.prototype.hasOwnProperty.call(STATUS_LABEL_KEYS, status)
            ? t(STATUS_LABEL_KEYS[status], status) : (status || '');
    }
    let currentPage = 1;
    let hasInProgress = false;

    /* ================================================================
     * 一覧画面
     * ================================================================ */
    function loadList(page) {
        currentPage = page || 1;
        const status = $('#filterStatus').val();
        $.ajax({
            url: '/api/resume-ingestions',
            data: { current: currentPage, size: 10, status: status },
            success: function (res) {
                if (res.code !== 200) {
                    Toast.error(res.message || t('resumeIngestion.js.loadFailed', '取得に失敗しました。'));
                    return;
                }
                renderTable(res.data.records);
                renderPagination(res.data, loadList);
            }
        });
    }

    // 「抽出中」の再解析は、サーバ側で抽出中になってから 10 分たったジョブだけを受け付ける。
    // それ未満で押すとステータスエラーになるため、ボタン自体を出さない
    // （updatedAt は一覧 API が返すエンティティの更新時刻）
    function renderTable(rows) {
        const tbody = $('#ri-table-body');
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
            tbody.append(`
                <tr>
                    <td class="ps-4">${SES.escapeHtml(row.originalFileName || '-')}</td>
                    <td class="prose-cell"><span class="badge ${badgeClass}">${SES.escapeHtml(statusLabel(row.status))}</span>${errorDetail}</td>
                    <td class="text-nowrap">${row.createdAt ? SES.escapeHtml(String(row.createdAt).replace('T', ' ').substring(0, 16)) : '-'}</td>
                    <td class="text-end pe-4">
<div class="d-inline-flex flex-nowrap justify-content-end align-items-center gap-1">${row.status === '要確認' ? `<a href="/resume-ingestion/review/${row.id}" class="btn btn-sm btn-outline-primary text-nowrap">${SES.escapeHtml(t('resumeIngestion.js.action.review', 'レビュー'))}</a>` : ''}
                        ${row.status === '失敗' ? `<a href="/resume-ingestion/review/${row.id}" class="btn btn-sm btn-outline-primary text-nowrap">${SES.escapeHtml(t('mailIngestion.manualEntry', '手入力で登録'))}</a>` : ''}
                        ${(row.status === '失敗' || (row.status === '抽出中' && isStaleParsing(row))) ? `<button class="btn btn-sm btn-outline-warning text-nowrap" onclick="reparseJob(${row.id})">${SES.escapeHtml(t('resumeIngestion.reparse', '再解析'))}</button>` : ''}
                        ${row.status === '確定済' && row.convertedEngineerId && SES.menu.can('engineer') ? `<a href="/engineer/detail?id=${encodeURIComponent(row.convertedEngineerId)}" class="btn btn-sm btn-outline-success text-nowrap">${SES.escapeHtml(t('resumeIngestion.js.action.engineerDetail', '要員詳細'))}</a>` : ''}
                    </div>
</td>
                </tr>
            `);
        });
    }

    // 抽出中のまま 10 分以上たっているか（サーバ側の再解析受付条件と同じ）
    function isStaleParsing(row) {
        if (!row.updatedAt) return false;
        const updated = new Date(row.updatedAt).getTime();
        return !Number.isNaN(updated) && Date.now() - updated >= 10 * 60 * 1000;
    }

    function renderPagination(pageData, callback) {
        const container = $('#ri-pagination');
        container.empty();
        const total = pageData.total || 0;
        const size = pageData.size || 10;
        const current = pageData.current || 1;
        const pages = Math.ceil(total / size);
        const totalLabel = SES.escapeHtml(t('common.page.totalCount', '全 {0} 件', [total]));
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
            url: '/api/resume-ingestions/' + id + '/reparse',
            method: 'POST',
            headers: SES.csrf.header(),
            success: function (res) {
                if (res.code === 200) {
                    Toast.success(t('resumeIngestion.js.reparseStarted', '再解析を開始しました。'));
                    loadList(currentPage);
                } else {
                    Toast.error(res.message || t('resumeIngestion.js.failed', '失敗しました。'));
                }
            }
        });
    }

    function uploadFile() {
        const file = document.getElementById('resumeFile').files[0];
        if (!file) { Toast.error(t('resumeIngestion.js.selectFile', 'ファイルを選択してください。')); return; }
        const fd = new FormData();
        fd.append('file', file);
        
        const urlParams = new URLSearchParams(window.location.search);
        const candidateId = urlParams.get('candidateId');
        if (candidateId) {
            fd.append('candidateId', candidateId);
        }

        $('#btn-do-upload').prop('disabled', true).text(t('resumeIngestion.js.uploading', 'アップロード中...'));
        $.ajax({
            url: '/api/resume-ingestions',
            method: 'POST',
            data: fd,
            processData: false,
            contentType: false,
            headers: SES.csrf.header(),
            success: function (res) {
                if (res.code === 200) {
                    bootstrap.Modal.getInstance(document.getElementById('uploadModal')).hide();
                    Toast.success(t('resumeIngestion.js.uploaded', 'アップロードしました。解析中...'));
                    const duplicates = Number(res.data && res.data.duplicateCount) || 0;
                    if (duplicates > 0) {
                        Toast.warning(t('resumeIngestion.js.duplicateFile',
                            '同じ内容のファイルが既に {0} 件取り込まれています。二重に登録していないか確認してください。', [duplicates]));
                    }
                    loadList(1);
                } else {
                    Toast.error(res.message || t('resumeIngestion.js.uploadFailed', 'アップロードに失敗しました。'));
                }
            },
            error: function (xhr) {
                const msg = xhr && xhr.responseJSON && xhr.responseJSON.message;
                Toast.error(msg || t('resumeIngestion.js.uploadFailed', 'アップロードに失敗しました。'));
            },
            complete: function () {
                $('#btn-do-upload').prop('disabled', false).text(t('resumeIngestion.upload', 'アップロード'));
            }
        });
    }

    /* ================================================================
     * レビュー画面
     * ================================================================ */
    let currentJob = null;

    function loadJob() {
        $.ajax({
            url: '/api/resume-ingestions/' + JOB_ID,
            success: function (res) {
                if (res.code !== 200) { Toast.error(res.message); return; }
                currentJob = res.data;
                populateForm(currentJob);
            }
        });
    }

    /* ----------------------------------------------------------------
     * 読み取りの注記（parsedJson の notes）
     *  UNREAD    : 原文はあったが読めなかった。項目は空のまま、原文と場所を見せる
     *  INFERRED  : 推定して入れた。確認するまで確定できない
     *  CORRECTED : 補正して入れた（スキル名など）。確認するまで確定できない
     * ---------------------------------------------------------------- */
    // 項目名の表示（[辞書のkey, 辞書に無いときの既定文言]）。表示は fieldLabel() で表示言語に合わせる（#549）
    const FIELD_LABELS = {
        fullName: ['resumeIngestion.js.field.fullName', '氏名'],
        fullNameKana: ['resumeIngestion.js.field.fullNameKana', 'フリガナ'],
        gender: ['resumeIngestion.js.field.gender', '性別'],
        birthDate: ['resumeIngestion.js.field.birthDate', '生年月日'],
        nationality: ['resumeIngestion.js.field.nationality', '国籍'],
        nearestStation: ['resumeIngestion.js.field.nearestStation', '最寄駅'],
        prefecture: ['resumeIngestion.js.field.prefecture', '都道府県'],
        railwayCompany: ['resumeIngestion.js.field.railwayCompany', '路線'],
        experienceYears: ['resumeIngestion.js.field.experienceYears', '経験年数'],
        japaneseLevel: ['resumeIngestion.js.field.japaneseLevel', '日本語'],
        expectedUnitPrice: ['resumeIngestion.js.field.expectedUnitPrice', '希望単価'],
        availableDate: ['resumeIngestion.js.field.availableDate', '稼働可能日'],
        resumeSummary: ['resumeIngestion.js.field.resumeSummary', '自己PR'],
        name: ['resumeIngestion.js.field.name', 'スキル名'],
        proficiency: ['resumeIngestion.js.field.proficiency', 'レベル'],
        periodFrom: ['resumeIngestion.js.field.periodFrom', '開始'],
        periodTo: ['resumeIngestion.js.field.periodTo', '終了'],
        projectName: ['resumeIngestion.js.field.projectName', 'プロジェクト名'],
        clientIndustry: ['resumeIngestion.js.field.clientIndustry', '業種'],
        role: ['resumeIngestion.js.field.role', '役割'],
        techStack: ['resumeIngestion.js.field.techStack', '技術スタック'],
        teamSize: ['resumeIngestion.js.field.teamSize', '人数'],
        description: ['resumeIngestion.js.field.description', '業務内容'],
        phases: ['skillSheet.phase', '担当工程'],
        os: ['skillSheet.environment.os', '環境 OS'],
        db: ['skillSheet.environment.db', '環境 DB'],
        framework: ['skillSheet.environment.framework', '環境 FW']
    };
    function fieldLabel(field) {
        return Object.prototype.hasOwnProperty.call(FIELD_LABELS, field)
            ? t(FIELD_LABELS[field][0], FIELD_LABELS[field][1]) : field;
    }

    const STATUS_BADGE = {
        UNREAD: ['resumeIngestion.js.note.unread', '未読取', 'bg-secondary'],
        INFERRED: ['resumeIngestion.js.note.inferred', '推定', 'bg-warning text-dark'],
        CORRECTED: ['resumeIngestion.js.note.corrected', '補正', 'bg-info text-dark']
    };
    /** 経験年数。0年は未入力と区別して保存する（#1819）。 */
    function yearsValue(raw) {
        const years = parseInt(raw, 10);
        return Number.isNaN(years) ? null : years;
    }

    const SKILL_INPUTS = { name: '.skill-name', proficiency: '.skill-prof', experienceYears: '.skill-years' };
    const CAREER_INPUTS = {
        periodFrom: '.career-from', periodTo: '.career-to', projectName: '.career-project', clientIndustry: '.career-industry',
        role: '.career-role', teamSize: '.career-team', techStack: '.career-tech', description: '.career-desc',
        phases: '.career-phases', os: '.career-os', db: '.career-db', framework: '.career-framework'
    };

    function needsCheck(note) {
        if (!note || (note.status !== 'INFERRED' && note.status !== 'CORRECTED')) {
            return false;
        }
        return note.requiresConfirmation !== false;
    }

    function isInfoNote(note) {
        return !!(note && (note.status === 'INFERRED' || note.status === 'CORRECTED') && note.requiresConfirmation === false);
    }

    /**
     * 注記 1 件の表示。確認必須の推定・補正は「確認しました」のチェックで確認済みにする（値を書き換えても確認済みになる）。
     * 参考（requiresConfirmation === false）は表示のみとし、確定を止めない。
     * 読めなかった項目は空のまま原文と場所を見せ、文字の欄なら原文をそのまま入れるボタンを付ける。
     */
    function noteElement(note, $input, showLabel) {
        // status / field は解析結果由来の文字列。自前の表にある値だけを引く
        const badgeDef = Object.prototype.hasOwnProperty.call(STATUS_BADGE, note.status) ? STATUS_BADGE[note.status] : null;
        const badge = badgeDef ? [t(badgeDef[0], badgeDef[1]), badgeDef[2]] : [note.status, 'bg-secondary'];
        const infoOnly = isInfoNote(note);
        const $el = $('<div class="ri-note small mt-1 p-2 rounded border"></div>')
            .addClass(needsCheck(note) ? 'border-warning' : 'border-secondary');
        const $head = $('<div></div>');
        if (infoOnly) {
            $head.append($('<span class="badge bg-secondary me-1"></span>').text(t('resumeIngestion.js.note.info', '参考')));
        }
        $head.append($('<span class="badge me-1"></span>').addClass(badge[1]).text(badge[0]));
        if (showLabel) {
            const label = fieldLabel(note.field);
            $head.append($('<span class="fw-bold me-1"></span>').text(label));
        }
        $head.append($('<span class="text-light"></span>').text(note.message || ''));
        $el.append($head);
        if (note.raw || note.source) {
            const $raw = $('<div class="text-muted"></div>');
            if (note.raw) {
                $raw.append(document.createTextNode(t('resumeIngestion.js.note.rawOpen', '原文「')))
                    .append($('<span class="text-light"></span>').text(note.raw))
                    .append(document.createTextNode(t('resumeIngestion.js.note.rawClose', '」')));
            }
            if (note.source) {
                $raw.append(document.createTextNode(t('resumeIngestion.js.note.source', '（{0}）', [note.source])));
            }
            $el.append($raw);
        }
        if (needsCheck(note)) {
            const id = 'ri-chk-' + Math.random().toString(36).slice(2);
            const $chk = $('<input type="checkbox" class="form-check-input ri-note-check">').attr('id', id)
                .prop('checked', note.confirmed === true);
            const $wrap = $('<div class="form-check mt-1 mb-0"></div>').append($chk)
                .append($('<label class="form-check-label"></label>').attr('for', id).text(t('resumeIngestion.js.note.checked', '確認しました')));
            $el.append($wrap);
            $chk.on('change', function () {
                note.confirmed = this.checked;
                markInput($input, note);
                refreshCheckSummary();
            });
            if ($input && $input.length) {
                // 値を書き換えたら、確認者が見たものとして確認済みにする
                $input.on('input.rinote change.rinote', function () {
                    if (!note.confirmed) {
                        note.confirmed = true;
                        $chk.prop('checked', true);
                        markInput($input, note);
                        refreshCheckSummary();
                    }
                });
            }
            markInput($input, note);
        } else if (note.status === 'UNREAD' && note.raw && $input && $input.is('input[type=text], textarea')) {
            const $use = $('<button type="button" class="btn btn-sm btn-outline-secondary mt-1"></button>')
                .text(t('resumeIngestion.js.note.useRaw', '原文を入れる'));
            $use.on('click', function () {
                $input.val(note.raw);
                // 合成イベントは未保存判定（isTrusted）に見えないため、利用者の確定として明示する。
                if (window.SES && SES.unsavedGuard) SES.unsavedGuard.markTouched($input[0]);
                $input.trigger('change');
            });
            $el.append($use);
        }
        return $el;
    }

    function markInput($input, note) {
        if ($input && $input.length) {
            $input.toggleClass('border-warning', needsCheck(note) && !note.confirmed);
        }
    }

    function updateFilterButton($btn, rowSelector) {
        const hasUnchecked = $(rowSelector).filter(function () {
            return $(this).find('.ri-note-check:not(:checked)').length > 0;
        }).length > 0;
        const onlyCheck = !!$btn.data('onlyCheck');
        if (hasUnchecked || onlyCheck) {
            $btn.removeClass('d-none');
        } else {
            $btn.addClass('d-none').removeClass('active').data('onlyCheck', false).text(t('resumeIngestion.js.filter.onlyCheck', '要確認のみ'));
            $(rowSelector).removeClass('d-none');
        }
    }

    function resetFilter($btn, rowSelector) {
        if ($btn.data('onlyCheck')) {
            $btn.removeClass('active').data('onlyCheck', false).text(t('resumeIngestion.js.filter.onlyCheck', '要確認のみ'));
            $(rowSelector).removeClass('d-none');
        }
    }

    function updateCountsAndFilter() {
        const skillCount = $('.skill-row').length;
        const careerCount = $('.career-row').length;
        $('#rv-skills-count').text(skillCount);
        $('#rv-careers-count').text(careerCount);

        // スキル件数が多いとき（10件超）だけ内側スクロールを有効にし、通常時はページ全体スクロールに任せる
        const $skillsContainer = $('#rv-skills-container');
        if (skillCount > 10) {
            $skillsContainer.css({ maxHeight: '55vh', overflowY: 'auto' });
        } else {
            $skillsContainer.css({ maxHeight: '', overflowY: '' });
        }

        updateFilterButton($('#btn-filter-skills-check'), '.skill-row');
        updateFilterButton($('#btn-filter-careers-check'), '.career-row');
    }

    /** 必須項目の不足・未確認の注記・参考注記の件数を上に出し、確定ボタンの状態をそろえる。 */
    function refreshCheckSummary() {
        updateCountsAndFilter();
        const missingFullName = !($('#rv-fullName').val() || '').trim();
        const missingEmploymentType = !$('#rv-employmentType').val();

        let open = 0;
        let unread = 0;
        let infoCount = 0;
        $('[data-ri-notes]').each(function () {
            ($(this).data('riNotes') || []).forEach(function (n) {
                if (needsCheck(n) && !n.confirmed) open++;
                if (n.status === 'UNREAD') unread++;
                if (isInfoNote(n)) infoCount++;
            });
        });

        const hasBlockers = missingFullName || missingEmploymentType || open > 0;
        $('#btn-confirm').prop('disabled', hasBlockers);
        const $hint = $('#ri-confirm-hint');
        if (hasBlockers) {
            const reasons = [];
            if (missingFullName) reasons.push(t('resumeIngestion.js.hint.enterName', '氏名を入力'));
            if (missingEmploymentType) reasons.push(t('resumeIngestion.js.hint.selectEmploymentType', '雇用形態を選択'));
            if (open > 0) reasons.push(t('resumeIngestion.js.hint.checkNotes', '要確認 {0} 件を確認', [open]));
            $hint.text(t('resumeIngestion.js.hint.toConfirm', '確定するには: {0}',
                [reasons.join(t('resumeIngestion.js.hint.separator', '・'))])).removeClass('d-none');
        } else {
            $hint.addClass('d-none').empty();
        }

        const $box = $('#ri-check-summary');
        if (!hasBlockers && unread === 0 && infoCount === 0) {
            $box.addClass('d-none').empty();
            return;
        }

        $box.empty()
            .removeClass('alert-info alert-warning d-none')
            .addClass(hasBlockers ? 'alert-warning' : 'alert-info');

        if (hasBlockers) {
            const $title = $('<div class="fw-bold mb-1"></div>').text(t('resumeIngestion.js.summary.title', '確定の前に必要なこと'));
            const $ul = $('<ul class="mb-1 ps-3"></ul>');
            if (missingFullName) {
                const $a = $('<a href="#" class="alert-link"></a>')
                    .text(t('resumeIngestion.js.summary.missingName', '氏名が未入力です（入力欄へ移動）')).on('click', function (e) {
                    e.preventDefault();
                    $('#rv-fullName').trigger('focus')[0].scrollIntoView({ behavior: 'smooth', block: 'center' });
                });
                $ul.append($('<li></li>').append($a));
            }
            if (missingEmploymentType) {
                const $a = $('<a href="#" class="alert-link"></a>')
                    .text(t('resumeIngestion.js.summary.missingEmploymentType', '雇用形態が未選択です（選択欄へ移動）')).on('click', function (e) {
                    e.preventDefault();
                    $('#rv-employmentType').trigger('focus')[0].scrollIntoView({ behavior: 'smooth', block: 'center' });
                });
                $ul.append($('<li></li>').append($a));
            }
            if (open > 0) {
                const $a = $('<a href="#" class="alert-link"></a>')
                    .text(t('resumeIngestion.js.summary.openNotes', '確認が必要な推定・補正が {0} 件あります（先頭へ移動）', [open]))
                    .on('click', function (e) {
                        e.preventDefault();
                        const $first = $('.ri-note-check').filter(function () { return !this.checked; }).first();
                        if ($first.length) {
                            $first.closest('.ri-note')[0].scrollIntoView({ behavior: 'smooth', block: 'center' });
                        }
                    });
                $ul.append($('<li></li>').append($a));
            }
            $box.append($title).append($ul);
        }
        if (unread > 0) {
            $box.append($('<div class="small"></div>').text(t('resumeIngestion.js.summary.unread', '読み取れずに空欄にした項目が {0} 件あります。原文を見て入力してください。', [unread])));
        }
        if (infoCount > 0) {
            $box.append($('<div class="small"></div>').text(t('resumeIngestion.js.summary.info', '参考（自動推定・表記寄せ）が {0} 件あります（確認チェック不要）。', [infoCount])));
        }
    }

    function notesOf(part) {
        return Array.isArray(part && part.notes) ? part.notes.map(function (n) { return Object.assign({}, n); }) : [];
    }

    /** 基本情報の注記を各入力欄の下に出す。 */
    function renderEngineerNotes(eng) {
        const notes = notesOf(eng);
        const $holder = $('#rv-fullName').closest('.card-body');
        $holder.find('.ri-note').remove();
        $holder.attr('data-ri-notes', '').data('riNotes', notes);
        notes.forEach(function (note) {
            // note.field は解析結果由来の文字列。セレクタに組み込むと不正な値で例外になり
            // 描画が途中で止まるため、ID としてそのまま引く（見つからなければ null）
            const el = note.field ? document.getElementById('rv-' + note.field) : null;
            const $input = el ? $(el) : $();
            const $target = $input.length ? $input : $('#rv-fullName');
            $target.after(noteElement(note, $input.length ? $input : null, !$input.length));
        });
    }

    function attachRowNotes($row, notes, inputs, compactInfo) {
        $row.attr('data-ri-notes', '').data('riNotes', notes);
        const $box = $row.find('.ri-notes');
        const infoNotes = [];
        notes.forEach(function (note) {
            // 自前の表にある項目名だけを引く（'constructor' 等の値で表の外を引かない）
            const selector = Object.prototype.hasOwnProperty.call(inputs, note.field) ? inputs[note.field] : null;
            const $input = selector ? $row.find(selector) : null;
            if (compactInfo && isInfoNote(note)) {
                infoNotes.push({ note: note, $input: $input });
            } else {
                $box.append(noteElement(note, $input, true));
            }
        });
        if (infoNotes.length > 0) {
            const $details = $('<details class="mt-1"><summary class="small text-muted" style="cursor:pointer;"></summary></details>');
            $details.children('summary').text(t('resumeIngestion.js.note.infoSummary', '参考注記 ({0}件)', [infoNotes.length]));
            infoNotes.forEach(function (item) {
                $details.append(noteElement(item.note, item.$input, true));
            });
            $box.append($details);
        }
    }

    function collectNotes($el) {
        const notes = $el.data('riNotes');
        return Array.isArray(notes) && notes.length ? notes : null;
    }

    function isEmptyParse(parsed) {
        const eng = (parsed && parsed.engineer) || {};
        const hasValue = Object.keys(eng).some(function (key) {
            const v = eng[key];
            return (typeof v === 'string' && v.trim() !== '') || typeof v === 'number';
        });
        return !hasValue && !((parsed && parsed.skills) || []).length && !((parsed && parsed.careers) || []).length;
    }

    function populateForm(job) {
        let parsed = null;
        if (job.parsedJson) {
            try { parsed = JSON.parse(job.parsedJson); } catch (e) {}
        }

        const eng = (parsed && parsed.engineer) ? parsed.engineer : {};
        $('#rv-fullName').val(eng.fullName || '');
        $('#rv-fullNameKana').val(eng.fullNameKana || '');
        $('#rv-gender').val(eng.gender || '');
        $('#rv-japaneseLevel').val(eng.japaneseLevel || '');
        // 雇用形態はスキルシートに無い。既定値を入れず、確認者が選ぶ
        $('#rv-employmentType').val(eng.employmentType || '');
        $('#rv-experienceYears').val(eng.experienceYears ?? '');
        $('#rv-expectedUnitPrice').val(eng.expectedUnitPrice || '');
        $('#rv-resumeSummary').val(eng.resumeSummary || '');
        $('#rv-birthDate').val(eng.birthDate || '');
        $('#rv-nationality').val(eng.nationality || '');
        $('#rv-nearestStation').val(eng.nearestStation || '');
        $('#rv-prefecture').val(eng.prefecture || '');
        $('#rv-railwayCompany').val(eng.railwayCompany || '');
        $('#rv-availableDate').val(eng.availableDate || '');
        $('#rv-reviewNote').val(job.reviewNote || '');

        // 原本テキスト（解析失敗時の手入力でも参照できるようにする、#1188）
        $('#rv-rawText').val(job.extractedText || '');
        $('#rv-rawText').toggleClass('d-none', !job.extractedText);
        if (job.storedFileName) {
            $('#rv-originalFile').attr('href', '/api/files/' + encodeURIComponent(job.storedFileName))
                .text(job.originalFileName || job.storedFileName).removeClass('d-none');
        }
        $('#ri-rawText-wrap').toggleClass('d-none', !job.extractedText && !job.storedFileName);

        // ウォーニング表示
        const warningTexts = (parsed && parsed.warnings) ? parsed.warnings.slice() : [];
        if (job.status === '失敗') {
            warningTexts.unshift(t('mailIngestion.failedManualNotice',
                '解析に失敗しました。原本を見ながら手入力して確定できます。再解析もできます。')
                + (job.errorMessage ? '（' + job.errorMessage + '）' : ''));
        }
        // 失敗にならなくても1項目も読み取れていないことがある。確認済みの空欄と見分けられるように知らせる（#1833）
        if (job.status !== '失敗' && isEmptyParse(parsed)) {
            warningTexts.unshift(t('resumeIngestion.js.emptyParse',
                '解析結果が空です（1項目も読み取れませんでした）。原本を見ながら入力するか、再解析してください。'));
        }
        if (warningTexts.length > 0) {
            const list = $('<ul class="mb-0 ps-3"></ul>');
            warningTexts.forEach(function (w) { list.append($('<li></li>').text(w)); });
            $('#ri-warnings').empty().append(list).removeClass('d-none');
        }

        renderEngineerNotes(eng);

        // スキルリスト
        const skills = (parsed && parsed.skills) ? parsed.skills : [];
        renderSkills(skills);

        // 経歴リスト
        const careers = (parsed && parsed.careers) ? parsed.careers : [];
        renderCareers(careers);
        refreshCheckSummary();
    }

    function buildSkillRow(sk, index) {
        const s = sk || {};
        const $row = $(`
            <div class="mb-2 pb-2 border-bottom border-dark skill-row" data-index="${index != null ? index : ''}">
                <div class="d-flex gap-2 align-items-center">
                    <input type="text" class="form-control form-control-sm bg-dark border-secondary text-light skill-name" maxlength="100" value="${SES.escapeHtml(s.name || '')}" placeholder="${SES.escapeHtml(fieldLabel('name'))}">
                    <select class="form-select form-select-sm bg-dark border-secondary text-light skill-prof" style="max-width:110px;">
                        <option value="">${SES.escapeHtml(fieldLabel('proficiency'))}</option>
                        <option value="初級"${s.proficiency === '初級' ? ' selected' : ''}>${SES.escapeHtml(t('enum.proficiency.beginner', '初級'))}</option>
                        <option value="中級"${s.proficiency === '中級' ? ' selected' : ''}>${SES.escapeHtml(t('enum.proficiency.intermediate', '中級'))}</option>
                        <option value="上級"${s.proficiency === '上級' ? ' selected' : ''}>${SES.escapeHtml(t('enum.proficiency.advanced', '上級'))}</option>
                    </select>
                    <input type="number" class="form-control form-control-sm bg-dark border-secondary text-light skill-years" value="${s.experienceYears ?? ''}" min="0" style="max-width:80px;" placeholder="${SES.escapeHtml(t('resumeIngestion.js.skill.years', '年数'))}">
                    <button type="button" class="btn btn-sm btn-outline-danger text-nowrap" onclick="$(this).closest('.skill-row').remove(); window.riRefreshCheckSummary && window.riRefreshCheckSummary();">${SES.escapeHtml(t('resumeIngestion.js.skill.delete', '削除'))}</button>
                </div>
                <div class="ri-notes"></div>
            </div>
        `);
        attachRowNotes($row, notesOf(s), SKILL_INPUTS, true);
        return $row;
    }

    function renderSkills(skills) {
        const container = $('#rv-skills-container');
        container.empty();
        skills.forEach(function (sk, i) {
            container.append(buildSkillRow(sk, i));
        });
    }

    function buildCareerRow(c) {
        const career = c || {};
        const $row = $(`
            <div class="card bg-dark border-secondary mb-3 career-row">
                <div class="card-body p-3">
                    <div class="ri-notes mb-2"></div>
                    <div class="row g-2 mb-2">
                        <div class="col-6"><label class="small text-muted">${SES.escapeHtml(fieldLabel('periodFrom'))}</label><input type="date" class="form-control form-control-sm bg-dark border-secondary text-light career-from" value="${career.periodFrom || ''}"></div>
                        <div class="col-6"><label class="small text-muted">${SES.escapeHtml(fieldLabel('periodTo'))}</label><input type="date" class="form-control form-control-sm bg-dark border-secondary text-light career-to" value="${career.periodTo || ''}"></div>
                    </div>
                    <div class="mb-2"><label class="small text-muted">${SES.escapeHtml(fieldLabel('projectName'))}</label><input type="text" class="form-control form-control-sm bg-dark border-secondary text-light career-project" maxlength="200" value="${SES.escapeHtml(career.projectName || '')}"></div>
                    <div class="row g-2 mb-2">
                        <div class="col-5"><label class="small text-muted">${SES.escapeHtml(fieldLabel('clientIndustry'))}</label><input type="text" class="form-control form-control-sm bg-dark border-secondary text-light career-industry" maxlength="100" value="${SES.escapeHtml(career.clientIndustry || '')}"></div>
                        <div class="col-4"><label class="small text-muted">${SES.escapeHtml(fieldLabel('role'))}</label><input type="text" class="form-control form-control-sm bg-dark border-secondary text-light career-role" maxlength="100" value="${SES.escapeHtml(career.role || '')}"></div>
                        <div class="col-3"><label class="small text-muted">${SES.escapeHtml(fieldLabel('teamSize'))}</label><input type="number" min="1" class="form-control form-control-sm bg-dark border-secondary text-light career-team" value="${career.teamSize || ''}"></div>
                    </div>
                    <div class="mb-2"><label class="small text-muted">${SES.escapeHtml(fieldLabel('techStack'))}</label><input type="text" class="form-control form-control-sm bg-dark border-secondary text-light career-tech" maxlength="500" value="${SES.escapeHtml(career.techStack || '')}"></div>
                    <div class="mb-2"><label class="small text-muted">${SES.escapeHtml(fieldLabel('description'))}</label><textarea class="form-control form-control-sm bg-dark border-secondary text-light career-desc" rows="2">${SES.escapeHtml(career.description || '')}</textarea></div>
                    <div class="row g-2 mb-2">
                        <div class="col-6"><label class="small text-muted">${SES.escapeHtml(fieldLabel('phases'))}</label><input type="text" class="form-control form-control-sm bg-dark border-secondary text-light career-phases" maxlength="200" value="${SES.escapeHtml(career.phases || '')}" placeholder="REQUIREMENT,BASIC_DESIGN,DETAIL_DESIGN,DEVELOPMENT,TEST,OPERATION"></div>
                        <div class="col-2"><label class="small text-muted">${SES.escapeHtml(fieldLabel('os'))}</label><input type="text" class="form-control form-control-sm bg-dark border-secondary text-light career-os" maxlength="200" value="${SES.escapeHtml(career.os || '')}"></div>
                        <div class="col-2"><label class="small text-muted">${SES.escapeHtml(fieldLabel('db'))}</label><input type="text" class="form-control form-control-sm bg-dark border-secondary text-light career-db" maxlength="200" value="${SES.escapeHtml(career.db || '')}"></div>
                        <div class="col-2"><label class="small text-muted">${SES.escapeHtml(fieldLabel('framework'))}</label><input type="text" class="form-control form-control-sm bg-dark border-secondary text-light career-framework" maxlength="200" value="${SES.escapeHtml(career.framework || '')}"></div>
                    </div>
                    <button type="button" class="btn btn-sm btn-outline-danger" onclick="$(this).closest('.career-row').remove(); window.riRefreshCheckSummary && window.riRefreshCheckSummary();">${SES.escapeHtml(t('resumeIngestion.js.career.delete', '経歴削除'))}</button>
                </div>
            </div>
        `);
        attachRowNotes($row, notesOf(career), CAREER_INPUTS, true);
        return $row;
    }

    function renderCareers(careers) {
        const container = $('#rv-careers-container');
        container.empty();
        careers.forEach(function (c) {
            container.append(buildCareerRow(c));
        });
    }

    function collectReviewData() {
        const skills = [];
        $('.skill-row').each(function () {
            const name = $(this).find('.skill-name').val().trim();
            if (name) {
                skills.push({
                    name: name,
                    proficiency: $(this).find('.skill-prof').val() || null,
                    experienceYears: yearsValue($(this).find('.skill-years').val()),
                    notes: collectNotes($(this))
                });
            }
        });
        const careers = [];
        $('.career-row').each(function () {
            careers.push({
                periodFrom: $(this).find('.career-from').val() || null,
                periodTo: $(this).find('.career-to').val() || null,
                projectName: $(this).find('.career-project').val().trim() || null,
                clientIndustry: ($(this).find('.career-industry').val() || '').trim() || null,
                role: $(this).find('.career-role').val().trim() || null,
                teamSize: parseInt($(this).find('.career-team').val()) || null,
                techStack: $(this).find('.career-tech').val().trim() || null,
                description: $(this).find('.career-desc').val().trim() || null,
                phases: $(this).find('.career-phases').val().trim() || null,
                os: $(this).find('.career-os').val().trim() || null,
                db: $(this).find('.career-db').val().trim() || null,
                framework: $(this).find('.career-framework').val().trim() || null,
                notes: collectNotes($(this))
            });
        });
        return {
            engineer: {
                fullName: $('#rv-fullName').val().trim(),
                fullNameKana: $('#rv-fullNameKana').val().trim() || null,
                gender: $('#rv-gender').val() || null,
                japaneseLevel: $('#rv-japaneseLevel').val() || null,
                employmentType: $('#rv-employmentType').val() || null,
                experienceYears: yearsValue($('#rv-experienceYears').val()),
                expectedUnitPrice: parseFloat($('#rv-expectedUnitPrice').val()) || null,
                resumeSummary: $('#rv-resumeSummary').val().trim() || null,
                birthDate: $('#rv-birthDate').val() || null,
                nationality: ($('#rv-nationality').val() || '').trim() || null,
                nearestStation: ($('#rv-nearestStation').val() || '').trim() || null,
                prefecture: ($('#rv-prefecture').val() || '').trim() || null,
                railwayCompany: ($('#rv-railwayCompany').val() || '').trim() || null,
                availableDate: $('#rv-availableDate').val() || null,
                notes: collectNotes($('#rv-fullName').closest('.card-body'))
            },
            skills: skills,
            careers: careers,
            reviewNote: $('#rv-reviewNote').val().trim() || null,
            // 画面を開いた時の version（#1694）。古い画面からの保存・確定は 409。
            version: currentJob && currentJob.version != null ? currentJob.version : null
        };
    }

    /* ================================================================
     * 初期化
     * ================================================================ */
    window.riRefreshCheckSummary = refreshCheckSummary;

    $(function () {
        if (IS_REVIEW_PAGE) {
            $('#rv-fullName').on('input', function () {
                if ($(this).val().trim()) {
                    $(this).removeClass('border-danger');
                }
                refreshCheckSummary();
            });
            $('#rv-employmentType').on('change', function () {
                if ($(this).val()) {
                    $(this).removeClass('border-danger');
                }
                refreshCheckSummary();
            });
            function bindFilterToggle($btn, rowSelector) {
                $btn.on('click', function () {
                    const onlyCheck = !$(this).data('onlyCheck');
                    $(this).data('onlyCheck', onlyCheck).toggleClass('active', onlyCheck)
                        .text(onlyCheck ? t('resumeIngestion.js.filter.showAll', 'すべて表示')
                            : t('resumeIngestion.js.filter.onlyCheck', '要確認のみ'));
                    $(rowSelector).each(function () {
                        const hasUnchecked = $(this).find('.ri-note-check:not(:checked)').length > 0;
                        $(this).toggleClass('d-none', onlyCheck && !hasUnchecked);
                    });
                });
            }
            bindFilterToggle($('#btn-filter-skills-check'), '.skill-row');
            bindFilterToggle($('#btn-filter-careers-check'), '.career-row');
            // レビュー画面の初期化
            loadJob();

            $('#btn-add-skill').on('click', function () {
                resetFilter($('#btn-filter-skills-check'), '.skill-row');
                const count = $('.skill-row').length;
                $('#rv-skills-container').append(buildSkillRow({}, count));
                refreshCheckSummary();
            });

            $('#btn-add-career').on('click', function () {
                resetFilter($('#btn-filter-careers-check'), '.career-row');
                $('#rv-careers-container').append(buildCareerRow({}));
                refreshCheckSummary();
            });

            $('#btn-save-review').on('click', function () {
                const data = collectReviewData();
                $.ajax({
                    url: '/api/resume-ingestions/' + JOB_ID + '/review',
                    method: 'PUT',
                    contentType: 'application/json',
                    data: JSON.stringify(data),
                    headers: SES.csrf.header(),
                    success: function (res) {
                        if (res.code === 200) {
                            // 一時保存でサーバの version が 1 進むため、続けて確定できるよう合わせる（#1694）
                            if (currentJob && currentJob.version != null) currentJob.version += 1;
                            Toast.success(t('resumeIngestion.js.saved', '中間保存しました。'));
                        }
                        else Toast.error(res.message);
                    },
                    error: function (xhr) {
                        const msg = xhr && xhr.responseJSON && xhr.responseJSON.message;
                        Toast.error(msg || t('resumeIngestion.js.saveFailed', '中間保存に失敗しました。'));
                    }
                });
            });

            $('#btn-reparse').on('click', function () {
                const confirmText = $(this).data('confirmText')
                    || t('resumeIngestion.reparseConfirm', 'スキルシートを読み直して再解析します。編集中の内容は上書きされます。');
                Swal.fire({ title: t('resumeIngestion.reparse', '再解析'), text: confirmText, icon: 'question',
                    showCancelButton: true, confirmButtonText: t('resumeIngestion.reparse', '再解析'),
                    cancelButtonText: t('common.btn.cancel', 'キャンセル') })
                    .then(function (result) {
                        if (!result.isConfirmed) return;
                        $.ajax({
                            url: '/api/resume-ingestions/' + JOB_ID + '/reparse',
                            method: 'POST',
                            headers: SES.csrf.header(),
                            success: function (res) {
                                if (res.code === 200) { Toast.success(t('resumeIngestion.js.reparseStarted', '再解析を開始しました。')); setTimeout(() => location.reload(), 3000); }
                                else Toast.error(res.message);
                            }
                        });
                    });
            });

            $('#btn-reject').on('click', function () {
                Swal.fire({ title: t('resumeIngestion.reject', '却下'), input: 'text',
                    inputLabel: t('resumeIngestion.js.rejectReason', '却下理由'), showCancelButton: true,
                    confirmButtonText: t('resumeIngestion.reject', '却下'), cancelButtonText: t('common.btn.cancel', 'キャンセル'),
                    confirmButtonColor: '#dc3545' })
                    .then(function (result) {
                        if (!result.isConfirmed) return;
                        $.ajax({
                            url: '/api/resume-ingestions/' + JOB_ID + '/reject',
                            method: 'POST',
                            contentType: 'application/json',
                            data: JSON.stringify({ reason: result.value || '' }),
                            headers: SES.csrf.header(),
                            success: function (res) {
                                if (res.code === 200) { Toast.success(t('resumeIngestion.js.rejected', '却下しました。')); setTimeout(() => location.href = '/resume-ingestion', 1500); }
                                else Toast.error(res.message);
                            }
                        });
                    });
            });

            $('#btn-confirm').on('click', function () {
                const data = collectReviewData();
                let firstInvalid = null;
                if (!data.engineer.fullName) {
                    $('#rv-fullName').addClass('border-danger');
                    firstInvalid = $('#rv-fullName');
                }
                if (!data.engineer.employmentType) {
                    $('#rv-employmentType').addClass('border-danger');
                    if (!firstInvalid) firstInvalid = $('#rv-employmentType');
                }
                if (!data.engineer.fullName) {
                    Toast.error(t('resumeIngestion.js.nameRequired', '氏名は必須です。'));
                    firstInvalid.trigger('focus');
                    return;
                }
                if (!data.engineer.employmentType) {
                    Toast.error(t('resumeIngestion.js.employmentTypeRequired', '雇用形態を選んでください。'));
                    firstInvalid.trigger('focus');
                    return;
                }
                // 経験年数・希望単価の min="0" と人数の min="1" 等を確定前に確かめる（#547・#511）
                const $badNumber = $('#rv-experienceYears, #rv-expectedUnitPrice, .skill-years, .career-team').filter(function () {
                    return this.validity && !this.validity.valid;
                });
                if ($badNumber.length > 0) {
                    $badNumber.addClass('border-danger').one('input', function () { $(this).removeClass('border-danger'); });
                    Toast.error(t('resumeIngestion.js.numberInvalid', '経験年数・希望単価は0以上、人数は1以上の整数で入力してください。'));
                    $badNumber.first()[0].reportValidity();
                    return;
                }
                const $open = $('.ri-note-check').filter(function () { return !this.checked; });
                if ($open.length > 0) {
                    Toast.error(t('resumeIngestion.js.openNotes', '推定・補正した値のうち、まだ確認していないものが {0} 件あります。', [$open.length]));
                    $open.first().closest('.ri-note')[0].scrollIntoView({ behavior: 'smooth', block: 'center' });
                    return;
                }
                Swal.fire({ title: t('resumeIngestion.js.confirmTitle', '確定'),
                    text: t('resumeIngestion.js.confirmText', '要員・スキル・経歴を登録します。よろしいですか？'), icon: 'info',
                    showCancelButton: true, confirmButtonText: t('resumeIngestion.js.confirmTitle', '確定'),
                    cancelButtonText: t('common.btn.cancel', 'キャンセル') })
                    .then(function (result) {
                        if (!result.isConfirmed) return;
                        $.ajax({
                            url: '/api/resume-ingestions/' + JOB_ID + '/confirm',
                            method: 'POST',
                            contentType: 'application/json',
                            data: JSON.stringify(data),
                            headers: SES.csrf.header(),
                            success: function (res) {
                                if (res.code === 200) {
                                    // 行き先を開けない人は移動させず、今の画面を読み直す（#1508）
                                    if (SES.menu.can('engineer')) {
                                        Toast.success(t('resumeIngestion.js.confirmed', '確定しました。要員画面へ移動します。'));
                                        setTimeout(() => location.href = '/engineer/detail?id=' + encodeURIComponent(res.data), 2000);
                                    } else {
                                        Toast.success(t('resumeIngestion.js.confirmedOnly', '確定しました。'));
                                        setTimeout(() => location.reload(), 2000);
                                    }
                                } else {
                                    Toast.error(res.message || t('resumeIngestion.js.confirmFailed', '確定に失敗しました。'));
                                }
                            },
                            error: function (xhr) {
                                // 入力エラー（400）等は項目が分かるサーバの文言をそのまま案内する（#546）
                                const msg = xhr && xhr.responseJSON && xhr.responseJSON.message;
                                Toast.error(msg || t('resumeIngestion.js.confirmFailed', '確定に失敗しました。'));
                            }
                        });
                    });
            });

        } else {
            // 一覧画面の初期化
            loadList(1);
            $('#btn-upload').on('click', function () {
                $('#resumeFile').val('');
                new bootstrap.Modal(document.getElementById('uploadModal')).show();
            });
            $('#btn-do-upload').on('click', uploadFile);

            // 3秒ごとに一覧を自動更新（取込待ち・抽出中ステータスのリアルタイム更新）
            setInterval(function () {
                if (hasInProgress) {
                    loadList(currentPage);
                }
            }, 3000);
        }
    });

    // インスタンス共有のためグローバルに公開
    window.loadList = loadList;
    window.reparseJob = reparseJob;

}());
