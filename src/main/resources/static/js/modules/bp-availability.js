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
                    return;
                }
                renderTable(res.data.records);
                renderPagination(res.data, loadList);
            }
        });
    }

    function renderTable(rows) {
        const tbody = $('#bpa-table-body');
        tbody.empty();
        if (!rows || rows.length === 0) {
            tbody.append(`<tr><td colspan="6" class="text-center text-muted py-4">${SES.escapeHtml(t('common.noData', 'データがありません'))}</td></tr>`);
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
<div class="d-flex flex-wrap justify-content-end align-items-center gap-1">${row.status === '要員化済' && row.promotedEngineerId ? `<a href="/engineer/detail?id=${encodeURIComponent(row.promotedEngineerId)}" class="btn btn-sm btn-outline-secondary">${SES.escapeHtml(t('bpAvailability.action.engineerDetail', '要員詳細'))}</a>` : ''}<button class="btn btn-sm btn-outline-info" onclick="editBpa(${row.id})">${SES.escapeHtml(t('common.edit', '編集'))}</button>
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
            error: function () {
                if (seq !== bpCompanyOptionsSeq) return;
                Toast.error(t('bpAvailability.msg.bpCompanyFetchFailed', 'BP会社一覧の取得に失敗しました。'));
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
                $('#frm-id').val(bpa.id);
                $('#frm-initialName').val(bpa.initialName || '');
                loadBpCompanyOptions(bpa);
                $('#frm-unitPrice').val(bpa.unitPrice != null ? bpa.unitPrice : '');
                $('#frm-experienceYears').val(bpa.experienceYears != null ? bpa.experienceYears : '');
                $('#frm-availableFrom').val(bpa.availableFrom || '');
                if (bpa.status && $('#frm-status option[value="' + bpa.status + '"]').length === 0) {
                    const opt = document.createElement('option');
                    opt.value = bpa.status;
                    opt.textContent = bpa.status;
                    $('#frm-status').append(opt);
                }
                $('#frm-status').val(bpa.status);
                $('#frm-skillsJson').val(bpa.skillsJson || '');
                $('#frm-remarks').val(bpa.remarks || '');
                new bootstrap.Modal(document.getElementById('bpaModal')).show();
            }
        });
    }

    function saveBpa() {
        const id = $('#frm-id').val();
        const data = {
            initialName: $('#frm-initialName').val().trim(),
            unitPrice: numberOrNull('#frm-unitPrice'),
            experienceYears: numberOrNull('#frm-experienceYears'),
            availableFrom: $('#frm-availableFrom').val() || null,
            status: $('#frm-status').val(),
            skillsJson: $('#frm-skillsJson').val().trim() || null,
            remarks: $('#frm-remarks').val().trim() || null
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
            url: '/api/bp-availabilities/' + id,
            method: 'PUT',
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
                            Swal.fire(t('bpAvailability.msg.promotedTitle', '要員化完了'),
                                t('bpAvailability.msg.promoted', '自社要員として登録されました。要員詳細へ移動します。'), 'success')
                                .then(() => {
                                    location.href = '/engineer/detail?id=' + encodeURIComponent(res.data.id);
                                });
                        } else {
                            Toast.error(res.message || t('bpAvailability.msg.promoteFailed', '要員化に失敗しました。'));
                        }
                    }
                });
            }
        });
    }

    $(function () {
        loadList(1);
        // #321: 横断検索から ?id= で来たら該当要員の詳細（編集モーダル）を開く
        const targetId = new URLSearchParams(window.location.search).get('id');
        if (targetId && /^\d+$/.test(targetId)) {
            editBpa(Number(targetId));
        }
        $('#btn-save').on('click', saveBpa);
        $('#btn-delete').on('click', deleteBpa);
    });

    window.loadList = loadList;
    window.editBpa = editBpa;
    window.promoteBpa = promoteBpa;

}());
