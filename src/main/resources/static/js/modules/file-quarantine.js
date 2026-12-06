// 隔離中のファイルの画面（管理者だけ）
(function (window, $) {
    'use strict';

    var PAGE_SIZE = 20;
    /** 1回に送る件数。検査は1件ずつ外部の検査を待つため、少なく分けて送り進み具合を出す。 */
    var CHUNK_SIZE = 5;
    /** 検査がエラーを続けて返した時に止める件数（FileQuarantineService.MAX_CONSECUTIVE_SCAN_ERRORS と同じ。要求をまたいで数える）。 */
    var MAX_CONSECUTIVE_SCAN_ERRORS = 5;
    var currentPage = 1;
    var running = false;
    var stopRequested = false;

    var KIND_KEYS = {
        SKILL_SHEET: 'fileQuarantine.kind.skillSheet',
        PHOTO: 'fileQuarantine.kind.photo',
        PROJECT_EMAIL: 'fileQuarantine.kind.projectEmail',
        BP_EMAIL: 'fileQuarantine.kind.bpEmail',
        CONTRACT_PDF: 'fileQuarantine.kind.contractPdf',
        IMPORT: 'fileQuarantine.kind.importFile'
    };
    var STATUS = {
        WAITING: {key: 'fileQuarantine.status.waiting', style: 'bg-warning text-dark'},
        CHECKING: {key: 'fileQuarantine.status.checking', style: 'bg-info text-dark'},
        UNAVAILABLE: {key: 'fileQuarantine.status.unavailable', style: 'bg-warning text-dark'},
        INFECTED: {key: 'fileQuarantine.status.infected', style: 'bg-danger'},
        REJECTED: {key: 'fileQuarantine.status.rejected', style: 'bg-secondary'}
    };
    var OUTCOME_KEYS = {
        CLEAN: 'fileQuarantine.outcome.clean',
        UNAVAILABLE: 'fileQuarantine.outcome.unavailable',
        ENGINE_UNAVAILABLE: 'fileQuarantine.outcome.engineUnavailable',
        SCAN_ERROR: 'fileQuarantine.outcome.scanError',
        INFECTED: 'fileQuarantine.outcome.infected',
        REJECTED: 'fileQuarantine.outcome.rejected',
        MISSING: 'fileQuarantine.outcome.missing',
        SKIPPED: 'fileQuarantine.outcome.skipped',
        CONFLICT: 'fileQuarantine.outcome.conflict',
        FAILED: 'fileQuarantine.outcome.failed'
    };

    function t(key) {
        return SES.i18n.t(key);
    }

    function esc(value) {
        return SES.escapeHtml(value);
    }

    function errorText(xhr) {
        return (xhr && xhr.responseJSON && xhr.responseJSON.message) || t('common.msg.networkError');
    }

    function dateTime(value) {
        return value ? String(value).replace('T', ' ').substring(0, 16) : '-';
    }

    // ---------- 一覧 ----------

    function loadSummary() {
        $.get('/api/file-quarantine/summary').done(function (res) {
            if (res.code !== 200) { Toast.error(res.message); return; }
            $('#quarantineSummary').text(SES.i18n.t('fileQuarantine.summary',
                [res.data.total, res.data.rescannable, res.data.infected]));
            $('#rescanAll').prop('disabled', running || res.data.rescannable === 0);
        }).fail(function (xhr) { Toast.error(errorText(xhr)); });
    }

    function load(page) {
        currentPage = page || 1;
        $.get('/api/file-quarantine', {
            current: currentPage, size: PAGE_SIZE, status: $('#searchStatus').val(), fileKind: $('#searchKind').val()
        }).done(function (res) {
            if (res.code !== 200) { Toast.error(res.message); return; }
            render(res.data);
        }).fail(function (xhr) { Toast.error(errorText(xhr)); });
    }

    function kindLabel(row) {
        var label = KIND_KEYS[row.fileKind] ? t(KIND_KEYS[row.fileKind]) : t('fileQuarantine.kind.other');
        return row.extension ? label + ' (' + row.extension + ')' : label;
    }

    function render(data) {
        var records = data.records || [];
        var body = $('#quarantineTableBody');
        if (!records.length) {
            body.html('<tr><td colspan="7" class="text-center text-muted py-4">' + esc(t('fileQuarantine.empty')) + '</td></tr>');
        } else {
            body.html(records.map(function (row) {
                var status = STATUS[row.status] || STATUS.UNAVAILABLE;
                return '<tr><td class="ps-3"><input type="checkbox" class="form-check-input quarantine-check" value="' + row.id + '"'
                    + (row.rescannable ? '' : ' disabled') + ' aria-label="' + esc(kindLabel(row) + ' ' + dateTime(row.uploadedAt)) + '"></td><td>'
                    + esc(row.id) + '</td><td>'
                    + esc(kindLabel(row)) + '</td><td>' + esc(row.uploaderName || '-') + '</td><td class="text-nowrap">'
                    + esc(dateTime(row.uploadedAt)) + '</td><td><span class="badge ' + status.style + '">' + esc(t(status.key))
                    + '</span></td><td class="text-nowrap">' + esc(dateTime(row.scannedAt)) + '</td></tr>';
            }).join(''));
        }
        $('#selectPage').prop('checked', false);
        syncSelection();
        var total = Number(data.total || 0);
        $('#quarantinePagination').html('<div class="text-muted small ps-2">' + esc(SES.i18n.t('fileQuarantine.total', [total]))
            + '</div><nav id="quarantinePages"></nav>');
        SES.pagination.render('quarantinePages', Number(data.current || 1), Math.max(1, Math.ceil(total / PAGE_SIZE)), load);
    }

    function selectedIds() {
        return $('.quarantine-check:checked').map(function () { return Number($(this).val()); }).get();
    }

    function syncSelection() {
        $('#rescanSelected').prop('disabled', running || selectedIds().length === 0);
    }

    // ---------- 再検査 ----------

    function confirmAndRun(ids, remaining) {
        if (!ids.length) { Toast.info(t('fileQuarantine.nothing')); return; }
        Swal.fire({
            title: t('fileQuarantine.confirm.title'),
            text: SES.i18n.t('fileQuarantine.confirm.text', [ids.length])
                + (remaining > 0 ? ' ' + SES.i18n.t('fileQuarantine.confirm.remaining', [remaining]) : ''),
            icon: 'question',
            showCancelButton: true,
            confirmButtonText: t('fileQuarantine.confirm.execute'),
            cancelButtonText: t('common.btn.cancel')
        }).then(function (answer) {
            if (answer.isConfirmed) { run(ids); }
        });
    }

    function run(ids) {
        running = true;
        stopRequested = false;
        var counts = {};
        var done = 0;
        var scanErrors = 0;
        $('#rescanSelected, #rescanAll').prop('disabled', true);
        $('#rescanProgress').removeClass('d-none');
        progress(0, ids.length);

        function next() {
            if (stopRequested || done >= ids.length) { finish(null); return; }
            var chunk = ids.slice(done, done + CHUNK_SIZE);
            $.ajax({
                url: '/api/file-quarantine/rescan', method: 'POST', contentType: 'application/json',
                data: JSON.stringify({ids: chunk})
            }).done(function (res) {
                if (res.code !== 200) { finish(res.message); return; }
                var processed = 0;
                (res.data || []).forEach(function (result) {
                    // 検査しなかった分（時間の上限・検査が使えない）は、次の要求で続きから送る。
                    if (result.outcome === 'NOT_RUN') { return; }
                    counts[result.outcome] = (counts[result.outcome] || 0) + 1;
                    processed++;
                    if (result.outcome === 'SCAN_ERROR') {
                        scanErrors++;
                    } else if (result.outcome === 'CLEAN' || result.outcome === 'INFECTED') {
                        scanErrors = 0;
                    }
                });
                done += processed;
                progress(done, ids.length);
                if (counts.ENGINE_UNAVAILABLE || processed === 0 || scanErrors >= MAX_CONSECUTIVE_SCAN_ERRORS) {
                    finish(t('fileQuarantine.result.engineUnavailable'));
                    return;
                }
                next();
            }).fail(function (xhr) { finish(errorText(xhr)); });
        }

        function finish(error) {
            running = false;
            $('#rescanProgress').addClass('d-none');
            showResult(counts, done, ids.length, error);
            loadSummary();
            load(currentPage);
        }

        next();
    }

    function progress(done, total) {
        $('#rescanProgressBar').css('width', Math.round(done * 100 / total) + '%');
        $('#rescanProgress .progress').attr('aria-valuenow', Math.round(done * 100 / total));
        $('#rescanProgressText').text(SES.i18n.t('fileQuarantine.progress.text', [done, total]));
    }

    function showResult(counts, done, total, error) {
        var lines = Object.keys(OUTCOME_KEYS).filter(function (outcome) { return counts[outcome]; }).map(function (outcome) {
            return '<li>' + esc(t(OUTCOME_KEYS[outcome])) + ': ' + counts[outcome] + '</li>';
        });
        var html = '<div class="text-start"><p>' + esc(SES.i18n.t('fileQuarantine.progress.text', [done, total])) + '</p>'
            + '<ul>' + lines.join('') + '</ul>'
            + (done < total ? '<p>' + esc(t('fileQuarantine.result.stopped')) + '</p>' : '')
            + (counts.CLEAN ? '<p>' + esc(t('fileQuarantine.result.cleanNote')) + '</p>' : '')
            + (error ? '<p class="text-danger">' + esc(error) + '</p>' : '') + '</div>';
        Swal.fire({title: t('fileQuarantine.result.title'), html: html, icon: error ? 'error' : 'info'});
    }

    $(function () {
        $('#searchForm').on('submit', function (e) { e.preventDefault(); load(1); });
        $('#selectPage').on('change', function () {
            $('.quarantine-check:not(:disabled)').prop('checked', this.checked);
            syncSelection();
        });
        $('#quarantineTableBody').on('change', '.quarantine-check', syncSelection);
        $('#rescanSelected').on('click', function () { confirmAndRun(selectedIds(), 0); });
        $('#rescanAll').on('click', function () {
            $.get('/api/file-quarantine/targets').done(function (res) {
                if (res.code !== 200) { Toast.error(res.message); return; }
                confirmAndRun(res.data.ids || [], res.data.remaining || 0);
            }).fail(function (xhr) { Toast.error(errorText(xhr)); });
        });
        $('#rescanStop').on('click', function () { stopRequested = true; });
        loadSummary();
        load(1);
    });
}(window, jQuery));
