/* freeeとの月次比較（#1574 比較部分） */
$(function () {
    'use strict';

    let entityId = null;
    let accounts = [];
    let view = null;
    // 未保存の入力の退避。保存後の再描画で、他の行に入力中の理由・メモや
    // 対応なし科目で選びかけの自社科目が消えないようにする（PR #1586 review）。
    // 理由は法人×月×対象、対応の選択は法人×freee科目で持つ（月を変えたら持ち越さない）。
    const reasonDrafts = {};
    const unmappedDrafts = {};
    // 差行の「freee仕訳」リンク（?accountId=）で開いたときの絞り込み科目（GL-39）
    const initialQuery = new URLSearchParams(window.location.search);
    const accountId = initialQuery.get('accountId');
    // 仕訳帳取込で対象月外として除外した件数。accountId 絞り込み中は取込後に
    // 取り直すため、応答の件数を次の描画まで退避する
    let pendingExcludedCount = 0;

    const STATUS_KEYS = {
        NOT_IMPORTED: 'gl.comparison.status.NOT_IMPORTED',
        INCOMPLETE: 'gl.comparison.status.INCOMPLETE',
        NO_DIFF: 'gl.comparison.status.NO_DIFF',
        DIFF: 'gl.comparison.status.DIFF',
        AGREED: 'gl.comparison.status.AGREED',
        RECHECK: 'gl.comparison.status.RECHECK'
    };
    const REPORT_TYPE_KEYS = {
        BS: 'gl.comparison.reportType.BS',
        PL: 'gl.comparison.reportType.PL'
    };
    const REASON_KEYS = {
        DATE_BASIS: 'gl.comparison.reason.DATE_BASIS',
        TAX_CALC: 'gl.comparison.reason.TAX_CALC',
        LOCAL_MISSING: 'gl.comparison.reason.LOCAL_MISSING',
        FREEE_MISSING: 'gl.comparison.reason.FREEE_MISSING',
        LOCAL_BUG: 'gl.comparison.reason.LOCAL_BUG',
        FREEE_INPUT_ERROR: 'gl.comparison.reason.FREEE_INPUT_ERROR'
    };

    function t(key) {
        const args = Array.prototype.slice.call(arguments, 1);
        if (window.SES && SES.i18n && typeof SES.i18n.t === 'function') {
            return SES.i18n.t.apply(null, [key].concat(args));
        }
        // SES が無いときは末尾の文字列（fallback）をそのまま返す
        const fallback = args[args.length - 1];
        return typeof fallback === 'string' ? fallback : key;
    }

    function month() {
        return $('#cmpMonth').val();
    }

    function statusLabel(status) {
        return STATUS_KEYS[status] ? t(STATUS_KEYS[status], status) : status;
    }

    function reasonOptions(selected) {
        let html = '<option value=""></option>';
        Object.keys(REASON_KEYS).forEach(function (code) {
            html += '<option value="' + code + '"' + (code === selected ? ' selected' : '') + '>'
                + GL.esc(t(REASON_KEYS[code], code)) + '</option>';
        });
        return html;
    }

    function reasonDraftKey(targetType, targetKey) {
        return entityId + '|' + month() + '|' + targetType + '|' + targetKey;
    }

    function unmappedDraftKey(u) {
        return entityId + '|' + (u.freeeAccountItemId || '') + '|' + u.freeeAccountName;
    }

    function reasonCell(targetType, targetKey, reasonCode, memo, reasonEffective) {
        // 入力中の未保存の値があれば、保存済みの値よりそちらを表示する
        const draft = reasonDrafts[reasonDraftKey(targetType, targetKey)];
        const shownCode = draft ? draft.code : reasonCode;
        const shownMemo = draft ? draft.memo : memo;
        const stale = reasonCode && !reasonEffective
            ? '<div class="text-danger small">' + GL.esc(t('gl.comparison.reasonStale', '数値が変わったため、理由を付け直してください')) + '</div>'
            : '';
        // 入力を始めた後に、ほかの人が同じ行を保存していたら、その内容を見せる（#1866）
        const changedByOther = draft && (draft.shownCode !== (reasonCode || '') || draft.shownMemo !== (memo || ''))
            ? '<div class="text-danger small">' + GL.esc(t('gl.comparison.reasonSavedByOther', '保存済みの内容（ほかの人が更新）')) + ': '
                + GL.esc(reasonCode ? t(REASON_KEYS[reasonCode], reasonCode) : '-') + (memo ? ' / ' + GL.esc(memo) : '') + '</div>'
            : '';
        return '<div class="d-flex gap-1">'
            + '<select class="form-select form-select-sm cmp-reason-code" style="min-width:150px">'
            + reasonOptions(shownCode) + '</select>'
            + '<input type="text" class="form-control form-control-sm cmp-reason-memo" maxlength="1000" value="'
            + GL.esc(shownMemo || '') + '" placeholder="' + GL.esc(t('gl.comparison.memo', 'メモ')) + '">'
            + '<button type="button" data-gl-write class="btn btn-sm btn-outline-primary text-nowrap cmp-save-reason"'
            + ' data-target-type="' + targetType + '" data-target-key="' + GL.esc(targetKey) + '"'
            + ' data-shown-code="' + GL.esc(reasonCode || '') + '" data-shown-memo="' + GL.esc(memo || '') + '">'
            + GL.esc(t('gl.comparison.saveReason', '理由を保存')) + '</button></div>' + stale + changedByOther;
    }

    /* その科目の区分（BS / PL）の freee 試算表を取り込んであるか。未取込なら差額は出さない（#1728） */
    function isImported(row) {
        if (!view.snapshotImported) return false;
        const types = view.snapshotTypes;
        if (!Array.isArray(types) || !types.length || !row.category) return true;
        const type = ['ASSET', 'LIABILITY', 'EQUITY'].indexOf(row.category) >= 0 ? 'BS' : 'PL';
        return types.some(function (st) { return st.reportType === type; });
    }

    function amountsCells(local, freee, diff, imported) {
        function cell(l, f, d) {
            const cls = imported && Number(d) !== 0 ? ' text-danger fw-bold' : '';
            return '<td class="text-end"><div>' + GL.yen(l) + '</div>'
                + '<div class="text-muted small">' + (imported ? GL.yen(f) : '—') + '</div>'
                + '<div class="small' + cls + '">' + (imported ? GL.yen(d) : '—') + '</div></td>';
        }
        const names = '<td class="small text-nowrap"><div>' + GL.esc(t('gl.comparison.line.local', '自社')) + '</div>'
            + '<div class="text-muted">freee</div><div>' + GL.esc(t('gl.comparison.line.diff', '差額')) + '</div></td>';
        return names + cell(local.opening, freee.opening, diff.opening)
            + cell(local.debit, freee.debit, diff.debit)
            + cell(local.credit, freee.credit, diff.credit)
            + cell(local.closing, freee.closing, diff.closing);
    }

    function accountOptions(selectedId) {
        // 先頭に空の選択肢を置く。無いと先頭の科目が選択済みになり、
        // 選ばずに「対応を追加」を押すと先頭の科目に対応付けられてしまう。
        const empty = '<option value=""' + (selectedId ? '' : ' selected') + '>'
            + GL.esc(t('common.select', '選択してください')) + '</option>';
        return empty + accounts.map(function (a) {
            return '<option value="' + a.id + '"' + (String(a.id) === String(selectedId) ? ' selected' : '') + '>'
                + GL.esc(a.code + ' ' + a.name) + '</option>';
        }).join('');
    }

    // 画面から消えた対象（差が解消した・対応が付いた）の退避は捨てる
    function pruneDrafts() {
        const journal = view.journal || {};
        const targets = {};
        (view.rows || []).forEach(function (r) {
            if (r.hasDiff) targets['ACCOUNT|' + r.glAccountId] = true;
        });
        (journal.freeeOnly || []).forEach(function (l) { targets['JOURNAL_FREEE|' + l.targetKey] = true; });
        (journal.localOnly || []).forEach(function (l) { targets['JOURNAL_LOCAL|' + l.targetKey] = true; });
        const prefix = entityId + '|' + month() + '|';
        Object.keys(reasonDrafts).forEach(function (key) {
            if (key.indexOf(prefix) === 0 && !targets[key.slice(prefix.length)]) {
                delete reasonDrafts[key];
            }
        });
        const unmapped = {};
        (view.unmappedAccounts || []).forEach(function (u) { unmapped[unmappedDraftKey(u)] = true; });
        Object.keys(unmappedDrafts).forEach(function (key) {
            if (key.indexOf(entityId + '|') === 0 && !unmapped[key]) {
                delete unmappedDrafts[key];
            }
        });
    }

    function render() {
        if (!view) return;
        pruneDrafts();
        const banner = $('#cmpStatusBanner')
            .removeClass('alert-secondary alert-success alert-warning alert-danger');
        let bannerClass = 'alert-secondary';
        if (view.status === 'AGREED' || view.status === 'NO_DIFF') bannerClass = 'alert-success';
        else if (view.status === 'RECHECK' || view.status === 'DIFF') bannerClass = 'alert-danger';
        else if (view.status === 'INCOMPLETE') bannerClass = 'alert-warning';
        let bannerHtml = '<strong>' + GL.esc(t('gl.comparison.status', '状態')) + ': '
            + GL.esc(statusLabel(view.status)) + '</strong>'
            + ' / ' + GL.esc(t('gl.comparison.unexplained', '理由の無い差')) + ': '
            + GL.esc(view.unexplainedDiffCount);
        if (view.agreedAt) {
            bannerHtml += ' / ' + GL.esc(t('gl.comparison.agreedAt', '一致の記録')) + ': '
                + GL.esc(String(view.agreedAt).replace('T', ' ').slice(0, 16));
        }
        banner.addClass(bannerClass).html(bannerHtml);
        $('#cmpAgree').prop('disabled', !view.canAgree);

        const info = $('#cmpSnapshotInfo').empty();
        const snapshotTypes = view.snapshotTypes || [];
        const hasBoth = view.bothTypesImported !== undefined
            ? view.bothTypesImported
            : (snapshotTypes.some(function (st) { return st.reportType === 'BS'; })
                && snapshotTypes.some(function (st) { return st.reportType === 'PL'; }));
        if (!view.snapshotImported) {
            info.text(t('gl.comparison.snapshotNone', 'この月のfreee試算表はまだ取り込まれていません。'));
        } else {
            let text = t('gl.comparison.snapshot', '取込値') + ': ' + view.snapshotSource + ' / '
                + String(view.snapshotFetchedAt).replace('T', ' ').slice(0, 19);
            if (!view.upToDate) {
                text += ' / ' + t('gl.comparison.notUpToDate',
                    'freeeの集計が最新ではないため、「差なし」とは判定しません。時間を空けて取り直してください。');
                if (view.upToDateReasons) text += ' (' + view.upToDateReasons + ')';
            } else if (!hasBoth) {
                text += ' / ' + t('gl.comparison.incompleteReportTypes',
                    'BSとPLの両方がそろうまで比較は未完了です。未取込の区分を取り込むか、行が無い場合は「0件として記録」してください。');
            } else {
                text += ' / ' + t('gl.comparison.upToDate', '集計は最新です');
            }
            info.text(text);
        }
        // 区分（BS / PL）ごとの取込日時・0件記録。片方だけ取り込み直したとき、
        // もう片方が前の取込から引き継いだ古い値だと分かるようにする。
        const typeLines = ['BS', 'PL'].map(function (type) {
            const label = t(REPORT_TYPE_KEYS[type], type);
            const found = snapshotTypes.filter(function (st) {
                return st.reportType === type;
            })[0];
            let line;
            if (!found) {
                line = label + ': ' + t('gl.comparison.snapshotTypeNotImported', '未取込');
            } else {
                line = label + ': ' + found.source + ' / '
                    + String(found.fetchedAt).replace('T', ' ').slice(0, 19);
                if (found.rowCount === 0) {
                    line += ' / ' + t('gl.comparison.snapshotEmptyRows', '0件');
                }
                if (!found.upToDate) {
                    line += ' / ' + t('gl.comparison.snapshotNotUpToDate', '集計途中');
                }
                if (found.carried) {
                    line += ' / ' + t('gl.comparison.snapshotCarried',
                        '引き継いだ区分です（今回の取込より前の値です。取り込み直すと最新になります）');
                }
            }
            // 取込済みの値や集計途中のAPI取込を誤って0件で置き換えないよう、未取込の区分にだけ出す
            const showEmptyBtn = !found;
            const btn = showEmptyBtn
                ? ' <button type="button" data-gl-write class="btn btn-outline-secondary btn-sm py-0 px-2 ms-2 cmp-record-empty"'
                    + ' data-report-type="' + type + '">'
                    + GL.esc(t('gl.comparison.recordEmpty', '0件として記録')) + '</button>'
                : '';
            return '<div class="d-flex flex-wrap align-items-center gap-1 mt-2"><span>' + GL.esc(line) + '</span>' + btn + '</div>';
        });
        info.html(GL.esc(info.text()) + typeLines.join(''));

        const unmapped = view.unmappedAccounts || [];
        attachFreeeAccountSuggest(unmapped);
        $('#cmpUnmappedCard').toggleClass('d-none', unmapped.length === 0);
        $('#cmpUnmappedBody').html(unmapped.map(function (u, i) {
            return '<tr><td>' + GL.esc(u.freeeAccountName)
                + (u.freeeAccountItemId ? ' <span class="text-muted small">#' + GL.esc(u.freeeAccountItemId) + '</span>' : '')
                + ' <span class="badge bg-secondary">'
                + GL.esc(REPORT_TYPE_KEYS[u.reportType] ? t(REPORT_TYPE_KEYS[u.reportType], u.reportType) : u.reportType)
                + '</span></td>'
                + '<td class="text-end">' + GL.yen(u.freee.opening) + '</td>'
                + '<td class="text-end">' + GL.yen(u.freee.debit) + '</td>'
                + '<td class="text-end">' + GL.yen(u.freee.credit) + '</td>'
                + '<td class="text-end">' + GL.yen(u.freee.closing) + '</td>'
                + '<td><select class="form-select form-select-sm cmp-unmapped-account" data-index="' + i + '">'
                + accountOptions(unmappedDrafts[unmappedDraftKey(u)] || null) + '</select></td>'
                + '<td><button type="button" data-gl-write class="btn btn-sm btn-outline-primary text-nowrap cmp-map-unmapped" data-index="' + i + '">'
                + GL.esc(t('gl.comparison.mappingAdd', '対応を追加')) + '</button></td></tr>';
        }).join(''));

        const onlyDiff = $('#cmpOnlyDiff').is(':checked');
        const rows = (view.rows || []).filter(function (r) { return !onlyDiff || r.hasDiff; });
        $('#cmpBody').html(rows.map(function (r) {
            const localLink = GL.canOpenMenu('general-ledger')
                ? '<a href="' + GL.esc(r.localJournalPath) + '">' + GL.esc(t('gl.comparison.localJournal', '自社仕訳')) + '</a>'
                : GL.esc(t('gl.comparison.localJournal', '自社仕訳'));
            const freeeLink = '<a href="' + GL.esc(r.freeeJournalPath) + '">'
                + GL.esc(t('gl.comparison.freeeJournal', 'freee仕訳')) + '</a>';
            const imported = isImported(r);
            return '<tr' + (r.hasDiff && imported ? ' class="table-warning"' : '') + '>'
                + '<td>' + GL.esc(r.glAccountCode + ' ' + r.glAccountName)
                + '<div class="small">' + localLink + ' / ' + freeeLink + '</div></td>'
                + '<td>' + GL.esc((r.freeeAccountNames || []).join(', ')) + '</td>'
                + amountsCells(r.local, r.freee, r.diff, imported)
                + '<td>' + (r.hasDiff && imported
                    ? reasonCell('ACCOUNT', r.glAccountId, r.reasonCode, r.memo, r.reasonEffective)
                    : '') + '</td></tr>';
        }).join(''));

        const journal = view.journal || {};
        let journalText = journal.imported
            ? t('gl.comparison.matched', '対応した明細') + ': ' + journal.matchedCount
                + ' / ' + String(journal.fetchedAt).replace('T', ' ').slice(0, 19)
            : t('gl.comparison.journalNone', 'freee仕訳帳CSVはまだ取り込まれていません。');
        const excludedCount = journal.excludedOutOfMonthCount || pendingExcludedCount;
        pendingExcludedCount = 0;
        if (excludedCount > 0) {
            journalText += ' / ' + t('gl.comparison.journalExcludedOutOfMonth', [excludedCount],
                '対象月以外の行 {0} 件は取り込みませんでした。');
        }
        $('#cmpJournalInfo').text(journalText);
        function journalRows(lines, targetType, freeeSide) {
            return (lines || []).map(function (l) {
                const name = freeeSide
                    ? (l.freeeAccountName + (l.accountName ? ' → ' + l.accountName : ''))
                    : ((l.glAccountCode || '') + ' ' + (l.accountName || ''));
                return '<tr><td>' + GL.esc(l.transactionDate) + '</td>'
                    + '<td>' + GL.esc(l.side === 'DEBIT'
                        ? t('gl.comparison.debit', '借方') : t('gl.comparison.credit', '貸方')) + '</td>'
                    + '<td>' + GL.esc(name) + '</td>'
                    + '<td class="text-end">' + GL.yen(l.amount) + '</td>'
                    + '<td>' + GL.esc(l.summary || '') + '</td>'
                    + '<td>' + reasonCell(targetType, l.targetKey, l.reasonCode, l.memo, l.reasonEffective) + '</td></tr>';
            }).join('');
        }
        $('#cmpFreeeOnlyBody').html(journalRows(journal.freeeOnly, 'JOURNAL_FREEE', true));
        $('#cmpLocalOnlyBody').html(journalRows(journal.localOnly, 'JOURNAL_LOCAL', false));

        // 差行の「freee仕訳」リンクで開いた科目の取込済み freee 明細（対応済みを含む、GL-39）
        const accountLines = journal.accountLines;
        if (!accountLines) {
            $('#cmpAccountLines').html('');
        } else {
            const heading = t('gl.comparison.freeeJournalForAccount', 'この科目のfreee明細（取込済み仕訳帳）')
                + ': ' + (journal.accountCode || '') + ' ' + (journal.accountName || '');
            $('#cmpAccountLines').html(
                '<h6 class="small fw-bold">' + GL.esc(heading) + '</h6>'
                + '<div class="table-responsive mb-3"><table class="table table-sm mb-0"><thead><tr>'
                + '<th>' + GL.esc(t('gl.comparison.date', '取引日')) + '</th>'
                + '<th>' + GL.esc(t('gl.comparison.side', '借貸')) + '</th>'
                + '<th>' + GL.esc(t('gl.comparison.freeeAccount', 'freee科目')) + '</th>'
                + '<th class="text-end">' + GL.esc(t('gl.comparison.amount', '金額')) + '</th>'
                + '<th>' + GL.esc(t('gl.comparison.summary', '摘要')) + '</th>'
                + '<th></th></tr></thead><tbody>'
                + accountLines.map(function (l) {
                    const name = l.freeeAccountName + (l.accountName ? ' → ' + l.accountName : '');
                    const badge = l.matched
                        ? '<span class="badge bg-success">'
                            + GL.esc(t('gl.comparison.matchedLine', '本システムと対応済み')) + '</span>'
                        : '<span class="badge bg-warning text-dark">'
                            + GL.esc(t('gl.comparison.unmatchedLine', '片方のみ')) + '</span>';
                    return '<tr><td>' + GL.esc(l.transactionDate) + '</td>'
                        + '<td>' + GL.esc(l.side === 'DEBIT'
                            ? t('gl.comparison.debit', '借方') : t('gl.comparison.credit', '貸方')) + '</td>'
                        + '<td>' + GL.esc(name) + '</td>'
                        + '<td class="text-end">' + GL.yen(l.amount) + '</td>'
                        + '<td>' + GL.esc(l.summary || '') + '</td>'
                        + '<td>' + badge + '</td></tr>';
                }).join('')
                + '</tbody></table></div>');
        }
    }

    /**
     * 科目対応の追加フォームのfreee科目名に、未対応科目の候補を出す（#1746）。
     * 候補を選ぶとfreee側のID（hidden）も決まる。候補に無い名前へ書き換えたら
     * 古いIDを残さず、IDなし（科目名だけ）の登録に戻す。
     */
    function attachFreeeAccountSuggest(unmapped) {
        const input = document.getElementById('cmpMapFreeeName');
        if (!input || !window.SES || !SES.autocomplete
                || typeof SES.autocomplete.attach !== 'function') return;
        const items = (unmapped || [])
            .filter(function (u) { return u.freeeAccountName; })
            .map(function (u) { return { id: u.freeeAccountItemId, value: u.freeeAccountName }; });
        SES.autocomplete.attach(input, {
            items: items,
            onSelect: function (item) {
                $('#cmpMapFreeeId').val(item.id == null ? '' : item.id);
                input.value = item.value;
            }
        });
    }

    $('#cmpMapFreeeName').on('input', function () {
        // 候補で選んだ科目名と違う文字になったら、対応するIDはもう当てにならない
        const selectedId = $('#cmpMapFreeeId').val();
        if (!selectedId) return;
        const typed = $(this).val();
        const stillMatches = ((view && view.unmappedAccounts) || []).some(function (u) {
            return String(u.freeeAccountItemId) === String(selectedId)
                && u.freeeAccountName === typed;
        });
        if (!stillMatches) $('#cmpMapFreeeId').val('');
    });

    function loadAccounts() {
        return GL.api('/api/general-ledger/accounts?legalEntityId=' + entityId + '&includeDisabled=true')
            .then(function (list) {
                accounts = list || [];
                $('#cmpMapAccount').html(accountOptions(null));
            });
    }

    function loadMappings() {
        return GL.api('/api/general-ledger/comparison/mappings?legalEntityId=' + entityId)
            .then(function (list) {
                $('#cmpMappingBody').html((list || []).map(function (m) {
                    return '<tr><td>' + GL.esc(m.freeeAccountName) + '</td>'
                        + '<td>' + GL.esc(m.freeeAccountItemId || '') + '</td>'
                        + '<td>' + GL.esc((m.glAccountCode || '') + ' ' + (m.glAccountName || '')) + '</td>'
                        + '<td><button type="button" data-gl-write class="btn btn-sm btn-outline-danger cmp-delete-mapping" data-id="' + m.id + '">'
                        + GL.esc(t('gl.comparison.delete', '削除')) + '</button></td></tr>';
                }).join(''));
            });
    }

    function load() {
        if (!entityId || !month()) return $.Deferred().resolve().promise();
        let path = '/api/general-ledger/comparison?legalEntityId=' + entityId
            + '&targetMonth=' + encodeURIComponent(month());
        if (accountId) path += '&accountId=' + encodeURIComponent(accountId);
        return GL.api(path)
            .then(function (data) {
                view = data;
                render();
                return loadMappings();
            }).fail(GL.notifyError);
    }

    // 取込・一致・理由保存の応答を表示する。accountId 絞り込み中は応答に
    // 科目明細（accountLines）が入らないため、取り直して表示を保つ
    function applyView(data) {
        if (data && data.journal && data.journal.excludedOutOfMonthCount > 0) {
            pendingExcludedCount = data.journal.excludedOutOfMonthCount;
        }
        if (accountId && !(data && data.journal && data.journal.accountLines)) {
            return load();
        }
        view = data;
        render();
        return null;
    }

    function refreshAll() {
        return loadAccounts().then(load);
    }

    function upload(input, path) {
        const file = input.files && input.files[0];
        if (!file) return;
        // 上限（10MB）超過は送る前に理由と分け方を示す（#1664）
        if (file.size > 10 * 1024 * 1024) {
            GL.notifyError({ message: t('error.import.csvTooLarge',
                'CSVファイルが大きすぎます（10MBまで）。期間や対象を分けて、10MB以内のCSVで取り込んでください。') });
            input.value = '';
            return;
        }
        const form = new FormData();
        form.append('legalEntityId', entityId);
        form.append('targetMonth', month());
        form.append('file', file);
        GL.api(path, { method: 'POST', data: form, processData: false, contentType: false })
            .then(function (data) {
                return applyView(data);
            }).then(loadMappings).fail(GL.notifyError)
            .always(function () { input.value = ''; });
    }

    $('#cmpReload').on('click', load);
    $('#cmpMonth').on('change', load);
    $('#cmpOnlyDiff').on('change', render);
    $('#cmpImportApi').on('click', function () {
        GL.api('/api/general-ledger/comparison/import-trial-api', {
            method: 'POST', json: { legalEntityId: entityId, targetMonth: month() }
        }).then(function (data) { return applyView(data); }).then(loadMappings).fail(GL.notifyError);
    });
    $('#cmpTrialCsv').on('change', function () {
        upload(this, '/api/general-ledger/comparison/import-trial-csv');
    });
    $('#cmpJournalCsv').on('change', function () {
        upload(this, '/api/general-ledger/comparison/import-journal-csv');
    });
    $('#cmpAgree').on('click', function () {
        GL.api('/api/general-ledger/comparison/agree', {
            method: 'POST', json: { legalEntityId: entityId, targetMonth: month() }
        }).then(function (data) { return applyView(data); }).fail(GL.notifyError);
    });

    // 入力のたびに退避する。再描画（理由の保存・差だけ表示の切替など）で消えないように
    $(document).on('input change', '.cmp-reason-code, .cmp-reason-memo', function () {
        const $cell = $(this).closest('td');
        const $button = $cell.find('.cmp-save-reason');
        const key = reasonDraftKey($button.data('target-type'), String($button.data('target-key')));
        const draft = reasonDrafts[key];
        reasonDrafts[key] = {
            shownCode: draft ? draft.shownCode : String($button.attr('data-shown-code') || ''),
            shownMemo: draft ? draft.shownMemo : String($button.attr('data-shown-memo') || ''),
            code: $cell.find('.cmp-reason-code').val(),
            memo: $cell.find('.cmp-reason-memo').val()
        };
    });

    $(document).on('change', '.cmp-unmapped-account', function () {
        const u = (view && view.unmappedAccounts || [])[Number($(this).data('index'))];
        if (u) unmappedDrafts[unmappedDraftKey(u)] = $(this).val();
    });

    $(document).on('click', '.cmp-record-empty', function () {
        const reportType = $(this).data('report-type');
        GL.api('/api/general-ledger/comparison/import-trial-empty', {
            method: 'POST',
            json: { legalEntityId: entityId, targetMonth: month(), reportType: reportType }
        }).then(function (data) { return applyView(data); }).then(loadMappings).fail(GL.notifyError);
    });

    $(document).on('click', '.cmp-save-reason', function () {
        const $cell = $(this).closest('td');
        const targetType = $(this).data('target-type');
        const targetKey = String($(this).data('target-key'));
        GL.api('/api/general-ledger/comparison/reasons', {
            method: 'POST',
            json: {
                legalEntityId: entityId,
                targetMonth: month(),
                targetType: targetType,
                targetKey: targetKey,
                reasonCode: $cell.find('.cmp-reason-code').val(),
                memo: $cell.find('.cmp-reason-memo').val(),
                shownReasonCode: String($(this).attr('data-shown-code') || ''),
                shownMemo: String($(this).attr('data-shown-memo') || '')
            }
        }).then(function (data) {
            // 保存した行はサーバーの値を表示する。他の行の未保存の入力は退避から戻る
            delete reasonDrafts[reasonDraftKey(targetType, targetKey)];
            return applyView(data);
        }).fail(function (err) {
            GL.notifyError(err);
            // ほかの人の保存があった時は読み直す。入力中の値は残し、保存済みの内容を並べて見せる
            if (err && err.status === 409) load();
        });
    });

    $(document).on('click', '.cmp-map-unmapped', function () {
        const u = (view.unmappedAccounts || [])[Number($(this).data('index'))];
        const selectedAccountId = $('.cmp-unmapped-account[data-index="' + $(this).data('index') + '"]').val();
        if (!u || !selectedAccountId) return;
        GL.api('/api/general-ledger/comparison/mappings', {
            method: 'POST',
            json: {
                legalEntityId: entityId,
                freeeAccountItemId: u.freeeAccountItemId,
                freeeAccountName: u.freeeAccountName,
                glAccountId: Number(selectedAccountId)
            }
        }).then(function () {
            delete unmappedDrafts[unmappedDraftKey(u)];
            return load();
        }).fail(GL.notifyError);
    });

    $(document).on('click', '.cmp-delete-mapping', function () {
        const mappingId = $(this).data('id');
        const cells = $(this).closest('tr').find('td');
        const label = [cells.eq(0).text().trim(), cells.eq(2).text().trim()]
            .filter(function (v) { return v; }).join(' → ');
        SES.util.confirm(
            SES.i18n.t('gl.comparison.mappingDeleteConfirm', [label],
                '科目対応「' + label + '」を削除しますか？'),
            function () {
                GL.api('/api/general-ledger/comparison/mappings/' + mappingId, { method: 'DELETE' })
                    .then(load).fail(GL.notifyError);
            },
            { title: SES.i18n.t('common.deleteConfirmTitle', '削除確認'),
              confirmButtonText: SES.i18n.t('common.delete', '削除'),
              confirmButtonColor: '#dc3545' });
    });

    $('#cmpMappingForm').on('submit', function (e) {
        e.preventDefault();
        const accountId = $('#cmpMapAccount').val();
        // 自社科目が未選択なら保存しない（先頭の科目に誤って対応付けない）
        if (!accountId) return;
        const freeeId = $('#cmpMapFreeeId').val();
        GL.api('/api/general-ledger/comparison/mappings', {
            method: 'POST',
            json: {
                legalEntityId: entityId,
                freeeAccountItemId: freeeId ? Number(freeeId) : null,
                freeeAccountName: $('#cmpMapFreeeName').val(),
                glAccountId: Number(accountId)
            }
        }).then(function () {
            $('#cmpMapFreeeName').val('');
            $('#cmpMapFreeeId').val('');
            return load();
        }).fail(GL.notifyError);
    });

    if (initialQuery.get('legalEntityId')) {
        window.sessionStorage.setItem('gl_legal_entity_id', initialQuery.get('legalEntityId'));
    }
    $('#cmpMonth').val(initialQuery.get('targetMonth') || GL.currentMonth());

    GL.loadLegalEntities('#glLegalEntitySelect', function (id) {
        entityId = id;
        // 法人を変えたら前の法人の科目名・hidden IDを持ち越さない
        $('#cmpMapFreeeName').val('');
        $('#cmpMapFreeeId').val('');
        refreshAll();
    }).then(function (id) {
        entityId = id;
        return refreshAll();
    }).fail(GL.notifyError);
});
