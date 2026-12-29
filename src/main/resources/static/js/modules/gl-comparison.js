/* freeeとの月次比較（#1574 比較部分） */
$(function () {
    'use strict';

    let entityId = null;
    let accounts = [];
    let view = null;

    const STATUS_KEYS = {
        NOT_IMPORTED: 'gl.comparison.status.NOT_IMPORTED',
        INCOMPLETE: 'gl.comparison.status.INCOMPLETE',
        NO_DIFF: 'gl.comparison.status.NO_DIFF',
        DIFF: 'gl.comparison.status.DIFF',
        AGREED: 'gl.comparison.status.AGREED',
        RECHECK: 'gl.comparison.status.RECHECK'
    };
    const REASON_KEYS = {
        DATE_BASIS: 'gl.comparison.reason.DATE_BASIS',
        TAX_CALC: 'gl.comparison.reason.TAX_CALC',
        LOCAL_MISSING: 'gl.comparison.reason.LOCAL_MISSING',
        FREEE_MISSING: 'gl.comparison.reason.FREEE_MISSING',
        LOCAL_BUG: 'gl.comparison.reason.LOCAL_BUG',
        FREEE_INPUT_ERROR: 'gl.comparison.reason.FREEE_INPUT_ERROR'
    };

    function t(key, fallback) {
        return (window.SES && SES.i18n && typeof SES.i18n.t === 'function')
            ? SES.i18n.t(key, fallback) : fallback;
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

    function reasonCell(targetType, targetKey, reasonCode, memo, reasonEffective) {
        const stale = reasonCode && !reasonEffective
            ? '<div class="text-danger small">' + GL.esc(t('gl.comparison.reasonStale', '数値が変わったため、理由を付け直してください')) + '</div>'
            : '';
        return '<div class="d-flex gap-1">'
            + '<select class="form-select form-select-sm cmp-reason-code" style="min-width:150px">'
            + reasonOptions(reasonCode) + '</select>'
            + '<input type="text" class="form-control form-control-sm cmp-reason-memo" maxlength="1000" value="'
            + GL.esc(memo || '') + '" placeholder="' + GL.esc(t('gl.comparison.memo', 'メモ')) + '">'
            + '<button type="button" class="btn btn-sm btn-outline-primary text-nowrap cmp-save-reason"'
            + ' data-target-type="' + targetType + '" data-target-key="' + GL.esc(targetKey) + '">'
            + GL.esc(t('gl.comparison.saveReason', '理由を保存')) + '</button></div>' + stale;
    }

    function amountsCells(local, freee, diff) {
        function cell(l, f, d) {
            const cls = Number(d) !== 0 ? ' text-danger fw-bold' : '';
            return '<td class="text-end"><div>' + GL.yen(l) + '</div>'
                + '<div class="text-muted small">' + GL.yen(f) + '</div>'
                + '<div class="small' + cls + '">' + GL.yen(d) + '</div></td>';
        }
        return cell(local.opening, freee.opening, diff.opening)
            + cell(local.debit, freee.debit, diff.debit)
            + cell(local.credit, freee.credit, diff.credit)
            + cell(local.closing, freee.closing, diff.closing);
    }

    function accountOptions(selectedId) {
        return accounts.map(function (a) {
            return '<option value="' + a.id + '"' + (String(a.id) === String(selectedId) ? ' selected' : '') + '>'
                + GL.esc(a.code + ' ' + a.name) + '</option>';
        }).join('');
    }

    function render() {
        if (!view) return;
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
        if (!view.snapshotImported) {
            info.text(t('gl.comparison.snapshotNone', 'この月のfreee試算表はまだ取り込まれていません。'));
        } else {
            let text = t('gl.comparison.snapshot', '取込値') + ': ' + view.snapshotSource + ' / '
                + String(view.snapshotFetchedAt).replace('T', ' ').slice(0, 19);
            if (view.upToDate) {
                text += ' / ' + t('gl.comparison.upToDate', '集計は最新です');
            } else {
                text += ' / ' + t('gl.comparison.notUpToDate',
                    'freeeの集計が最新ではないため、「差なし」とは判定しません。時間を空けて取り直してください。');
                if (view.upToDateReasons) text += ' (' + view.upToDateReasons + ')';
            }
            info.text(text);
        }

        const unmapped = view.unmappedAccounts || [];
        $('#cmpUnmappedCard').toggleClass('d-none', unmapped.length === 0);
        $('#cmpUnmappedBody').html(unmapped.map(function (u, i) {
            return '<tr><td>' + GL.esc(u.freeeAccountName)
                + (u.freeeAccountItemId ? ' <span class="text-muted small">#' + GL.esc(u.freeeAccountItemId) + '</span>' : '')
                + ' <span class="badge bg-secondary">' + GL.esc(u.reportType) + '</span></td>'
                + '<td class="text-end">' + GL.yen(u.freee.opening) + '</td>'
                + '<td class="text-end">' + GL.yen(u.freee.debit) + '</td>'
                + '<td class="text-end">' + GL.yen(u.freee.credit) + '</td>'
                + '<td class="text-end">' + GL.yen(u.freee.closing) + '</td>'
                + '<td><select class="form-select form-select-sm cmp-unmapped-account" data-index="' + i + '">'
                + accountOptions(null) + '</select></td>'
                + '<td><button type="button" class="btn btn-sm btn-outline-primary text-nowrap cmp-map-unmapped" data-index="' + i + '">'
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
            return '<tr' + (r.hasDiff ? ' class="table-warning"' : '') + '>'
                + '<td>' + GL.esc(r.glAccountCode + ' ' + r.glAccountName)
                + '<div class="small">' + localLink + ' / ' + freeeLink + '</div></td>'
                + '<td>' + GL.esc((r.freeeAccountNames || []).join(', ')) + '</td>'
                + amountsCells(r.local, r.freee, r.diff)
                + '<td>' + (r.hasDiff
                    ? reasonCell('ACCOUNT', r.glAccountId, r.reasonCode, r.memo, r.reasonEffective)
                    : '') + '</td></tr>';
        }).join(''));

        const journal = view.journal || {};
        $('#cmpJournalInfo').text(journal.imported
            ? t('gl.comparison.matched', '対応した明細') + ': ' + journal.matchedCount
                + ' / ' + String(journal.fetchedAt).replace('T', ' ').slice(0, 19)
            : t('gl.comparison.journalNone', 'freee仕訳帳CSVはまだ取り込まれていません。'));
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
                    + '<td>' + reasonCell(targetType, l.id, l.reasonCode, l.memo, l.reasonEffective) + '</td></tr>';
            }).join('');
        }
        $('#cmpFreeeOnlyBody').html(journalRows(journal.freeeOnly, 'JOURNAL_FREEE', true));
        $('#cmpLocalOnlyBody').html(journalRows(journal.localOnly, 'JOURNAL_LOCAL', false));
    }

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
                        + '<td><button type="button" class="btn btn-sm btn-outline-danger cmp-delete-mapping" data-id="' + m.id + '">'
                        + GL.esc(t('gl.comparison.delete', '削除')) + '</button></td></tr>';
                }).join(''));
            });
    }

    function load() {
        if (!entityId || !month()) return $.Deferred().resolve().promise();
        return GL.api('/api/general-ledger/comparison?legalEntityId=' + entityId
            + '&targetMonth=' + encodeURIComponent(month()))
            .then(function (data) {
                view = data;
                render();
                return loadMappings();
            }).fail(GL.notifyError);
    }

    function refreshAll() {
        return loadAccounts().then(load);
    }

    function upload(input, path) {
        const file = input.files && input.files[0];
        if (!file) return;
        const form = new FormData();
        form.append('legalEntityId', entityId);
        form.append('targetMonth', month());
        form.append('file', file);
        GL.api(path, { method: 'POST', data: form, processData: false, contentType: false })
            .then(function (data) {
                view = data;
                render();
                return loadMappings();
            }).fail(GL.notifyError)
            .always(function () { input.value = ''; });
    }

    $('#cmpReload').on('click', load);
    $('#cmpMonth').on('change', load);
    $('#cmpOnlyDiff').on('change', render);
    $('#cmpImportApi').on('click', function () {
        GL.api('/api/general-ledger/comparison/import-trial-api', {
            method: 'POST', json: { legalEntityId: entityId, targetMonth: month() }
        }).then(function (data) { view = data; render(); return loadMappings(); }).fail(GL.notifyError);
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
        }).then(function (data) { view = data; render(); }).fail(GL.notifyError);
    });

    $(document).on('click', '.cmp-save-reason', function () {
        const $cell = $(this).closest('td');
        GL.api('/api/general-ledger/comparison/reasons', {
            method: 'POST',
            json: {
                legalEntityId: entityId,
                targetMonth: month(),
                targetType: $(this).data('target-type'),
                targetKey: String($(this).data('target-key')),
                reasonCode: $cell.find('.cmp-reason-code').val(),
                memo: $cell.find('.cmp-reason-memo').val()
            }
        }).then(function (data) { view = data; render(); }).fail(GL.notifyError);
    });

    $(document).on('click', '.cmp-map-unmapped', function () {
        const u = (view.unmappedAccounts || [])[Number($(this).data('index'))];
        const accountId = $('.cmp-unmapped-account[data-index="' + $(this).data('index') + '"]').val();
        if (!u || !accountId) return;
        GL.api('/api/general-ledger/comparison/mappings', {
            method: 'POST',
            json: {
                legalEntityId: entityId,
                freeeAccountItemId: u.freeeAccountItemId,
                freeeAccountName: u.freeeAccountName,
                glAccountId: Number(accountId)
            }
        }).then(load).fail(GL.notifyError);
    });

    $(document).on('click', '.cmp-delete-mapping', function () {
        GL.api('/api/general-ledger/comparison/mappings/' + $(this).data('id'), { method: 'DELETE' })
            .then(load).fail(GL.notifyError);
    });

    $('#cmpMappingForm').on('submit', function (e) {
        e.preventDefault();
        const freeeId = $('#cmpMapFreeeId').val();
        GL.api('/api/general-ledger/comparison/mappings', {
            method: 'POST',
            json: {
                legalEntityId: entityId,
                freeeAccountItemId: freeeId ? Number(freeeId) : null,
                freeeAccountName: $('#cmpMapFreeeName').val(),
                glAccountId: Number($('#cmpMapAccount').val())
            }
        }).then(function () {
            $('#cmpMapFreeeName').val('');
            $('#cmpMapFreeeId').val('');
            return load();
        }).fail(GL.notifyError);
    });

    const query = new URLSearchParams(window.location.search);
    if (query.get('legalEntityId')) {
        window.sessionStorage.setItem('gl_legal_entity_id', query.get('legalEntityId'));
    }
    $('#cmpMonth').val(query.get('targetMonth') || GL.currentMonth());

    GL.loadLegalEntities('#glLegalEntitySelect', function (id) {
        entityId = id;
        refreshAll();
    }).then(function (id) {
        entityId = id;
        return refreshAll();
    }).fail(GL.notifyError);
});
