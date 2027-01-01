/* 会計帳簿: 電子申告用のファイル（財務諸表CSV・科目の対応・出した記録）（#1577） */
window.GLEtax = window.GLEtax || {};
$(function () {
    'use strict';

    let entityId = null;
    let overview = { periods: [], exports: [] };
    let mappingRows = [];
    let editing = null;
    let searchTimer = null;
    let checkSeq = 0;

    function t(key, args) {
        return args === undefined ? SES.i18n.t(key) : SES.i18n.t(key, args);
    }

    function dateTime(value) {
        return GL.esc((value || '').replace('T', ' ').slice(0, 19));
    }

    function emptyRow(columns) {
        return '<tr><td colspan="' + columns + '" class="text-center text-muted py-3">' + GL.esc(t('gl.audit.none')) + '</td></tr>';
    }

    function currentPeriod() {
        const id = Number($('#etaxPeriod').val());
        return overview.periods.find(function (p) { return p.periodId === id; }) || null;
    }

    /* 失敗したときにJSONの画面へ移らないよう、fetchで受けてから保存する。 */
    function download(url, $button) {
        $button.prop('disabled', true);
        return fetch(url, { credentials: 'same-origin', headers: { 'X-Requested-With': 'XMLHttpRequest' } }).then(function (res) {
            if (!res.ok || !res.headers.get('Content-Disposition')) {
                return res.json().catch(function () { return {}; }).then(function (body) {
                    throw new Error(body.message || t('gl.audit.failed'));
                });
            }
            const name = /filename\*=UTF-8''([^;]+)/i.exec(res.headers.get('Content-Disposition'));
            return res.blob().then(function (blob) {
                const link = document.createElement('a');
                link.href = URL.createObjectURL(blob);
                link.download = name ? decodeURIComponent(name[1]) : 'etax.csv';
                document.body.appendChild(link);
                link.click();
                link.remove();
                setTimeout(function () { URL.revokeObjectURL(link.href); }, 60000);
                GL.notifyOk(t('gl.etax.exported'));
                loadOverview(true);
            });
        }).catch(GL.notifyError).finally(function () {
            $button.prop('disabled', false);
        });
    }

    function loadOverview(keepPeriod) {
        if (!entityId) return;
        const requested = entityId;
        GL.api('/api/general-ledger/etax?legalEntityId=' + requested).then(function (data) {
            if (requested !== entityId) return;
            const selected = keepPeriod ? $('#etaxPeriod').val() : null;
            overview = data;
            $('#etaxPeriod').html(data.periods.map(function (p) {
                return '<option value="' + p.periodId + '">' + GL.esc(GL.periodLabel(p)) + '</option>';
            }).join('') || GL.noPeriodOption());
            const finalized = data.periods.find(function (p) { return p.finalizedStatementId; });
            if (selected && data.periods.some(function (p) { return String(p.periodId) === selected; })) {
                $('#etaxPeriod').val(selected);
            } else if (finalized) {
                $('#etaxPeriod').val(String(finalized.periodId));
            }
            renderLog();
            if (!keepPeriod) periodChanged();
        }).fail(GL.notifyError);
    }

    function renderLog() {
        const names = {};
        overview.periods.forEach(function (p) { names[p.periodId] = p.name; });
        $('#etaxLogBody').html(overview.exports.map(function (x) {
            return '<tr><td class="text-nowrap">' + dateTime(x.exportedAt) + '</td><td>' + GL.esc(x.exportedByName || '') + '</td><td>'
                + GL.esc(names[x.periodId] || '') + '</td><td>#' + GL.esc(x.statementId) + '</td><td>' + GL.esc(x.fileName)
                + '</td><td class="small font-monospace text-break">' + GL.esc(x.fileSha256) + '</td></tr>';
        }).join('') || emptyRow(6));
    }

    function periodChanged() {
        checkSeq++;
        $('#etaxCheckResult').addClass('d-none');
        $('#etaxRenew').prop('checked', false);
        const period = currentPeriod();
        $('#etaxNotFinalized').toggleClass('d-none', !period || Boolean(period.finalizedStatementId));
        $(document).trigger('gl-etax:period', [entityId, period]);
        $('#etaxVersion').empty();
        if (!period) {
            $('#etaxNoVersion').removeClass('d-none');
            $('#btnEtaxCheck').prop('disabled', true);
            return;
        }
        const requested = period.periodId;
        GL.api('/api/general-ledger/year-end/statements/versions?legalEntityId=' + entityId + '&periodId=' + requested).then(function (versions) {
            const now = currentPeriod();
            if (!now || now.periodId !== requested) return;
            $('#etaxVersion').html(versions.map(function (v) {
                const status = v.statementStatus === 'FINALIZED' ? t('gl.etax.finalizedVersion') : t('gl.etax.snapshotVersion');
                return '<option value="' + v.id + '">v' + GL.esc(v.versionNo) + ' ' + GL.esc(status) + '</option>';
            }).join(''));
            if (period.finalizedStatementId) $('#etaxVersion').val(String(period.finalizedStatementId));
            $('#etaxNoVersion').toggleClass('d-none', versions.length > 0);
            $('#btnEtaxCheck').prop('disabled', versions.length === 0);
        }).fail(GL.notifyError);
    }

    function check() {
        const id = $('#etaxVersion').val();
        if (!id) return;
        const seq = ++checkSeq;
        $('#btnEtaxCheck').prop('disabled', true);
        GL.api('/api/general-ledger/etax/statements/' + id + '/check?renew=' + $('#etaxRenew').prop('checked')).then(function (c) {
            if (seq === checkSeq) renderCheck(c);
        }).fail(GL.notifyError).always(function () {
            $('#btnEtaxCheck').prop('disabled', false);
        });
    }

    /* CSVの値は区切りなしの数字。画面では桁区切りを付けて読めるようにする（#1725）。 */
    function amountText(value) {
        return /^-?\d+$/.test(String(value == null ? '' : value)) ? GL.yen(value) : GL.esc(value);
    }

    function renderCheck(c) {
        const ok = c.issues.length === 0;
        $('#etaxCheckSummary').html(ok
            ? '<span class="badge bg-success">' + GL.esc(t('gl.etax.noIssue')) + '</span> <span class="small">' + GL.esc(c.companyName) + '</span>'
            : '<span class="badge bg-danger">' + GL.esc(t('gl.etax.issueCount', [c.issues.length])) + '</span>');
        $('#etaxMappingChanged').toggleClass('d-none', !c.mappingChanged);
        $('#etaxIssues').html(c.issues.map(function (i) {
            return '<li class="list-group-item px-0 text-danger"><i class="bi bi-exclamation-triangle me-1"></i>' + (i.code === 'COMPANY_NAME_MISSING'
                ? GL.noticeHtml(i.message, 'system-config', '/system-config/issuer-profile', 'gl.link.issuerProfile', '発行法人プロフィールを開く')
                : GL.esc(i.message)) + '</li>';
        }).join(''));
        const targets = [{ type: 'ALL', title: t('gl.etax.allInOne') }].concat(c.statements);
        $('#etaxDownloads').html(c.exportable ? targets.map(function (s) {
            return '<button type="button" class="btn btn-sm ' + (s.type === 'ALL' ? 'btn-primary' : 'btn-outline-primary')
                + ' btn-etax-download" data-id="' + c.statementId + '" data-target="' + GL.esc(s.type) + '"><i class="bi bi-download me-1"></i>'
                + GL.esc(s.title) + ' CSV</button>';
        }).join('') : (ok ? '<span class="small text-muted">' + GL.esc(t('gl.etax.notFinalizedHelp')) + '</span>' : ''));
        $('#etaxPreview').html(c.statements.map(function (s) {
            return '<details class="mb-2"' + (s.type === 'BS' ? ' open' : '') + '><summary class="fw-bold">' + GL.esc(s.title) + '</summary><div class="table-responsive">'
                + '<table class="table table-sm table-bordered mt-2 mb-0"><thead><tr><th>' + GL.esc(t('gl.etax.account')) + '</th><th class="text-end">'
                + GL.esc(t('gl.etax.value')) + '</th><th>' + GL.esc(t('gl.etax.rowKind')) + '</th><th>' + GL.esc(t('gl.etax.level')) + '</th><th>'
                + GL.esc(t('gl.etax.code')) + '</th></tr></thead><tbody>'
                + s.rows.map(function (r) {
                    const value = r.kind === '2' ? '<td>' + GL.esc(r.value) + '</td>' : '<td class="text-end">' + amountText(r.value) + '</td>';
                    return '<tr' + (r.kind === 'T' ? ' class="table-light fw-bold"' : '') + '><td style="padding-left:' + (r.level * 12 - 12) + 'px">'
                        + GL.esc(r.name) + '</td>' + value + '<td>' + GL.esc(GL.label('etaxRowKind', r.kind)) + '</td><td>' + GL.esc(r.level)
                        + '</td><td class="font-monospace">' + GL.esc(r.code) + '</td></tr>';
                }).join('') + '</tbody></table></div></details>';
        }).join(''));
        $('#etaxCheckResult').removeClass('d-none');
    }

    const detailTypes = ['HOI010', 'HOI030', 'HOI040-1', 'HOI040-2', 'HOI090-1', 'HOI100-1', 'HOI110', 'HOI141-1', 'HOI141-2', 'HOI141-3',
        'HOI150-1', 'HOI160-1', 'HOI160-2', 'HOI020', 'HOI050', 'HOI060', 'HOI070', 'HOI080', 'HOI120'];

    function detailLabel(type) {
        return type ? type + ' ' + SES.i18n.t('gl.etax.detail.' + type, type) : t('gl.etax.detailNone');
    }

    function loadMapping() {
        if (!entityId) return;
        const requested = entityId;
        GL.api('/api/general-ledger/etax/mapping?legalEntityId=' + requested).then(function (rows) {
            if (requested !== entityId) return;
            mappingRows = rows;
            renderMapping();
        }).fail(GL.notifyError);
    }

    function renderMapping() {
        const onlyMissing = $('#etaxOnlyMissing').prop('checked');
        $('#etaxMappingBody').html(mappingRows.filter(function (r) { return !onlyMissing || !r.codeValid; }).map(function (r) {
            const code = r.codeValid ? GL.esc(r.etaxAccountCode)
                : GL.esc(r.etaxAccountCode || '') + ' <span class="badge bg-danger">' + GL.esc(t('gl.etax.codeMissing')) + '</span>';
            return '<tr><td>' + GL.esc(r.accountCode) + ' ' + GL.esc(r.accountName) + '</td><td class="font-monospace">' + code + '</td><td>'
                + GL.esc(r.etaxLabel || '') + '</td><td class="small">' + GL.esc(detailLabel(r.detailStatementType)) + '</td><td><button type="button" data-gl-write '
                + 'class="btn btn-sm btn-outline-secondary btn-etax-edit" data-id="' + r.accountId + '">' + GL.esc(t('common.edit')) + '</button></td></tr>';
        }).join('') || emptyRow(5));
    }

    function searchCodes() {
        const account = editing;
        const type = isPl(account.displaySection) ? 'PL' : 'BS';
        const q = $('#etaxCodeSearch').val();
        GL.api('/api/general-ledger/etax/codes?statementType=' + type + '&q=' + encodeURIComponent(q)).then(function (data) {
            if (editing !== account || $('#etaxCodeSearch').val() !== q) return;
            $('#etaxCodeResults').html(data.codes.map(function (c) {
                // 見出しのコードは、枝番を付けて使う。
                const value = c.titleFlag === 1 ? c.code + '-1' : c.code;
                return '<tr role="button" tabindex="0" class="etax-code-row" data-code="' + GL.esc(value) + '"><td class="font-monospace text-nowrap">'
                    + GL.esc(value) + '</td><td>' + GL.esc(c.label) + '</td><td class="small text-muted">' + GL.esc(c.sectionName) + '</td></tr>';
            }).join('') || emptyRow(3));
        }).fail(GL.notifyError);
    }

    function isPl(section) {
        return ['CURRENT_ASSET', 'FIXED_ASSET', 'DEFERRED_ASSET', 'CURRENT_LIABILITY', 'FIXED_LIABILITY', 'EQUITY'].indexOf(section) < 0;
    }

    $('#etaxDetailInput').html([''].concat(detailTypes).map(function (d) {
        return '<option value="' + d + '">' + GL.esc(detailLabel(d)) + '</option>';
    }).join(''));

    $('#etaxPeriod').on('change', periodChanged);
    $('#etaxVersion').on('change', function () {
        checkSeq++;
        $('#etaxRenew').prop('checked', false);
        $('#etaxCheckResult').addClass('d-none');
    });
    $('#btnEtaxCheck, #etaxRenew').on('click', check);
    $('#etaxDownloads').on('click', '.btn-etax-download', function () {
        const $b = $(this);
        download('/api/general-ledger/etax/statements/' + $b.data('id') + '/download?target=' + encodeURIComponent($b.data('target'))
            + '&renew=' + $('#etaxRenew').prop('checked'), $b);
    });
    $('#etaxOnlyMissing').on('change', renderMapping);
    $('#btnEtaxDefaults').on('click', function () {
        const $b = $(this).prop('disabled', true);
        GL.api('/api/general-ledger/etax/mapping/defaults', { method: 'POST', json: { legalEntityId: entityId } }).then(function (count) {
            GL.notifyOk(t('gl.etax.defaultsApplied', [count]));
            loadMapping();
        }).fail(GL.notifyError).always(function () { $b.prop('disabled', false); });
    });
    $('#etaxMappingBody').on('click', '.btn-etax-edit', function () {
        const id = Number($(this).data('id'));
        editing = mappingRows.find(function (r) { return r.accountId === id; });
        $('#etaxMappingTitle').text(editing.accountCode + ' ' + editing.accountName);
        $('#etaxCodeInput').val(editing.etaxAccountCode || '');
        $('#etaxDetailInput').val(editing.detailStatementType || '');
        $('#etaxCodeSearch').val(editing.accountName);
        searchCodes();
        bootstrap.Modal.getOrCreateInstance(document.getElementById('etaxMappingModal')).show();
    });
    $('#etaxCodeSearch').on('input', function () {
        clearTimeout(searchTimer);
        searchTimer = setTimeout(searchCodes, 250);
    });
    $('#etaxCodeResults').on('click keydown', '.etax-code-row', function (e) {
        if (e.type === 'keydown' && e.key !== 'Enter') return;
        $('#etaxCodeInput').val($(this).data('code'));
    });
    $('#btnEtaxSaveMapping').on('click', function () {
        const $b = $(this).prop('disabled', true);
        GL.api('/api/general-ledger/etax/mapping/' + editing.accountId, {
            method: 'PUT',
            /* 一覧で持った version を送り返し、古い画面の上書きを409で止める。 */
            json: {
                etaxAccountCode: $('#etaxCodeInput').val(), detailStatementType: $('#etaxDetailInput').val(),
                version: editing.version != null ? editing.version : null
            }
        }).then(function () {
            bootstrap.Modal.getOrCreateInstance(document.getElementById('etaxMappingModal')).hide();
            GL.notifyOk(t('gl.etax.saved'));
            $('#etaxCheckResult').addClass('d-none');
            loadMapping();
            $(document).trigger('gl-etax:period', [entityId, currentPeriod()]);
        }).fail(function (err) {
            GL.notifyError(err);
            if (err && (err.status === 409 || (err.res && err.res.code === 409))) {
                /* 他人が先に直した。閉じて読み直し、最新の対応を見てから直し直す。 */
                bootstrap.Modal.getOrCreateInstance(document.getElementById('etaxMappingModal')).hide();
                loadMapping();
            }
        }).always(function () { $b.prop('disabled', false); });
    });

    window.GLEtax.download = download;

    function entityChanged(id) {
        entityId = id;
        loadOverview(false);
        loadMapping();
    }

    GL.loadLegalEntities('#glLegalEntitySelect', entityChanged).then(entityChanged).fail(GL.notifyError);
});
