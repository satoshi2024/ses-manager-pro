/* 会計帳簿: eLTAX・地方税の申告（償却資産一覧/CSV・法人住民税/事業税の入力用一覧）（#1580） */
(function (root) {
    'use strict';

    function t(key, args) {
        if (!root.SES || !SES.i18n || typeof SES.i18n.t !== 'function') {
            return typeof args === 'string' ? args : key;
        }
        return args === undefined ? SES.i18n.t(key) : SES.i18n.t(key, args);
    }

    function esc(s) {
        if (s === null || s === undefined) return '';
        return String(s)
            .replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')
            .replace(/"/g, '&quot;').replace(/'/g, '&#39;');
    }

    /* 12月は翌年1月1日現在の申告の準備に入るため、翌年を初期値にする。 */
    function defaultYear(date) {
        const d = date || new Date();
        return d.getMonth() === 11 ? d.getFullYear() + 1 : d.getFullYear();
    }

    function issueText(issue) {
        if (issue === null || issue === undefined) return '';
        if (typeof issue === 'string') return issue;
        const body = issue.message || '';
        const who = issue.assetCode || '';
        return who && body && String(body).indexOf(who) < 0 ? who + ': ' + body : String(body || who);
    }

    function issuesOf(holder) {
        return holder && Array.isArray(holder.issues) ? holder.issues : [];
    }

    /* CSV可否は GlEltaxAssetDtos.Group.exportable（直す所が無く提出先コードがそろっているか）に合わせる。
       全体の直す所（車両の確認など）は、ほかの提出先のCSVを止めない（サーバー側も提出先の直す所だけを見る）。
       増減0件の年も、記録を残すため出せる（サーバー側と同じ）。 */
    function canExport(group) {
        if (!group || group.exportable === false || issuesOf(group).length > 0) {
            return { ok: false, reasonKey: 'gl.eltax.csvDisabledIssues' };
        }
        return { ok: true, reasonKey: null };
    }

    /* 編集の検証。項目名は GlEltaxAssetDtos.AssetUpdateRequest と同じ。
       団体コード（5桁）と区・事務所コード（3桁）は両方そろえるか両方空、数量は1〜999の整数。 */
    function validateElt(values) {
        if (values.eltSubmissionGroupCode && !/^\d{5}$/.test(values.eltSubmissionGroupCode)) {
            return 'gl.eltax.validation.groupCode';
        }
        if (values.eltSubmissionOfficeCode && !/^\d{3}$/.test(values.eltSubmissionOfficeCode)) {
            return 'gl.eltax.validation.officeCode';
        }
        if (!values.eltSubmissionGroupCode !== !values.eltSubmissionOfficeCode) {
            return values.eltSubmissionGroupCode ? 'gl.eltax.validation.officeCode' : 'gl.eltax.validation.groupCode';
        }
        if (values.eltReportFlag !== null && values.eltReportFlag !== undefined
                && !(values.eltReportReason && String(values.eltReportReason).trim())) {
            return 'gl.eltax.validation.reportReason';
        }
        if (!Number.isInteger(Number(values.eltQuantity))
                || Number(values.eltQuantity) < 1 || Number(values.eltQuantity) > 999) {
            return 'gl.eltax.validation.quantity';
        }
        return null;
    }

    /* eltReportFlag（null=初期値判定、1=出す、0=出さない）を選択肢の値にする。 */
    function declarationModeOf(row) {
        if (!row || row.eltReportFlag === null || row.eltReportFlag === undefined) return 'DEFAULT';
        return row.eltReportFlag === 1 ? 'INCLUDE' : 'EXCLUDE';
    }

    /* 一覧の資産（GlEltaxAssetDtos.AssetView）から、編集モーダルの初期値を作る。
       提出先・所有者コードが資産に無ければ、提出先（Group）の値で補う。 */
    function eltFieldsOf(row, group) {
        const r = row || {};
        const g = group || {};
        return {
            eltDepreciableType: r.depreciableType != null ? r.depreciableType : '',
            eltSubmissionGroupCode: r.submissionGroupCode || g.groupCode || '',
            eltSubmissionOfficeCode: r.submissionOfficeCode || g.officeCode || '',
            eltSubmissionName: r.submissionName || g.submissionName || '',
            eltDeclarationMode: declarationModeOf(r),
            eltReportReason: r.eltReportReason || '',
            eltQuantity: r.quantity != null ? r.quantity : 1,
            eltOwnerCode: r.ownerCode || g.ownerCode || '',
            /* 一覧で持った version。保存で送り返し、古い画面の上書きを409で止める。 */
            version: r.version != null ? r.version : null
        };
    }

    /* 増減区分は数字（1=増加・全資産、2=減少）。 */
    function changeLabel(changeType) {
        if (changeType === 1) return t('gl.eltax.change.INCREASE', '増加');
        if (changeType === 2) return t('gl.eltax.change.DECREASE', '減少');
        return changeType == null ? '' : String(changeType);
    }

    /* 会計期間の初期選択。overview の periods は開始日の降順（最新が先頭）。
       選択中の期が一覧にあれば保ち（読み直しで戻さない）、無ければ最新の確定済みの期、
       確定済みが無ければ最新の期を選ぶ。 */
    function defaultPeriodId(periods, selectedId) {
        const list = Array.isArray(periods) ? periods : [];
        if (!list.length) return null;
        if (selectedId != null && list.some(function (p) { return String(p.periodId) === String(selectedId); })) {
            return selectedId;
        }
        const finalized = list.find(function (p) { return p.finalizedStatementId; });
        return (finalized || list[0]).periodId;
    }

    function typeLabel(type) {
        if (type === null || type === undefined || type === '') return '';
        return t('gl.eltax.type.' + type, String(type));
    }

    /* 楽観ロックの409か。GL.api の失敗は {status} か {res:{code}} で届く。
       文言（再読み込みの案内）はサーバーの error.common.optimisticLock をそのまま出す。 */
    function isOptimisticLockError(err) {
        return !!err && (err.status === 409 || !!(err.res && err.res.code === 409));
    }

    /* 非同期読み込みの世代管理。切り替え後に届いた古い応答・失敗を捨てる。 */
    function createRequestGate() {
        let seq = 0;
        return {
            next: function () { return ++seq; },
            invalidate: function () { seq++; },
            isCurrent: function (token) { return token === seq; }
        };
    }

    /* PDFボタンは、いま選んでいる法人・期間の一覧を読み終えたときだけ有効。 */
    function pdfButtonEnabled(loaded, entityId, periodId) {
        return !!loaded && loaded.entityId === entityId && loaded.periodId === periodId;
    }

    root.GLEltax = {
        defaultYear: defaultYear,
        issueText: issueText,
        canExport: canExport,
        validateElt: validateElt,
        declarationModeOf: declarationModeOf,
        eltFieldsOf: eltFieldsOf,
        changeLabel: changeLabel,
        typeLabel: typeLabel,
        defaultPeriodId: defaultPeriodId,
        createRequestGate: createRequestGate,
        pdfButtonEnabled: pdfButtonEnabled,
        isOptimisticLockError: isOptimisticLockError
    };

    if (typeof $ === 'undefined') return;

    $(function () {
        let entityId = null;
        let periods = [];
        let data = { groups: [], excludedAssets: [], issues: [] };
        let editing = null;
        const assetsGate = createRequestGate();
        const localTaxGate = createRequestGate();
        const periodsGate = createRequestGate();
        /* 読み終えた入力用一覧の法人・期間。切り替えで消し、PDFの誤有効化を防ぐ。 */
        let localTaxLoaded = null;

        function year() {
            return Number($('#eltaxYear').val());
        }

        function periodId() {
            const v = $('#eltaxPeriod').val();
            return v ? Number(v) : null;
        }

        function csrfHeaders() {
            const h = { 'X-Requested-With': 'XMLHttpRequest' };
            if (root.SES && SES.csrf && typeof SES.csrf.header === 'function') {
                const csrf = SES.csrf.header();
                if (csrf && csrf.headerName && csrf.token) h[csrf.headerName] = csrf.token;
            }
            return h;
        }

        /* 失敗したときにJSONの画面へ移らないよう、fetchで受けてから保存する（gl-etax.jsと同じ）。 */
        /* finally でボタンを戻すかどうかは、その時点の状態で決める
           （ダウンロード中に年・期間を切り替えたら、古い条件で有効化しない）。 */
        function downloadBlob(request, fallbackName, $button, isEnabledNow) {
            $button.prop('disabled', true);
            return fetch(request.url, request.options).then(function (res) {
                const disposition = res.headers.get('Content-Disposition') || '';
                if (!res.ok || !disposition) {
                    return res.json().catch(function () { return {}; }).then(function (body) {
                        throw new Error(body.message || t('gl.audit.failed'));
                    });
                }
                const star = /filename\*=UTF-8''([^;]+)/i.exec(disposition);
                const plain = /filename="?([^";]+)"?/i.exec(disposition);
                return res.blob().then(function (blob) {
                    const link = document.createElement('a');
                    link.href = URL.createObjectURL(blob);
                    link.download = star ? decodeURIComponent(star[1]) : (plain ? plain[1] : fallbackName);
                    document.body.appendChild(link);
                    link.click();
                    link.remove();
                    setTimeout(function () { URL.revokeObjectURL(link.href); }, 60000);
                    GL.notifyOk(t('gl.eltax.exported'));
                });
            }).catch(GL.notifyError).finally(function () {
                $button.prop('disabled', !(isEnabledNow ? isEnabledNow() : true));
                renderGroups();
            });
        }

        function issueListHtml(issues) {
            if (!issues.length) return '';
            return '<ul class="list-group list-group-flush mb-2">' + issues.map(function (i) {
                return '<li class="list-group-item px-0 text-danger"><i class="bi bi-exclamation-triangle me-1"></i>'
                    + esc(issueText(i)) + '</li>';
            }).join('') + '</ul>';
        }

        function assetRowsHtml(assets, kind, groupIndex) {
            return assets.map(function (a, ai) {
                return '<tr><td><code>' + esc(a.assetCode || '') + '</code></td><td>' + esc(a.name || '') + '</td>'
                    + '<td>' + esc(typeLabel(a.depreciableType)) + '</td>'
                    + '<td class="text-end">' + esc(a.quantity != null ? a.quantity : '') + '</td>'
                    + '<td class="text-end">' + (a.acquisitionCost != null ? GL.yen(a.acquisitionCost) : '') + '</td>'
                    + '<td>' + esc(a.reason || '') + '</td>'
                    + '<td><button type="button" data-gl-write class="btn btn-sm btn-outline-secondary btn-eltax-edit" data-kind="' + kind
                    + '" data-group="' + groupIndex + '" data-index="' + ai + '">' + esc(t('common.edit')) + '</button></td></tr>';
            }).join('');
        }

        function assetTableHtml(assets, kind, groupIndex) {
            if (!assets.length) return '';
            return '<div class="table-responsive"><table class="table table-sm table-hover align-middle mb-2"><thead><tr>'
                + '<th>' + esc(t('gl.eltax.assetCode')) + '</th><th>' + esc(t('gl.eltax.assetName')) + '</th>'
                + '<th>' + esc(t('gl.eltax.type')) + '</th>'
                + '<th class="text-end">' + esc(t('gl.eltax.quantity')) + '</th>'
                + '<th class="text-end">' + esc(t('gl.eltax.acquisitionCost')) + '</th>'
                + '<th>' + esc(t('gl.eltax.reason')) + '</th><th>' + esc(t('common.actions')) + '</th></tr></thead><tbody>'
                + assetRowsHtml(assets, kind, groupIndex) + '</tbody></table></div>';
        }

        /* 提出先ごと: 申告に出す資産（assets、編集できる）と、前回からの増減（rows、CSVの中身）。
           申告に出さない資産（excludedAssets）は最後にまとめて出し、上書きで出せるよう編集できる。 */
        function renderGroups() {
            const globalIssues = issuesOf(data);
            $('#eltaxGlobalIssues').html(globalIssues.length
                ? '<div class="alert alert-danger py-2"><span class="badge bg-danger">'
                    + esc(t('gl.eltax.issueCount', [globalIssues.length])) + '</span>'
                    + issueListHtml(globalIssues) + '</div>'
                : '');
            const groups = Array.isArray(data.groups) ? data.groups : [];
            const excluded = Array.isArray(data.excludedAssets) ? data.excludedAssets : [];
            if (!groups.length && !excluded.length) {
                $('#eltaxGroups').html('<div class="text-center text-muted py-3">' + esc(t('gl.eltax.noGroups')) + '</div>');
                return;
            }
            let html = groups.map(function (g, gi) {
                const assets = Array.isArray(g.assets) ? g.assets : [];
                const rows = Array.isArray(g.rows) ? g.rows : [];
                const issues = issuesOf(g);
                const gate = canExport(g);
                const title = g.submissionName || g.groupCode || t('gl.eltax.submissionName');
                const codes = [g.groupCode, g.officeCode].filter(Boolean).join(' / ');
                const meta = [];
                if (g.ownerCode) meta.push(t('gl.eltax.ownerCode') + ': ' + g.ownerCode);
                meta.push(g.previousYear != null
                    ? t('gl.eltax.previousYear', [g.previousYear]) : t('gl.eltax.firstYear'));
                if (g.lastExportedAt) {
                    meta.push(t('gl.eltax.lastExportedAt') + ': '
                        + String(g.lastExportedAt).replace('T', ' ').slice(0, 19));
                }
                let out = '<div class="border rounded p-2 mb-3">'
                    + '<div class="d-flex flex-wrap justify-content-between align-items-center gap-2 mb-2">'
                    + '<div><strong>' + esc(title) + '</strong>'
                    + (codes ? ' <span class="text-muted small font-monospace">' + esc(codes) + '</span>' : '')
                    + ' <span class="text-muted small">' + esc(meta.join(' / ')) + '</span>'
                    + ' ' + (issues.length
                        ? '<span class="badge bg-danger">' + esc(t('gl.eltax.issueCount', [issues.length])) + '</span>'
                        : '<span class="badge bg-success">' + esc(t('gl.eltax.noIssues')) + '</span>')
                    + '</div>'
                    + '<div class="d-flex flex-wrap align-items-center gap-2">'
                    + (gate.ok ? '' : '<span class="small text-danger">' + esc(t(gate.reasonKey)) + '</span>')
                    + '<button type="button" data-gl-write class="btn btn-sm btn-primary btn-eltax-csv" data-group="' + gi + '"'
                    + (gate.ok ? '' : ' disabled') + '><i class="bi bi-download me-1"></i>' + esc(t('gl.eltax.downloadCsv')) + '</button>'
                    + '</div></div>'
                    + issueListHtml(issues);
                if (assets.length) {
                    out += '<div class="fw-bold small mb-1">' + esc(t('gl.eltax.heldAssets')) + '</div>'
                        + assetTableHtml(assets, 'asset', gi);
                }
                out += '<div class="fw-bold small mb-1">' + esc(t('gl.eltax.changeRows')) + '</div>'
                    + '<div class="table-responsive"><table class="table table-sm table-hover align-middle mb-0"><thead><tr>'
                    + '<th>' + esc(t('gl.eltax.assetCode')) + '</th><th>' + esc(t('gl.eltax.assetName')) + '</th>'
                    + '<th>' + esc(t('gl.eltax.type')) + '</th>'
                    + '<th>' + esc(t('gl.eltax.changeType')) + '</th><th>' + esc(t('gl.eltax.reason')) + '</th>'
                    + '<th class="text-end">' + esc(t('gl.eltax.quantity')) + '</th>'
                    + '<th class="text-end">' + esc(t('gl.eltax.acquisitionCost')) + '</th></tr></thead><tbody>'
                    + (rows.map(function (r) {
                        const rowIssues = issuesOf(r);
                        return '<tr><td><code>' + esc(r.assetCode || '') + '</code></td><td>' + esc(r.name || '') + '</td>'
                            + '<td>' + esc(typeLabel(r.depreciableType)) + '</td>'
                            + '<td>' + esc(changeLabel(r.changeType)) + '</td>'
                            + '<td>' + esc(r.reason || '')
                            + (rowIssues.length ? '<div class="text-danger small">'
                                + rowIssues.map(function (i) { return esc(issueText(i)); }).join('<br>') + '</div>' : '')
                            + '</td>'
                            + '<td class="text-end">' + esc(r.quantity != null ? r.quantity : '') + '</td>'
                            + '<td class="text-end">' + (r.acquisitionCost != null ? GL.yen(r.acquisitionCost) : '') + '</td></tr>';
                    }).join('')
                        || '<tr><td colspan="7" class="text-center text-muted py-3">' + esc(t('gl.audit.none')) + '</td></tr>')
                    + '</tbody></table></div></div>';
                return out;
            }).join('');
            if (excluded.length) {
                html += '<div class="border rounded p-2 mb-3">'
                    + '<div class="fw-bold small mb-1">' + esc(t('gl.eltax.excludedAssets')) + '</div>'
                    + assetTableHtml(excluded, 'excluded', -1) + '</div>';
            }
            $('#eltaxGroups').html(html);
        }

        /* 切り替え時に前の年・法人の一覧を残さない（古いCSVを出せないように）。 */
        function clearAssets() {
            data = { groups: [], excludedAssets: [], issues: [] };
            renderGroups();
        }

        /* 切り替え時に前の一覧を残さず、読み終えるまでPDFを出せないようにする。 */
        function clearLocalTax() {
            localTaxLoaded = null;
            $('#eltaxLocalTax').empty();
            $('#btnEltaxLocalTaxPdf').prop('disabled', true);
        }

        function loadAssets() {
            if (!entityId || !year()) return;
            const seq = assetsGate.next();
            const requested = entityId;
            const requestedYear = year();
            GL.api('/api/general-ledger/etax/assets?legalEntityId=' + requested + '&year=' + requestedYear).then(function (res) {
                if (!assetsGate.isCurrent(seq) || requested !== entityId || requestedYear !== year()) return;
                data = res || { groups: [], excludedAssets: [], issues: [] };
                renderGroups();
            }).fail(function (err) {
                if (!assetsGate.isCurrent(seq) || requested !== entityId || requestedYear !== year()) return;
                GL.notifyError(err);
            });
        }

        /* 会計期間は、電子申告画面（gl-etax.js）と同じ取得方法に合わせる。 */
        function loadPeriods() {
            if (!entityId) return;
            const seq = periodsGate.next();
            const requested = entityId;
            GL.api('/api/general-ledger/etax?legalEntityId=' + requested).then(function (overview) {
                if (!periodsGate.isCurrent(seq) || requested !== entityId) return;
                const selected = $('#eltaxPeriod').val();
                periods = (overview && overview.periods) || [];
                $('#eltaxPeriod').html(periods.map(function (p) {
                    return '<option value="' + esc(p.periodId) + '">' + esc(GL.periodLabel(p)) + '</option>';
                }).join(''));
                const initial = defaultPeriodId(periods, selected);
                if (initial != null) $('#eltaxPeriod').val(String(initial));
                loadLocalTax();
            }).fail(function (err) {
                if (!periodsGate.isCurrent(seq) || requested !== entityId) return;
                GL.notifyError(err);
            });
        }

        /* 法人住民税・事業税の入力用一覧（GlEtaxDtos.LocalTaxView）。
           所得金額・税額は別表から写すため空欄のまま出し、注記（notes）も出す。 */
        function localTaxHtml(res) {
            if (!res) {
                return '<div class="text-center text-muted py-3">' + esc(t('gl.eltax.localTaxEmpty')) + '</div>';
            }
            function yenOrBlank(v) {
                return v === null || v === undefined ? '' : GL.yen(v);
            }
            const period = [res.periodStart, res.periodEnd].filter(Boolean).join(' 〜 ');
            const rows = [
                ['gl.eltax.localTax.field.companyName', res.companyName || ''],
                ['gl.eltax.localTax.field.corporateNumber', res.corporateNumber || ''],
                ['gl.eltax.localTax.period', period],
                ['gl.eltax.localTax.field.periodMonths', res.months != null ? String(res.months) : ''],
                ['gl.eltax.localTax.field.capitalAmount', yenOrBlank(res.capitalAmount)],
                ['gl.eltax.localTax.field.capitalEtcAmount', yenOrBlank(res.capitalEtcAmount)],
                ['gl.eltax.localTax.field.employeeCountAtPeriodEnd',
                    res.employeeCountAtPeriodEnd != null ? String(res.employeeCountAtPeriodEnd) : ''],
                ['gl.eltax.localTax.field.incomeAmount', yenOrBlank(res.incomeAmount)],
                ['gl.eltax.localTax.field.taxAmount', yenOrBlank(res.taxAmount)]
            ];
            let html = '<div class="table-responsive mb-2"><table class="table table-sm table-bordered mb-0"><tbody>'
                + rows.map(function (pair) {
                    return '<tr><th style="width: 260px;">' + esc(t(pair[0])) + '</th><td>' + esc(pair[1]) + '</td></tr>';
                }).join('') + '</tbody></table></div>';
            const offices = Array.isArray(res.offices) ? res.offices : [];
            if (offices.length) {
                html += '<div class="fw-bold small mt-2 mb-1">' + esc(t('gl.eltax.localTax.field.offices')) + '</div>'
                    + '<div class="table-responsive mb-2"><table class="table table-sm table-bordered mb-0"><thead><tr>'
                    + '<th>' + esc(t('gl.eltax.localTax.field.name')) + '</th>'
                    + '<th>' + esc(t('gl.eltax.localTax.field.address')) + '</th>'
                    + '<th class="text-end">' + esc(t('gl.eltax.localTax.field.officeMonths')) + '</th></tr></thead><tbody>'
                    + offices.map(function (o) {
                        return '<tr><td>' + esc(o.name || '') + '</td><td>' + esc(o.address || '') + '</td>'
                            + '<td class="text-end">' + esc(o.months != null ? o.months : '') + '</td></tr>';
                    }).join('') + '</tbody></table></div>';
            }
            const notes = Array.isArray(res.notes) ? res.notes : [];
            if (notes.length) {
                html += '<div class="fw-bold small mt-2 mb-1">' + esc(t('gl.eltax.localTax.field.notes')) + '</div>'
                    + '<ul class="small text-muted mb-0">' + notes.map(function (n) {
                        return '<li>' + esc(n) + '</li>';
                    }).join('') + '</ul>'
                    // 法人番号が分からないときは、登録先へ移れるようにする（#1727）
                    + (!res.corporateNumber && GL.canOpenMenu('system-config')
                        ? '<a class="small" href="/system-config/issuer-profile">' + esc(t('gl.link.issuerProfile')) + '</a>' : '');
            }
            return html;
        }

        function loadLocalTax() {
            const pid = periodId();
            clearLocalTax();
            if (!entityId || !pid) {
                $('#eltaxLocalTax').html('<div class="text-center text-muted py-3">'
                    + (periods.length ? esc(t('gl.eltax.localTaxEmpty'))
                        : GL.noticeHtml(t('gl.eltax.localTaxNoPeriod'), 'general-ledger', '/general-ledger/settings', 'gl.link.settings', '会計設定を開く')) + '</div>');
                return;
            }
            const seq = localTaxGate.next();
            const requested = entityId;
            GL.api('/api/general-ledger/eltax/local-tax?legalEntityId=' + requested + '&periodId=' + pid).then(function (res) {
                if (!localTaxGate.isCurrent(seq) || requested !== entityId || pid !== periodId()) return;
                localTaxLoaded = { entityId: requested, periodId: pid };
                $('#eltaxLocalTax').html(localTaxHtml(res));
                $('#btnEltaxLocalTaxPdf').prop('disabled', false);
            }).fail(function (err) {
                if (!localTaxGate.isCurrent(seq) || requested !== entityId || pid !== periodId()) return;
                clearLocalTax();
                GL.notifyError(err);
            });
        }

        const initialYear = defaultYear();
        let yearOptions = '';
        for (let y = initialYear - 3; y <= initialYear + 1; y++) {
            yearOptions += '<option value="' + y + '"' + (y === initialYear ? ' selected' : '') + '>' + y + '</option>';
        }
        $('#eltaxYear').html(yearOptions);

        $('#eltaxYear').on('change', function () {
            clearAssets();
            loadAssets();
        });
        $('#eltaxPeriod').on('change', function () {
            clearLocalTax();
            loadLocalTax();
        });
        $('#btnEltaxReload').on('click', function () {
            clearAssets();
            clearLocalTax();
            loadAssets();
            loadPeriods();
        });

        $('#eltaxGroups').on('click', '.btn-eltax-csv', function () {
            const group = (data.groups || [])[Number($(this).data('group'))];
            if (!group || !canExport(group).ok) return;
            const $button = $(this);
            downloadBlob({
                url: '/api/general-ledger/etax/assets/export',
                options: {
                    method: 'POST',
                    credentials: 'same-origin',
                    headers: Object.assign({ 'Content-Type': 'application/json; charset=UTF-8' }, csrfHeaders()),
                    body: JSON.stringify({
                        legalEntityId: entityId,
                        year: year(),
                        groupCode: group.groupCode || null,
                        officeCode: group.officeCode || null
                    })
                }
            }, 'eltax-assets-' + year() + '-' + (group.groupCode || 'group') + '.csv', $button,
            function () {
                const current = (data.groups || [])[Number($button.data('group'))];
                return !!current && canExport(current).ok;
            }).then(loadAssets);
        });

        $('#eltaxGroups').on('click', '.btn-eltax-edit', function () {
            const kind = $(this).data('kind');
            const group = kind === 'asset' ? (data.groups || [])[Number($(this).data('group'))] : null;
            const row = kind === 'asset'
                ? group && (group.assets || [])[Number($(this).data('index'))]
                : (data.excludedAssets || [])[Number($(this).data('index'))];
            if (!row) return;
            editing = row;
            const f = eltFieldsOf(row, group);
            $('#eltaxAssetId').val(row.assetId || '');
            $('#eltaxAssetTitle').text(t('gl.eltax.editAsset') + ' — ' + (row.assetCode || '') + ' ' + (row.name || ''));
            $('#eltaxAssetType').val(f.eltDepreciableType === '' ? '' : String(f.eltDepreciableType));
            $('#eltaxGroupCode').val(f.eltSubmissionGroupCode);
            $('#eltaxOfficeCode').val(f.eltSubmissionOfficeCode);
            $('#eltaxSubmissionName').val(f.eltSubmissionName);
            $('#eltaxDeclarationMode').val(f.eltDeclarationMode);
            $('#eltaxDeclarationReason').val(f.eltReportReason);
            $('#eltaxQuantity').val(f.eltQuantity);
            $('#eltaxOwnerCode').val(f.eltOwnerCode);
            bootstrap.Modal.getOrCreateInstance(document.getElementById('eltaxAssetModal')).show();
        });

        $('#btnEltaxAssetSave').on('click', function () {
            const assetId = $('#eltaxAssetId').val();
            if (!assetId) return;
            const mode = $('#eltaxDeclarationMode').val();
            /* 項目名は GlEltaxAssetDtos.AssetUpdateRequest と同じ。null は消す。
               数量は必須のため、空欄は1にする。 */
            const body = {
                eltDepreciableType: $('#eltaxAssetType').val() ? Number($('#eltaxAssetType').val()) : null,
                eltSubmissionGroupCode: $('#eltaxGroupCode').val().trim() || null,
                eltSubmissionOfficeCode: $('#eltaxOfficeCode').val().trim() || null,
                eltSubmissionName: $('#eltaxSubmissionName').val().trim() || null,
                eltReportFlag: mode === 'INCLUDE' ? 1 : mode === 'EXCLUDE' ? 0 : null,
                eltReportReason: $('#eltaxDeclarationReason').val().trim() || null,
                eltQuantity: $('#eltaxQuantity').val() ? Number($('#eltaxQuantity').val()) : 1,
                eltOwnerCode: $('#eltaxOwnerCode').val().trim() || null,
                version: editing && editing.version != null ? editing.version : null
            };
            const errorKey = validateElt(body);
            if (errorKey) {
                GL.notifyWarn(t(errorKey));
                return;
            }
            const $button = $(this).prop('disabled', true);
            GL.api('/api/general-ledger/etax/assets/' + assetId, { method: 'PUT', json: body }).then(function () {
                bootstrap.Modal.getOrCreateInstance(document.getElementById('eltaxAssetModal')).hide();
                GL.notifyOk(t('gl.eltax.saved'));
                loadAssets();
            }).fail(function (err) {
                GL.notifyError(err);
                if (isOptimisticLockError(err)) {
                    /* 他人が先に直した。古い入力のまま再送しても通らないため閉じて読み直す。 */
                    bootstrap.Modal.getOrCreateInstance(document.getElementById('eltaxAssetModal')).hide();
                    loadAssets();
                }
            }).always(function () { $button.prop('disabled', false); });
        });

        $('#btnEltaxLocalTaxPdf').on('click', function () {
            const pid = periodId();
            if (!pid || !pdfButtonEnabled(localTaxLoaded, entityId, pid)) return;
            downloadBlob({
                url: '/api/general-ledger/eltax/local-tax/pdf?legalEntityId=' + entityId + '&periodId=' + pid,
                options: { method: 'GET', credentials: 'same-origin', headers: csrfHeaders() }
            }, 'eltax-local-tax-' + pid + '.pdf', $(this), function () {
                return pdfButtonEnabled(localTaxLoaded, entityId, periodId());
            });
        });

        function entityChanged(id) {
            entityId = id;
            /* 前の法人の一覧・期間が残ったままCSV/PDFを出せないよう、先に空にする。
               飛行中の応答・失敗も世代を進めて捨てる。 */
            assetsGate.invalidate();
            localTaxGate.invalidate();
            periodsGate.invalidate();
            periods = [];
            $('#eltaxPeriod').empty();
            clearLocalTax();
            clearAssets();
            loadAssets();
            loadPeriods();
        }

        GL.loadLegalEntities('#glLegalEntitySelect', entityChanged).then(entityChanged).fail(GL.notifyError);
    });
})(typeof window !== 'undefined' ? window : globalThis);
