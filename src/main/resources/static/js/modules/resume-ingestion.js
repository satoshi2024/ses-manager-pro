/**
 * スキルシート取込モジュール
 * 一覧画面 (/resume-ingestion) とレビュー画面 (/resume-ingestion/review/:id) 共用
 */
(function () {
    'use strict';

    const IS_REVIEW_PAGE = typeof JOB_ID !== 'undefined' && JOB_ID != null;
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
                    Toast.error(res.message || '取得に失敗しました。');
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
            tbody.append(`<tr><td colspan="4" class="text-center text-muted py-4">データがありません。</td></tr>`);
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
                    <td><span class="badge ${badgeClass}">${SES.escapeHtml(row.status)}</span>${errorDetail}</td>
                    <td class="text-nowrap">${row.createdAt ? SES.escapeHtml(String(row.createdAt).replace('T', ' ').substring(0, 16)) : '-'}</td>
                    <td class="text-end pe-4">
<div class="d-inline-flex flex-nowrap justify-content-end align-items-center gap-1">${row.status === '要確認' ? `<a href="/resume-ingestion/review/${row.id}" class="btn btn-sm btn-outline-primary text-nowrap">レビュー</a>` : ''}
                        ${(row.status === '失敗' || (row.status === '抽出中' && isStaleParsing(row))) ? `<button class="btn btn-sm btn-outline-warning text-nowrap" onclick="reparseJob(${row.id})">再解析</button>` : ''}
                        ${row.status === '確定済' && row.convertedEngineerId ? `<a href="/engineer/detail?id=${encodeURIComponent(row.convertedEngineerId)}" class="btn btn-sm btn-outline-success text-nowrap">要員詳細</a>` : ''}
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
        if (pages <= 1) { container.append(`<small class="text-muted">全${total}件</small>`); return; }
        let nav = `<small class="text-muted">全${total}件</small><nav><ul class="pagination pagination-sm mb-0">`;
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
                    Toast.success('再解析を開始しました。');
                    loadList(currentPage);
                } else {
                    Toast.error(res.message || '失敗しました。');
                }
            }
        });
    }

    function uploadFile() {
        const file = document.getElementById('resumeFile').files[0];
        if (!file) { Toast.error('ファイルを選択してください。'); return; }
        const fd = new FormData();
        fd.append('file', file);
        
        const urlParams = new URLSearchParams(window.location.search);
        const candidateId = urlParams.get('candidateId');
        if (candidateId) {
            fd.append('candidateId', candidateId);
        }

        $('#btn-do-upload').prop('disabled', true).text('アップロード中...');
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
                    Toast.success('アップロードしました。解析中...');
                    loadList(1);
                } else {
                    Toast.error(res.message || 'アップロードに失敗しました。');
                }
            },
            error: function (xhr) {
                const msg = xhr && xhr.responseJSON && xhr.responseJSON.message;
                Toast.error(msg || 'アップロードに失敗しました。');
            },
            complete: function () {
                $('#btn-do-upload').prop('disabled', false).text('アップロード');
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
    const FIELD_LABELS = {
        fullName: '氏名', fullNameKana: 'フリガナ', gender: '性別', birthDate: '生年月日', nationality: '国籍',
        nearestStation: '最寄駅', prefecture: '都道府県', railwayCompany: '路線', experienceYears: '経験年数',
        japaneseLevel: '日本語', expectedUnitPrice: '希望単価', availableDate: '稼働可能日', resumeSummary: '自己PR',
        name: 'スキル名', proficiency: 'レベル', periodFrom: '開始', periodTo: '終了', projectName: 'プロジェクト名',
        clientIndustry: '業種', role: '役割', techStack: '技術スタック', teamSize: '人数', description: '業務内容'
    };
    const STATUS_BADGE = {
        UNREAD: ['未読取', 'bg-secondary'],
        INFERRED: ['推定', 'bg-warning text-dark'],
        CORRECTED: ['補正', 'bg-info text-dark']
    };
    const SKILL_INPUTS = { name: '.skill-name', proficiency: '.skill-prof', experienceYears: '.skill-years' };
    const CAREER_INPUTS = {
        periodFrom: '.career-from', periodTo: '.career-to', projectName: '.career-project', clientIndustry: '.career-industry',
        role: '.career-role', teamSize: '.career-team', techStack: '.career-tech', description: '.career-desc'
    };

    function needsCheck(note) {
        return note && (note.status === 'INFERRED' || note.status === 'CORRECTED');
    }

    /**
     * 注記 1 件の表示。推定・補正は「確認しました」のチェックで確認済みにする（値を書き換えても確認済みになる）。
     * 読めなかった項目は空のまま原文と場所を見せ、文字の欄なら原文をそのまま入れるボタンを付ける。
     */
    function noteElement(note, $input, showLabel) {
        // status / field は解析結果由来の文字列。自前の表にある値だけを引く
        const badge = Object.prototype.hasOwnProperty.call(STATUS_BADGE, note.status)
            ? STATUS_BADGE[note.status] : [note.status, 'bg-secondary'];
        const $el = $('<div class="ri-note small mt-1 p-2 rounded border"></div>')
            .addClass(needsCheck(note) ? 'border-warning' : 'border-secondary');
        const $head = $('<div></div>');
        $head.append($('<span class="badge me-1"></span>').addClass(badge[1]).text(badge[0]));
        if (showLabel) {
            const label = Object.prototype.hasOwnProperty.call(FIELD_LABELS, note.field)
                ? FIELD_LABELS[note.field] : note.field;
            $head.append($('<span class="fw-bold me-1"></span>').text(label));
        }
        $head.append($('<span class="text-light"></span>').text(note.message || ''));
        $el.append($head);
        if (note.raw || note.source) {
            const $raw = $('<div class="text-muted"></div>');
            if (note.raw) {
                $raw.append(document.createTextNode('原文「')).append($('<span class="text-light"></span>').text(note.raw))
                    .append(document.createTextNode('」'));
            }
            if (note.source) {
                $raw.append(document.createTextNode('（' + note.source + '）'));
            }
            $el.append($raw);
        }
        if (needsCheck(note)) {
            const id = 'ri-chk-' + Math.random().toString(36).slice(2);
            const $chk = $('<input type="checkbox" class="form-check-input ri-note-check">').attr('id', id)
                .prop('checked', note.confirmed === true);
            const $wrap = $('<div class="form-check mt-1 mb-0"></div>').append($chk)
                .append($('<label class="form-check-label"></label>').attr('for', id).text('確認しました'));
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
            const $use = $('<button type="button" class="btn btn-sm btn-outline-secondary mt-1">原文を入れる</button>');
            $use.on('click', function () { $input.val(note.raw).trigger('change'); });
            $el.append($use);
        }
        return $el;
    }

    function markInput($input, note) {
        if ($input && $input.length) {
            $input.toggleClass('border-warning', needsCheck(note) && !note.confirmed);
        }
    }

    /** 未確認の推定・補正の数を上に出す。0 件なら隠す。 */
    function refreshCheckSummary() {
        let open = 0;
        let unread = 0;
        $('[data-ri-notes]').each(function () {
            ($(this).data('riNotes') || []).forEach(function (n) {
                if (needsCheck(n) && !n.confirmed) open++;
                if (n.status === 'UNREAD') unread++;
            });
        });
        const $box = $('#ri-check-summary');
        if (open === 0 && unread === 0) {
            $box.addClass('d-none').empty();
            return;
        }
        const parts = [];
        if (open > 0) parts.push('推定・補正した値が ' + open + ' 件あります。確認するまで確定できません。');
        if (unread > 0) parts.push('読み取れずに空欄にした項目が ' + unread + ' 件あります。原文を見て入力してください。');
        $box.text(parts.join(' ')).removeClass('d-none');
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

    function attachRowNotes($row, notes, inputs) {
        $row.attr('data-ri-notes', '').data('riNotes', notes);
        const $box = $row.find('.ri-notes');
        notes.forEach(function (note) {
            // 自前の表にある項目名だけを引く（'constructor' 等の値で表の外を引かない）
            const selector = Object.prototype.hasOwnProperty.call(inputs, note.field) ? inputs[note.field] : null;
            const $input = selector ? $row.find(selector) : null;
            $box.append(noteElement(note, $input, true));
        });
    }

    function collectNotes($el) {
        const notes = $el.data('riNotes');
        return Array.isArray(notes) && notes.length ? notes : null;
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
        $('#rv-experienceYears').val(eng.experienceYears || '');
        $('#rv-expectedUnitPrice').val(eng.expectedUnitPrice || '');
        $('#rv-resumeSummary').val(eng.resumeSummary || '');
        $('#rv-birthDate').val(eng.birthDate || '');
        $('#rv-nationality').val(eng.nationality || '');
        $('#rv-nearestStation').val(eng.nearestStation || '');
        $('#rv-prefecture').val(eng.prefecture || '');
        $('#rv-railwayCompany').val(eng.railwayCompany || '');
        $('#rv-availableDate').val(eng.availableDate || '');
        $('#rv-reviewNote').val(job.reviewNote || '');

        // ウォーニング表示
        if (parsed && parsed.warnings && parsed.warnings.length > 0) {
            const list = $('<ul class="mb-0 ps-3"></ul>');
            parsed.warnings.forEach(function (w) { list.append($('<li></li>').text(w)); });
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

    function renderSkills(skills) {
        const container = $('#rv-skills-container');
        container.empty();
        skills.forEach(function (sk, i) {
            const $row = $(`
                <div class="mb-2 skill-row" data-index="${i}">
                <div class="d-flex gap-2">
                    <input type="text" class="form-control bg-dark border-secondary text-light skill-name" value="${SES.escapeHtml(sk.name || '')}" placeholder="スキル名">
                    <select class="form-select bg-dark border-secondary text-light skill-prof" style="max-width:130px;">
                        <option value="">レベル</option>
                        <option value="初級"${sk.proficiency === '初級' ? ' selected' : ''}>初級</option>
                        <option value="中級"${sk.proficiency === '中級' ? ' selected' : ''}>中級</option>
                        <option value="上級"${sk.proficiency === '上級' ? ' selected' : ''}>上級</option>
                    </select>
                    <input type="number" class="form-control bg-dark border-secondary text-light skill-years" value="${sk.experienceYears || ''}" min="0" style="max-width:90px;" placeholder="年数">
                        <button type="button" class="btn btn-sm btn-outline-danger" onclick="$(this).closest('.skill-row').remove(); window.riRefreshCheckSummary && window.riRefreshCheckSummary();">削除</button>
                </div>
                <div class="ri-notes"></div>
                </div>
            `);
            container.append($row);
            attachRowNotes($row, notesOf(sk), SKILL_INPUTS);
        });
    }

    function renderCareers(careers) {
        const container = $('#rv-careers-container');
        container.empty();
        careers.forEach(function (c, i) {
            const $row = $(`
                <div class="card bg-dark border-secondary mb-3 career-row">
                    <div class="card-body p-3">
                        <div class="ri-notes mb-2"></div>
                        <div class="row g-2 mb-2">
                            <div class="col-6"><label class="small text-muted">開始</label><input type="date" class="form-control form-control-sm bg-dark border-secondary text-light career-from" value="${c.periodFrom || ''}"></div>
                            <div class="col-6"><label class="small text-muted">終了</label><input type="date" class="form-control form-control-sm bg-dark border-secondary text-light career-to" value="${c.periodTo || ''}"></div>
                        </div>
                        <div class="mb-2"><label class="small text-muted">プロジェクト名</label><input type="text" class="form-control form-control-sm bg-dark border-secondary text-light career-project" value="${SES.escapeHtml(c.projectName || '')}"></div>
                        <div class="row g-2 mb-2">
                            <div class="col-5"><label class="small text-muted">業種</label><input type="text" class="form-control form-control-sm bg-dark border-secondary text-light career-industry" value="${SES.escapeHtml(c.clientIndustry || '')}"></div>
                            <div class="col-4"><label class="small text-muted">役割</label><input type="text" class="form-control form-control-sm bg-dark border-secondary text-light career-role" value="${SES.escapeHtml(c.role || '')}"></div>
                            <div class="col-3"><label class="small text-muted">人数</label><input type="number" min="0" class="form-control form-control-sm bg-dark border-secondary text-light career-team" value="${c.teamSize || ''}"></div>
                        </div>
                        <div class="mb-2"><label class="small text-muted">技術スタック</label><input type="text" class="form-control form-control-sm bg-dark border-secondary text-light career-tech" value="${SES.escapeHtml(c.techStack || '')}"></div>
                        <div class="mb-2"><label class="small text-muted">業務内容</label><textarea class="form-control form-control-sm bg-dark border-secondary text-light career-desc" rows="2">${SES.escapeHtml(c.description || '')}</textarea></div>
                        <button type="button" class="btn btn-sm btn-outline-danger" onclick="$(this).closest('.career-row').remove(); window.riRefreshCheckSummary && window.riRefreshCheckSummary();">経歴削除</button>
                    </div>
                </div>
            `);
            container.append($row);
            attachRowNotes($row, notesOf(c), CAREER_INPUTS);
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
                    experienceYears: parseInt($(this).find('.skill-years').val()) || null,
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
                experienceYears: parseInt($('#rv-experienceYears').val()) || null,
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
            reviewNote: $('#rv-reviewNote').val().trim() || null
        };
    }

    /* ================================================================
     * 初期化
     * ================================================================ */
    window.riRefreshCheckSummary = refreshCheckSummary;

    $(function () {
        if (IS_REVIEW_PAGE) {
            $('#rv-employmentType').on('change', function () { $(this).removeClass('border-danger'); });
            // レビュー画面の初期化
            loadJob();

            $('#btn-add-skill').on('click', function () {
                const count = $('.skill-row').length;
                $('#rv-skills-container').append(`
                    <div class="d-flex gap-2 mb-2 skill-row">
                        <input type="text" class="form-control bg-dark border-secondary text-light skill-name" placeholder="スキル名">
                        <select class="form-select bg-dark border-secondary text-light skill-prof" style="max-width:130px;">
                            <option value="">レベル</option>
                            <option value="初級">初級</option>
                            <option value="中級">中級</option>
                            <option value="上級">上級</option>
                        </select>
                        <input type="number" class="form-control bg-dark border-secondary text-light skill-years" min="0" style="max-width:90px;" placeholder="年数">
                    <button type="button" class="btn btn-sm btn-outline-danger" onclick="$(this).closest('.skill-row').remove()">削除</button>
                    </div>
                `);
            });

            $('#btn-add-career').on('click', function () {
                $('#rv-careers-container').append(`
                    <div class="card bg-dark border-secondary mb-3 career-row">
                        <div class="card-body p-3">
                            <div class="row g-2 mb-2">
                                <div class="col-6"><label class="small text-muted">開始</label><input type="date" class="form-control form-control-sm bg-dark border-secondary text-light career-from"></div>
                                <div class="col-6"><label class="small text-muted">終了</label><input type="date" class="form-control form-control-sm bg-dark border-secondary text-light career-to"></div>
                            </div>
                            <div class="mb-2"><label class="small text-muted">プロジェクト名</label><input type="text" class="form-control form-control-sm bg-dark border-secondary text-light career-project"></div>
                            <div class="row g-2 mb-2">
                                <div class="col-5"><label class="small text-muted">業種</label><input type="text" class="form-control form-control-sm bg-dark border-secondary text-light career-industry"></div>
                                <div class="col-4"><label class="small text-muted">役割</label><input type="text" class="form-control form-control-sm bg-dark border-secondary text-light career-role"></div>
                                <div class="col-3"><label class="small text-muted">人数</label><input type="number" min="0" class="form-control form-control-sm bg-dark border-secondary text-light career-team"></div>
                            </div>
                            <div class="mb-2"><label class="small text-muted">技術スタック</label><input type="text" class="form-control form-control-sm bg-dark border-secondary text-light career-tech"></div>
                            <div class="mb-2"><label class="small text-muted">業務内容</label><textarea class="form-control form-control-sm bg-dark border-secondary text-light career-desc" rows="2"></textarea></div>
                            <button type="button" class="btn btn-sm btn-outline-danger" onclick="$(this).closest('.career-row').remove()">経歴削除</button>
                        </div>
                    </div>
                `);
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
                        if (res.code === 200) Toast.success('中間保存しました。');
                        else Toast.error(res.message);
                    }
                });
            });

            $('#btn-reparse').on('click', function () {
                Swal.fire({ title: '再解析', text: 'AIで再解析します。編集中の内容は上書きされます。', icon: 'question',
                    showCancelButton: true, confirmButtonText: '再解析', cancelButtonText: 'キャンセル' })
                    .then(function (result) {
                        if (!result.isConfirmed) return;
                        $.ajax({
                            url: '/api/resume-ingestions/' + JOB_ID + '/reparse',
                            method: 'POST',
                            headers: SES.csrf.header(),
                            success: function (res) {
                                if (res.code === 200) { Toast.success('再解析を開始しました。'); setTimeout(() => location.reload(), 3000); }
                                else Toast.error(res.message);
                            }
                        });
                    });
            });

            $('#btn-reject').on('click', function () {
                Swal.fire({ title: '却下', input: 'text', inputLabel: '却下理由', showCancelButton: true,
                    confirmButtonText: '却下', cancelButtonText: 'キャンセル', confirmButtonColor: '#dc3545' })
                    .then(function (result) {
                        if (!result.isConfirmed) return;
                        $.ajax({
                            url: '/api/resume-ingestions/' + JOB_ID + '/reject',
                            method: 'POST',
                            contentType: 'application/json',
                            data: JSON.stringify({ reason: result.value || '' }),
                            headers: SES.csrf.header(),
                            success: function (res) {
                                if (res.code === 200) { Toast.success('却下しました。'); setTimeout(() => location.href = '/resume-ingestion', 1500); }
                                else Toast.error(res.message);
                            }
                        });
                    });
            });

            $('#btn-confirm').on('click', function () {
                const data = collectReviewData();
                if (!data.engineer.fullName) { Toast.error('氏名は必須です。'); return; }
                if (!data.engineer.employmentType) {
                    Toast.error('雇用形態を選んでください。');
                    $('#rv-employmentType').addClass('border-danger').trigger('focus');
                    return;
                }
                const $open = $('.ri-note-check').filter(function () { return !this.checked; });
                if ($open.length > 0) {
                    Toast.error('推定・補正した値のうち、まだ確認していないものが ' + $open.length + ' 件あります。');
                    $open.first().closest('.ri-note')[0].scrollIntoView({ behavior: 'smooth', block: 'center' });
                    return;
                }
                Swal.fire({ title: '確定', text: '要員・スキル・経歴を登録します。よろしいですか？', icon: 'info',
                    showCancelButton: true, confirmButtonText: '確定', cancelButtonText: 'キャンセル' })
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
                                    Toast.success('確定しました。要員画面へ移動します。');
                                    setTimeout(() => location.href = '/engineer/detail?id=' + encodeURIComponent(res.data), 2000);
                                } else {
                                    Toast.error(res.message || '確定に失敗しました。');
                                }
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
