/* 会計帳簿: 書類・調査用出力・期ごとの保存（#1579） */
$(function () {
    'use strict';

    let entityId = null;

    function t(key, fallback) {
        return SES.i18n.t(key, fallback);
    }

    function dateTime(value) {
        return GL.esc((value || '').replace('T', ' ').slice(0, 19));
    }

    function emptyRow(columns) {
        return '<tr><td colspan="' + columns + '" class="text-center text-muted py-3">'
            + GL.esc(t('gl.audit.none', 'ありません')) + '</td></tr>';
    }

    function loadDocuments() {
        GL.api('/api/general-ledger/documents').then(function (list) {
            $('#glDocumentsBody').html(list.map(function (d) {
                return '<tr><td>' + GL.esc(d.title) + '</td><td>' + GL.esc(d.version) + '</td><td>' + GL.esc(d.date) + '</td>'
                    + '<td class="text-nowrap"><button type="button" class="btn btn-sm btn-outline-primary me-1 btn-open-document" data-code="'
                    + GL.esc(d.code) + '">' + GL.esc(t('gl.documents.open', '開く')) + '</button>'
                    + '<a class="btn btn-sm btn-outline-secondary" href="/api/general-ledger/documents/' + encodeURIComponent(d.code) + '/pdf">PDF</a></td></tr>';
            }).join(''));
        }).fail(GL.notifyError);
    }

    function loadOverview() {
        if (!entityId) return;
        const requested = entityId;
        GL.api('/api/general-ledger/audit-exports?legalEntityId=' + requested).then(function (data) {
            if (requested !== entityId) return;
            $('#glArchivePeriodsBody').html(data.periods.map(function (p) {
                const archived = p.archive
                    ? '<span class="badge bg-success">' + GL.esc(t('gl.audit.archived', '保存済み')) + '</span> ' + dateTime(p.archive.exportedAt)
                    : '<span class="badge bg-danger">' + GL.esc(t('gl.audit.missing', '未作成')) + '</span>';
                const action = p.archive
                    ? '<a class="btn btn-sm btn-outline-secondary" href="/api/general-ledger/audit-exports/' + p.archive.id + '/file">ZIP</a>'
                    : '<button type="button" data-gl-write class="btn btn-sm btn-outline-primary btn-archive-period" data-id="' + p.periodId + '">'
                        + GL.esc(t('gl.audit.create', '保存を作る')) + '</button>';
                return '<tr><td>' + GL.esc(p.periodName) + '<div class="small text-muted">' + GL.esc(p.startDate) + ' 〜 ' + GL.esc(p.endDate)
                    + '</div></td><td>' + dateTime(p.finalizedAt) + '</td><td>' + archived + '</td><td>' + GL.esc(p.disposableFrom)
                    + '</td><td>' + action + '</td></tr>';
            }).join('') || emptyRow(5));
            $('#glAuditLogBody').html(data.exports.map(function (x) {
                const kind = x.exportKind === 'PERIOD_ARCHIVE'
                    ? t('gl.audit.kindArchive', '期の確定による保存') : t('gl.audit.kindManual', '画面から出力');
                return '<tr><td class="text-nowrap">' + dateTime(x.exportedAt) + '</td><td>' + GL.esc(x.exportedByName || '') + '</td><td>'
                    + GL.esc(kind) + '</td><td class="text-nowrap">' + GL.esc(x.dateFrom) + ' 〜 ' + GL.esc(x.dateTo) + '</td><td class="text-end">'
                    + GL.yen(x.entryCount) + '</td><td class="text-end">' + GL.yen(x.totalDebit) + '</td><td class="small font-monospace" title="'
                    + GL.esc(x.fileSha256) + '">' + GL.esc((x.fileSha256 || '').slice(0, 12)) + '…</td></tr>';
            }).join('') || emptyRow(7));
        }).fail(GL.notifyError);
    }

    /* 失敗したときにJSONの画面へ移らないよう、fetchで受けてから保存する。 */
    function downloadZip(url, $button) {
        $button.prop('disabled', true);
        fetch(url, { credentials: 'same-origin', headers: { 'X-Requested-With': 'XMLHttpRequest' } }).then(function (res) {
            if (!res.ok || (res.headers.get('Content-Type') || '').indexOf('application/zip') !== 0) {
                return res.json().catch(function () { return {}; }).then(function (body) {
                    throw new Error(body.message || t('gl.audit.failed', '出力できませんでした'));
                });
            }
            const name = /filename\*=UTF-8''([^;]+)/i.exec(res.headers.get('Content-Disposition') || '');
            return res.blob().then(function (blob) {
                const link = document.createElement('a');
                link.href = URL.createObjectURL(blob);
                link.download = name ? decodeURIComponent(name[1]) : 'accounting-books.zip';
                document.body.appendChild(link);
                link.click();
                link.remove();
                setTimeout(function () { URL.revokeObjectURL(link.href); }, 60000);
                GL.notifyOk(t('gl.audit.done', 'ZIPを出力しました'));
                loadOverview();
            });
        }).catch(GL.notifyError).finally(function () {
            $button.prop('disabled', false);
        });
    }

    $('#glDocumentsBody').on('click', '.btn-open-document', function () {
        GL.api('/api/general-ledger/documents/' + encodeURIComponent($(this).data('code'))).then(function (d) {
            $('#glDocumentModalTitle').text(d.title);
            // 見出しはmodalの題と同じなので、本文からは外す。
            $('#glDocumentModalBody').html(DOMPurify.sanitize(marked.parse(d.markdown.replace(/^# .*\n/, ''))));
            $('#glDocumentModalBody table').addClass('table table-sm table-bordered');
            bootstrap.Modal.getOrCreateInstance(document.getElementById('glDocumentModal')).show();
        }).fail(GL.notifyError);
    });

    $('#glAuditExportForm').on('submit', function (e) {
        e.preventDefault();
        if (!GL.requireEntityId(entityId)) return;
        downloadZip('/api/general-ledger/audit-exports/download?legalEntityId=' + entityId
            + '&dateFrom=' + encodeURIComponent($('#glAuditFrom').val())
            + '&dateTo=' + encodeURIComponent($('#glAuditTo').val()), $('#btnGlAuditExport'));
    });

    $('#glArchivePeriodsBody').on('click', '.btn-archive-period', function () {
        const $button = $(this).prop('disabled', true);
        GL.api('/api/general-ledger/audit-exports/archive', { method: 'POST', json: { periodId: $button.data('id') } }).then(function () {
            GL.notifyOk(t('gl.audit.archiveDone', '期の保存を作りました'));
            loadOverview();
        }).fail(function (err) {
            $button.prop('disabled', false);
            GL.notifyError(err);
        });
    });

    $('#glAuditFrom').val(GL.today().slice(0, 5) + '01-01');
    $('#glAuditTo').val(GL.today());
    loadDocuments();
    GL.loadLegalEntities('#glLegalEntitySelect', function (id) {
        entityId = id;
        loadOverview();
    }).then(function (id) {
        entityId = id;
        loadOverview();
    }).fail(GL.notifyError);
});
