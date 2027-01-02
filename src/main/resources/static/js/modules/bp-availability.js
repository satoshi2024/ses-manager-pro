/**
 * 外部要員在庫モジュール
 */
(function () {
    'use strict';

    function t(key, fallback) {
        return SES.i18n.t(key, fallback);
    }

    // 在庫ステータス（DB値は日本語のまま）を表示言語の文言にする（#560）。
    const STATUS_LABEL_KEYS = {
        '未確認': 'bpAvailability.status.unconfirmed',
        '提案可能': 'bpAvailability.status.proposable',
        '失効': 'bpAvailability.status.expired',
        '要員化済': 'bpAvailability.status.promoted',
        '却下': 'bpAvailability.status.rejected'
    };
    function statusLabel(status) {
        const key = STATUS_LABEL_KEYS[status];
        return key ? t(key, status) : (status || '');
    }

    // 編集保存で選べる遷移。サーバー側 BpAvailabilityServiceImpl の
    // ALLOWED_GENERIC_STATUS_TRANSITIONS と同じ表にする（BpAvailabilityStatusOptionsTest が照合する）。
    const EDITABLE_TRANSITIONS = {
        '未確認': [],
        '提案可能': ['失効'],
        '失効': ['提案可能'],
        '却下': ['未確認'],
        '要員化済': []
    };

    /** 状態の選択肢を「今の状態＋保存できる遷移先」だけにする。 */
    function renderStatusOptions(current) {
        const sel = $('#frm-status');
        sel.empty();
        [current].concat(EDITABLE_TRANSITIONS[current] || []).forEach(function (status) {
            const opt = document.createElement('option');
            opt.value = status || '';
            opt.textContent = statusLabel(status);
            sel.append(opt);
        });
        sel.val(current || '');
        sel.prop('disabled', (EDITABLE_TRANSITIONS[current] || []).length === 0);
    }

    // スキルは画面では1件ずつのチップで扱い、保存値（JSON配列の文字列）は #frm-skillsJson に持つ。
    let skillNames = [];

    /** 保存値をスキル名の配列にする。JSON配列でない旧データは区切り文字で分ける。 */
    function parseSkills(value) {
        const raw = String(value == null ? '' : value).trim();
        if (!raw) return [];
        let list;
        try {
            const parsed = JSON.parse(raw);
            list = Array.isArray(parsed) ? parsed : [parsed];
        } catch (e) {
            list = raw.split(/[,、，\r\n]+/);
        }
        return list.map(function (s) { return String(s == null ? '' : s).trim(); })
            .filter(function (s) { return s; });
    }

    function renderSkillChips() {
        $('#frm-skillChips').html(skillNames.map(function (name, index) {
            const label = SES.escapeHtml(SES.i18n.t('bpAvailability.skill.remove', [name], '{0} を外す'));
            return '<span class="badge bg-primary d-inline-flex align-items-center gap-1">' + SES.escapeHtml(name)
                + '<button type="button" class="btn-close btn-close-white btn-sm" data-skill-index="' + index
                + '" aria-label="' + label + '" title="' + label + '"></button></span>';
        }).join(''));
    }

    /** 触っていない間は元の保存値をそのまま送る（旧データの書式を黙って変えない）。 */
    function setSkills(value) {
        skillNames = parseSkills(value);
        $('#frm-skillsJson').val(value || '');
        $('#frm-skillInput').val('');
        renderSkillChips();
    }

    function skillsChanged() {
        $('#frm-skillsJson').val(skillNames.length ? JSON.stringify(skillNames) : '');
        renderSkillChips();
    }

    function addSkill() {
        const names = parseSkills($('#frm-skillInput').val()).filter(function (name) {
            return !skillNames.some(function (s) { return s.toLowerCase() === name.toLowerCase(); });
        });
        $('#frm-skillInput').val('');
        if (names.length === 0) return;
        skillNames = skillNames.concat(names);
        skillsChanged();
    }

    function removeSkill(index) {
        skillNames.splice(index, 1);
        skillsChanged();
    }

    /** スキルタグの候補。取れなくても自由入力で足せるため、失敗は表示しない。 */
    let skillSuggestLoaded = false;
    function loadSkillSuggest() {
        if (skillSuggestLoaded) return;
        skillSuggestLoaded = true;
        $.ajax({
            url: '/api/skill-tags',
            success: function (res) {
                if (res.code !== 200) return;
                SES.autocomplete.attach(document.getElementById('frm-skillInput'), {
                    items: (res.data || []).map(function (s) { return { value: s.skillName }; })
                });
            },
            error: function () { skillSuggestLoaded = false; }
        });
    }

    // サーバーが返した利用者向けメッセージ（ApiResult.message）を優先して示す（#558）。
    function xhrMessage(xhr, fallback) {
        const payload = xhr && xhr.responseJSON;
        return (payload && payload.message) || fallback;
    }

    // 保存前の入力検査（サーバー側 BpAvailabilityFieldRules と同じ上限・同じメッセージキー、#558）。
    // 取込値など maxlength を超えて入った値も送信前に止め、該当項目を示す。
    // 数値欄は 0 も入力どおり送り、未入力だけを null にする（parseInt(...) || null では 0 が消える、#559）。
    function numberOrNull(selector) {
        const value = $(selector).val();
        const raw = String(value == null ? '' : value).trim();
        if (raw === '') return null;
        const n = Number(raw);
        return Number.isFinite(n) ? n : null;
    }

    function bpaFieldError(data) {
        if (data.initialName && data.initialName.length > 50) {
            return { selector: '#frm-initialName', message: SES.i18n.t('error.bpAvailability.validation.initialNameTooLong',
                'イニシャルは50文字以内で入力してください') };
        }
        if (data.unitPrice != null && data.unitPrice < 0) {
            return { selector: '#frm-unitPrice', message: SES.i18n.t('error.bpAvailability.validation.unitPriceNegative',
                '単価は0以上で入力してください') };
        }
        if (data.experienceYears != null && data.experienceYears < 0) {
            return { selector: '#frm-experienceYears', message: SES.i18n.t('error.bpAvailability.validation.experienceYearsNegative',
                '経験年数は0以上で入力してください') };
        }
        if (data.remarks && data.remarks.length > 500) {
            return { selector: '#frm-remarks', message: SES.i18n.t('error.bpAvailability.validation.remarksTooLong',
                '備考は500文字以内で入力してください') };
        }
        return null;
    }

    function loadList(page) {
        const status = $('#filterStatus').val();
        $.ajax({
            url: '/api/bp-availabilities',
            data: { current: page || 1, size: 10, status: status },
            success: function (res) {
                if (res.code !== 200) {
                    Toast.error(res.message || t('mailIngestion.msg.fetchFailed', '取得に失敗しました。'));
                    showListError(page, res.message);
                    return;
                }
                renderTable(res.data.records);
                renderPagination(res.data, loadList);
            },
            // 通信の失敗と「データなし」を見分けられるようにする（#1881）。
            error: function () { showListError(page); }
        });
    }

    function showListError(page, reason) {
        $('#bpa-pagination').empty();
        SES.listLoadError.show('#bpa-table-body', 6, function () { loadList(page); }, reason);
    }

    function renderTable(rows) {
        const tbody = $('#bpa-table-body');
        tbody.empty();
        if (!rows || rows.length === 0) {
            // 絞り込みなしで0件のときは、どこから登録されるかを案内する
            const guide = $('#filterStatus').val() ? '' : `
                <div class="mt-2">${SES.escapeHtml(t('bpAvailability.empty.guide', '外部要員は、メール取込か BP ポータルからの提出で登録されます。'))}</div>
                ${document.getElementById('btn-ingest') ? `<a href="/bp-availability-ingestion" class="btn btn-sm btn-outline-primary mt-2">${SES.escapeHtml(t('bpAvailability.action.ingest', 'メールから取込'))}</a>` : ''}`;
            tbody.append(`<tr><td colspan="6" class="text-center text-muted py-4">${SES.escapeHtml(t('common.noData', 'データがありません'))}${guide}</td></tr>`);
            return;
        }
        rows.forEach(function (row) {
            const badgeClass = statusBadge(row.status);
            // O3: 行操作は要員詳細 → 編集 → 要員化の順（#920。要員詳細と要員化は排他表示）
            tbody.append(`
                <tr>
                    <td class="ps-4 fw-bold text-light">${SES.escapeHtml(row.initialName || '-')}</td>
                    <td>${SES.escapeHtml(row.bpCompany || '-')}</td>
                    <td class="text-end tabular-nums text-nowrap">${row.unitPrice ? row.unitPrice.toLocaleString() : '-'}</td>
                    <td>${row.availableFrom || '-'}</td>
                    <td><span class="badge ${badgeClass}">${SES.escapeHtml(statusLabel(row.status))}</span></td>
                    <td class="text-end pe-4">
<div class="d-flex flex-wrap justify-content-end align-items-center gap-1">${row.status === '要員化済' && row.promotedEngineerId && SES.menu.can('engineer') ? `<a href="/engineer/detail?id=${encodeURIComponent(row.promotedEngineerId)}" class="btn btn-sm btn-outline-secondary">${SES.escapeHtml(t('bpAvailability.action.engineerDetail', '要員詳細'))}</a>` : ''}<button class="btn btn-sm btn-outline-info" onclick="editBpa(${row.id})">${SES.escapeHtml(t('common.edit', '編集'))}</button>
                        ${row.status === '未確認' ? `<button class="btn btn-sm btn-outline-danger" data-review="reject" data-id="${row.id}" data-name="${SES.escapeHtml(row.initialName || '-')}">${SES.escapeHtml(t('bpAvailability.action.reject', '却下'))}</button><button class="btn btn-sm btn-outline-success" data-review="approve" data-id="${row.id}" data-name="${SES.escapeHtml(row.initialName || '-')}">${SES.escapeHtml(t('bpAvailability.action.approve', '承認'))}</button>` : ''}
                        ${row.status === '提案可能' ? `<button class="btn btn-sm btn-outline-success" onclick="promoteBpa(${row.id})">${SES.escapeHtml(t('bpAvailability.action.promote', '要員化'))}</button>` : ''}
                    </div>
</td>
                </tr>
            `);
        });
    }

    function renderPagination(pageData, callback) {
        const container = $('#bpa-pagination');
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
            '未確認': 'bg-warning text-dark',
            '提案可能': 'bg-primary',
            '失効': 'bg-secondary',
            '要員化済': 'bg-success',
            '却下': 'bg-danger'
        };
        return map[status] || 'bg-secondary';
    }

    // 編集中の所属BPの現在値。未変更のまま保存したときに所属BP項目自体を
    // 送信しない（サーバー側で保持させる）ための判定に使う。
    // optionsLoaded が false の間（候補読込前・読込失敗）も未変更として扱い、
    // 「（未設定）」表示のまま保存して黙って消す事故を防ぐ。
    const LEGACY_BP_COMPANY_VALUE = '__legacy__';
    let currentBpCompany = { id: null, name: null, optionsLoaded: false };
    // 別レコードを続けて開いたとき、旧レコード向けの詳細・候補応答が
    // 新しい編集内容を上書きしないようリクエスト世代で判定する。
    let editRequestSeq = 0;
    // 編集画面を開いた時の version（#1690）。保存時に送り、古い画面からの
    // 保存はサーバーが 409 で断る。
    let currentVersion = null;
    let bpCompanyOptionsSeq = 0;

    // 所属BPの候補を読み込み、現在の所属（bpCompanyId）を選択状態にする（#291）。
    // 候補に無い現在値（取引停止等）も選択肢として残し、編集保存で黙って消さない。
    // 旧データ（bpCompany の自由テキストのみで bpCompanyId が無い）も旧名称の
    // 選択肢として残し、未変更なら送信せず保持、（未設定）を選んだ場合だけ明示クリアする。
    function loadBpCompanyOptions(bpa) {
        const seq = ++bpCompanyOptionsSeq;
        currentBpCompany = {
            id: bpa.bpCompanyId != null ? String(bpa.bpCompanyId) : null,
            name: bpa.bpCompany && bpa.bpCompany.trim() ? bpa.bpCompany : null,
            optionsLoaded: false
        };
        $.ajax({
            url: '/api/bp-availabilities/bp-company-options',
            success: function (res) {
                if (seq !== bpCompanyOptionsSeq) return;
                const sel = $('#frm-bpCompanyId');
                sel.empty();
                sel.append('<option value="">' + SES.escapeHtml(t('bpAvailability.unset', '（未設定）')) + '</option>');
                let found = false;
                (res.data || []).forEach(function (c) {
                    const opt = document.createElement('option');
                    opt.value = c.id;
                    opt.textContent = c.name;
                    sel.append(opt);
                    if (bpa.bpCompanyId != null && String(c.id) === String(bpa.bpCompanyId)) found = true;
                });
                if (bpa.bpCompanyId != null && !found) {
                    const opt = document.createElement('option');
                    opt.value = bpa.bpCompanyId;
                    opt.textContent = bpa.bpCompany
                        || SES.i18n.t('bpAvailability.bpCompanyIdLabel', [bpa.bpCompanyId], 'BP会社ID: {0}');
                    sel.append(opt);
                }
                if (bpa.bpCompanyId == null && currentBpCompany.name) {
                    const opt = document.createElement('option');
                    opt.value = LEGACY_BP_COMPANY_VALUE;
                    opt.textContent = SES.i18n.t('bpAvailability.legacyCompanyLabel', [currentBpCompany.name], '{0}（旧データ）');
                    sel.append(opt);
                    sel.val(LEGACY_BP_COMPANY_VALUE);
                } else {
                    sel.val(bpa.bpCompanyId != null ? String(bpa.bpCompanyId) : '');
                }
                currentBpCompany.optionsLoaded = true;
            },
            error: function(err) {
                if (seq !== bpCompanyOptionsSeq) return;
                if (!err || !err.status) {
                    Toast.error(t('bpAvailability.msg.bpCompanyFetchFailed', 'BP会社一覧の取得に失敗しました。'));
                }
            }
        });
    }

    function editBpa(id) {
        const seq = ++editRequestSeq;
        $.ajax({
            url: '/api/bp-availabilities/' + id,
            success: function (res) {
                if (seq !== editRequestSeq) return;
                if (res.code !== 200) { Toast.error(res.message); return; }
                const bpa = res.data;
                currentVersion = bpa.version != null ? bpa.version : null;
                $('#frm-id').val(bpa.id);
                $('#frm-initialName').val(bpa.initialName || '');
                loadBpCompanyOptions(bpa);
                loadSkillSuggest();
                $('#frm-unitPrice').val(bpa.unitPrice != null ? bpa.unitPrice : '');
                $('#frm-experienceYears').val(bpa.experienceYears != null ? bpa.experienceYears : '');
                $('#frm-availableFrom').val(bpa.availableFrom || '');
                renderStatusOptions(bpa.status);
                setSkills(bpa.skillsJson);
                $('#frm-remarks').val(bpa.remarks || '');
                setBpaModalMode(false);
                new bootstrap.Modal(document.getElementById('bpaModal')).show();
            }
        });
    }

    /** 手動の新規登録（#1755）。編集と同じ窓を空で開く。状態は「提案可能」で始まるため選ばせない。 */
    function newBpa() {
        editRequestSeq++;
        currentVersion = null;
        $('#frm-id').val('');
        $('#frm-initialName, #frm-unitPrice, #frm-experienceYears, #frm-availableFrom, #frm-remarks')
            .val('').removeClass('is-invalid');
        loadBpCompanyOptions({ bpCompanyId: null, bpCompany: null });
        loadSkillSuggest();
        renderStatusOptions('提案可能');
        $('#frm-status').prop('disabled', true);
        setSkills(null);
        setBpaModalMode(true);
        bootstrap.Modal.getOrCreateInstance(document.getElementById('bpaModal')).show();
    }

    function setBpaModalMode(isNew) {
        $('#bpaModalTitle').text(isNew ? t('bpAvailability.modal.newTitle', '外部要員の新規登録')
            : t('bpAvailability.modal.title', '外部要員詳細'));
        $('#btn-delete').prop('hidden', isNew);
    }

    function saveBpa() {
        // 「追加」を押し忘れた入力中のスキルも保存に含める
        addSkill();
        const id = $('#frm-id').val();
        const data = {
            initialName: $('#frm-initialName').val().trim(),
            unitPrice: numberOrNull('#frm-unitPrice'),
            experienceYears: numberOrNull('#frm-experienceYears'),
            availableFrom: $('#frm-availableFrom').val() || null,
            status: $('#frm-status').val(),
            skillsJson: $('#frm-skillsJson').val().trim() || null,
            remarks: $('#frm-remarks').val().trim() || null,
            version: currentVersion
        };
        if (!data.initialName) { Toast.error(t('error.bpAvailability.nameRequired', 'イニシャルは必須です。')); return; }
        $('#frm-initialName, #frm-unitPrice, #frm-experienceYears, #frm-remarks').removeClass('is-invalid');
        const fieldError = bpaFieldError(data);
        if (fieldError) {
            $(fieldError.selector).addClass('is-invalid').trigger('focus');
            Toast.error(fieldError.message);
            return;
        }

        // 所属BPは変更された場合だけ送信する。未変更（旧データの旧名称選択・
        // 候補読込前/失敗を含む）では項目自体を送らず、サーバー側で現在値を保持させる。
        // （未設定）への変更は明示クリアとして両方 null を送る。
        const selectedBpCompany = $('#frm-bpCompanyId').val() || '';
        const unchanged = !currentBpCompany.optionsLoaded
            || (currentBpCompany.id != null && selectedBpCompany === currentBpCompany.id)
            || (currentBpCompany.id == null && currentBpCompany.name
                && selectedBpCompany === LEGACY_BP_COMPANY_VALUE)
            || (currentBpCompany.id == null && !currentBpCompany.name && selectedBpCompany === '');
        if (!unchanged) {
            data.bpCompanyId = parseInt(selectedBpCompany) || null;
            data.bpCompany = selectedBpCompany
                ? $('#frm-bpCompanyId option:selected').text().trim() : null;
        }

        $.ajax({
            url: id ? '/api/bp-availabilities/' + id : '/api/bp-availabilities',
            method: id ? 'PUT' : 'POST',
            contentType: 'application/json',
            data: JSON.stringify(data),
            headers: SES.csrf.header(),
            success: function (res) {
                if (res.code === 200) {
                    bootstrap.Modal.getInstance(document.getElementById('bpaModal')).hide();
                    Toast.success(t('common.saved', '保存しました'));
                    loadList(1);
                } else {
                    Toast.error(res.message || t('bpAvailability.msg.saveFailed', '保存に失敗しました。'));
                }
            },
            error: function (xhr) { Toast.error(xhrMessage(xhr, t('bpAvailability.msg.saveFailed', '保存に失敗しました。'))); }
        });
    }

    function deleteBpa() {
        const id = $('#frm-id').val();
        Swal.fire({
            title: t('common.deleteConfirmTitle', '削除確認'),
            text: t('bpAvailability.msg.deleteConfirm', 'この外部要員を削除しますか？'), icon: 'warning',
            showCancelButton: true, confirmButtonText: t('common.delete', '削除'), confirmButtonColor: '#dc3545'
        }).then((result) => {
            if (result.isConfirmed) {
                $.ajax({
                    url: '/api/bp-availabilities/' + id,
                    method: 'DELETE',
                    headers: SES.csrf.header(),
                    success: function (res) {
                        if (res.code === 200) {
                            bootstrap.Modal.getInstance(document.getElementById('bpaModal')).hide();
                            Toast.success(t('common.deleted', '削除しました'));
                            loadList(1);
                        } else {
                            Toast.error(res.message || t('bpAvailability.msg.deleteFailed', '削除に失敗しました。'));
                        }
                    }
                });
            }
        });
    }

    function promoteBpa(id) {
        Swal.fire({
            title: t('bpAvailability.msg.promoteConfirmTitle', '要員化確認'),
            text: t('bpAvailability.msg.promoteConfirm', 'この外部要員を自社要員として登録しますか？'), icon: 'info',
            showCancelButton: true, confirmButtonText: t('bpAvailability.action.promote', '要員化'),
            confirmButtonColor: '#198754'
        }).then((result) => {
            if (result.isConfirmed) {
                $.ajax({
                    url: '/api/bp-availabilities/' + id + '/promote',
                    method: 'POST',
                    headers: SES.csrf.header(),
                    success: function (res) {
                        if (res.code === 200) {
                            // 行き先を開けない人は移動させず、今の画面を読み直す（#1508）
                            const canOpenEngineer = SES.menu.can('engineer');
                            Swal.fire(t('bpAvailability.msg.promotedTitle', '要員化完了'), canOpenEngineer
                                ? t('bpAvailability.msg.promoted', '自社要員として登録されました。要員詳細へ移動します。')
                                : t('bpAvailability.msg.promotedOnly', '自社要員として登録されました。'), 'success')
                                .then(() => {
                                    if (canOpenEngineer) {
                                        location.href = '/engineer/detail?id=' + encodeURIComponent(res.data.id);
                                    } else {
                                        location.reload();
                                    }
                                });
                        } else {
                            Toast.error(res.message || t('bpAvailability.msg.promoteFailed', '要員化に失敗しました。'));
                        }
                    },
                    // BP会社が未設定（400）などの理由をそのまま示す
                    error: function (xhr) { Toast.error(xhrMessage(xhr, t('bpAvailability.msg.promoteFailed', '要員化に失敗しました。'))); }
                });
            }
        });
    }

    /** ポータル提出（未確認）の承認・却下。却下はコメント必須。 */
    function reviewBpa(id, name, approved) {
        const options = {
            title: approved ? t('bpAvailability.msg.approveConfirmTitle', '外部要員の承認')
                : t('bpAvailability.msg.rejectConfirmTitle', '外部要員の却下'),
            text: approved
                ? SES.i18n.t('bpAvailability.msg.approveConfirm', [name], '{0} を承認します。')
                : SES.i18n.t('bpAvailability.msg.rejectConfirm', [name], '{0} を却下します。'),
            icon: approved ? 'info' : 'warning',
            showCancelButton: true,
            cancelButtonText: t('common.cancel', 'キャンセル'),
            confirmButtonText: approved ? t('bpAvailability.action.approve', '承認') : t('bpAvailability.action.reject', '却下'),
            confirmButtonColor: approved ? '#198754' : '#dc3545'
        };
        if (!approved) {
            options.input = 'textarea';
            options.inputLabel = t('bpAvailability.msg.rejectCommentLabel', '却下コメント（必須）');
            options.inputAttributes = { maxlength: '500' };
            options.inputValidator = function (value) {
                return value && value.trim() ? undefined
                    : t('bpAvailability.msg.rejectCommentRequired', '却下コメントを入力してください');
            };
        }
        Swal.fire(options).then(function (result) {
            if (!result.isConfirmed) return;
            $.ajax({
                url: '/api/bp-availabilities/' + id + '/review',
                method: 'POST',
                contentType: 'application/json',
                data: JSON.stringify({ approved: approved, comment: approved ? null : result.value.trim() }),
                headers: SES.csrf.header(),
                success: function (res) {
                    if (res.code !== 200) {
                        Toast.error(res.message || t('bpAvailability.msg.reviewFailed', '処理に失敗しました。'));
                        return;
                    }
                    Toast.success(approved ? t('bpAvailability.msg.approved', '承認しました')
                        : t('bpAvailability.msg.rejected', '却下しました'));
                    loadList(1);
                    loadPendingCount();
                },
                error: function (xhr) {
                    if (xhr.status === 409) {
                        Toast.error(t('bpAvailability.msg.reviewConflict', 'ほかの人が先に処理しました。一覧を更新します。'));
                        loadList(1);
                        return;
                    }
                    Toast.error(xhrMessage(xhr, t('bpAvailability.msg.reviewFailed', '処理に失敗しました。')));
                }
            });
        });
    }

    /** 確認待ち（未確認）の件数を帯で知らせる（#1205。既定の「すべて」には未確認が出ない）。 */
    function loadPendingCount() {
        $.ajax({
            url: '/api/bp-availabilities/pending-count',
            success: function (res) {
                const count = res && res.code === 200 ? Number(res.data) || 0 : 0;
                const alertBox = $('#bpa-pending-alert');
                if (count > 0 && $('#filterStatus').val() !== '未確認') {
                    alertBox.removeClass('d-none').html(
                        SES.escapeHtml(SES.i18n.t('bpAvailability.pending.count', [count],
                            '確認待ちの空き要員が {0} 件あります。'))
                        + ' <button type="button" class="btn btn-sm btn-warning ms-2" id="bpa-pending-show">'
                        + SES.escapeHtml(t('bpAvailability.pending.show', '未確認を表示')) + '</button>');
                    $('#bpa-pending-show').on('click', function () {
                        $('#filterStatus').val('未確認');
                        loadList(1);
                        loadPendingCount();
                    });
                } else {
                    alertBox.addClass('d-none').empty();
                }
            }
        });
    }

    $(function () {
        // 通知リンク（?status=未確認）から来たら、その絞り込みで開く（#1205）
        const statusParam = new URLSearchParams(window.location.search).get('status');
        if (statusParam && STATUS_LABEL_KEYS[statusParam]) {
            $('#filterStatus').val(statusParam);
        }
        loadList(1);
        loadPendingCount();
        // #321: 横断検索から ?id= で来たら該当要員の詳細（編集モーダル）を開く
        const targetId = new URLSearchParams(window.location.search).get('id');
        if (targetId && /^\d+$/.test(targetId)) {
            editBpa(Number(targetId));
        }
        $('#btn-save').on('click', saveBpa);
        $('#btn-new').on('click', newBpa);
        $('#btn-delete').on('click', deleteBpa);
        $('#btn-skill-add').on('click', addSkill);
        // SES.autocomplete の keydown（候補の決定）より後に判定するため、親要素で受ける
        $('#bpaModal').on('keydown', '#frm-skillInput', function (e) {
            // 候補を選ぶ Enter（SES.autocomplete が preventDefault 済み）と IME 確定は追加扱いにしない
            if (e.key !== 'Enter' || e.isDefaultPrevented() || (e.originalEvent && e.originalEvent.isComposing)) return;
            e.preventDefault();
            addSkill();
        });
        $('#frm-skillChips').on('click', '[data-skill-index]', function () {
            removeSkill(Number($(this).attr('data-skill-index')));
        });
        $('#bpa-table-body').on('click', '[data-review]', function () {
            const btn = $(this);
            reviewBpa(btn.attr('data-id'), btn.attr('data-name'), btn.attr('data-review') === 'approve');
        });
    });

    window.loadList = loadList;
    window.editBpa = editBpa;
    window.promoteBpa = promoteBpa;

}());
