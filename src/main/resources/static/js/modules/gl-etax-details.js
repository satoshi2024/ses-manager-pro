/* 会計帳簿: 電子申告用のファイルのうち、勘定科目内訳明細書（#1578） */
$(function () {
    'use strict';

    let periodId = null;
    let view = null;
    let editing = null;
    let seq = 0;
    const open = {};

    const t = function (key, args) {
        return args === undefined ? SES.i18n.t(key) : SES.i18n.t(key, args);
    };
    const base = function () {
        return '/api/general-ledger/etax/details/' + periodId;
    };
    const comma = function (value) {
        return /^-?\d+$/.test(value) ? value.replace(/\B(?=(\d{3})+$)/g, ',') : value;
    };

    function load() {
        const requested = ++seq;
        $('#btnEtaxCopy, #btnEtaxChecklist, #btnEtaxDetailZip').prop('disabled', true);
        if (!periodId) {
            $('#etaxForms, #etaxFormSummary, #etaxDetailNotices, #etaxDetailBasis').empty();
            return;
        }
        GL.api(base()).then(function (data) {
            if (requested !== seq) return;
            view = data;
            render();
        }).fail(function (e) {
            if (requested !== seq) return;
            $('#etaxForms, #etaxFormSummary, #etaxDetailNotices, #etaxDetailBasis').empty();
            GL.notifyError(e);
        });
    }

    function notes(list, css, icon) {
        return list.map(function (i) {
            return '<li class="' + css + '"><i class="bi ' + icon + ' me-1"></i>' + GL.esc(i.message) + '</li>';
        }).join('');
    }

    function render() {
        $('#btnEtaxCopy, #btnEtaxChecklist').prop('disabled', false);
        $('#btnEtaxDetailZip').prop('disabled', !view.exportable);
        $('#etaxDetailBasis').text(view.statementId ? t('gl.etax.basisFinalized', [view.versionNo]) : t('gl.etax.basisProvisional'));
        $('#etaxDetailNotices').html(notes(view.notices, 'text-warning-emphasis', 'bi-info-circle'));
        $('#etaxFormSummary').html(view.forms.map(function (f) {
            const badge = f.issues.length ? '<span class="badge bg-danger">' + GL.esc(t('gl.etax.issueCount', [f.issues.length])) + '</span>'
                : f.hasRows ? '<span class="badge bg-success">' + GL.esc(t('gl.etax.ready')) + '</span>'
                    : '<span class="badge bg-secondary">' + GL.esc(t('gl.etax.noRows')) + '</span>';
            return '<tr><td><a href="#etaxForm' + f.code + '" class="etax-form-link" data-code="' + f.code + '">' + f.code + '</a> ' + GL.esc(f.name)
                + '</td><td>' + badge + '</td><td class="text-end">' + comma(f.detailTotal) + '</td><td class="text-end">' + comma(f.accountTotal)
                + '</td><td>' + (view.statementId && f.hasRows && !f.issues.length ? '<button type="button" class="btn btn-sm btn-outline-primary btn-etax-form" data-code="'
                + f.code + '"><i class="bi bi-download me-1"></i>CSV</button>' : '') + '</td></tr>';
        }).join(''));
        $('#etaxForms').html(view.forms.map(renderForm).join(''));
    }

    function renderForm(f) {
        return '<details class="card mb-2" id="etaxForm' + f.code + '" data-code="' + f.code + '"' + (open[f.code] || f.issues.length ? ' open' : '')
            + '><summary class="card-header fw-bold">' + f.code + ' ' + GL.esc(f.name) + '</summary><div class="card-body">'
            + '<ul class="list-unstyled small mb-2">' + notes(f.issues, 'text-danger', 'bi-exclamation-triangle')
            + notes(f.notices, 'text-warning-emphasis', 'bi-info-circle') + '</ul>'
            + f.sections.map(function (s) { return renderSection(f, s); }).join('') + '</div></details>';
    }

    function renderSection(f, s) {
        const shown = s.columns.slice(2);
        return '<div class="d-flex justify-content-between align-items-center mt-2 mb-1"><span class="small fw-bold">' + GL.esc(s.code) + ' ' + GL.esc(s.name)
            + '</span>' + (s.manual ? '<button type="button" data-gl-write class="btn btn-sm btn-outline-secondary btn-etax-row-add" data-form="' + f.code
            + '" data-section="' + s.code + '"><i class="bi bi-plus me-1"></i>' + GL.esc(t('gl.etax.addRow')) + '</button>' : '') + '</div>'
            + '<div class="table-responsive"><table class="table table-sm table-bordered small mb-0"><thead><tr><th></th>'
            + shown.map(function (c) { return '<th>' + GL.esc(c.name) + '</th>'; }).join('') + '<th></th></tr></thead><tbody>'
            + (s.rows.map(function (r, i) {
                const editable = r.status !== 'REST' && r.status !== 'TOTAL';
                return '<tr class="' + (r.status === 'TOTAL' ? 'table-light fw-bold' : r.status === 'LISTED' || r.status === 'REST' ? '' : 'text-muted') + '"><td class="text-nowrap">'
                    + GL.esc(SES.i18n.t('gl.etax.rowStatus.' + r.status, r.status)) + '</td>' + shown.map(function (c, k) {
                        const value = r.values[k + 2];
                        return c.type === 'AMOUNT' || c.type === 'RATE' ? '<td class="text-end text-nowrap">' + GL.esc(comma(value)) + '</td>'
                            : '<td>' + GL.esc(choice(c, value)) + '</td>';
                    }).join('') + '<td>' + (editable ? '<button type="button" data-gl-write class="btn btn-sm btn-outline-secondary text-nowrap btn-etax-row-edit" data-form="' + f.code
                    + '" data-section="' + s.code + '" data-index="' + i + '">' + GL.esc(t('common.edit')) + '</button>' : '') + '</td></tr>';
            }).join('') || '<tr><td colspan="' + (shown.length + 2) + '" class="text-center text-muted">' + GL.esc(t('gl.etax.noRows')) + '</td></tr>')
            + '</tbody></table></div>';
    }

    function choices(column) {
        return (column.allowedValues || '').split(',').filter(Boolean).map(function (x) {
            const at = x.indexOf(':');
            return { value: x.slice(0, at), label: x.slice(at + 1) };
        });
    }

    function choice(column, value) {
        const found = choices(column).find(function (c) { return c.value === value; });
        return found ? found.label : value;
    }

    function find(form, section) {
        const f = view.forms.find(function (x) { return x.code === form; });
        return { form: f, section: f.sections.find(function (x) { return x.code === section; }) };
    }

    function routesOf(form, section) {
        if (form.code === 'HOI090' && section.code === '9-1') return ['9-2', '9-3'];
        if (form.code === 'HOI100' && section.code === '10-1') return ['10-2'];
        return section.code === '15-1' ? ['15-1'] : [];
    }

    function edit(formCode, sectionCode, row) {
        const x = find(formCode, sectionCode);
        editing = { form: x.form, section: x.section, row: row };
        const auto = Boolean(row && row.sourceKey);
        const payroll = sectionCode === '14-3';
        // 帳簿の額と科目の列は変えられない（帳簿から作る行だけ）
        const fixed = auto && !payroll ? { HOI150: '支払賃借料', HOI160: '金額' }[formCode] || '期末現在高' : null;
        $('#etaxRowTitle').text(formCode + ' ' + sectionCode + ' ' + x.section.name);
        $('#etaxRowFixed').text(auto && !payroll ? t('gl.etax.ledgerAmount', [comma(row.amount)]) : '');
        $('#etaxRowFields').html(x.section.columns.map(function (c, i) {
            if (!c.editable || c.name === fixed || (auto && !payroll && c.name === '科目')) return '';
            const id = 'etaxField' + c.no;
            const value = row ? row.values[i] : '';
            const label = '<label class="form-label small mb-1" for="' + id + '">' + GL.esc(c.name) + '</label>';
            if (c.allowedValues) {
                return '<div class="col-md-4">' + label + '<select class="form-select form-select-sm etax-field" id="' + id + '" data-no="' + c.no + '"><option value=""></option>'
                    + choices(c).map(function (o) {
                        return '<option value="' + GL.esc(o.value) + '"' + (o.value === value ? ' selected' : '') + '>' + GL.esc(o.label) + '</option>';
                    }).join('') + '</select></div>';
            }
            const wide = c.type === 'ZENKAKU' && c.maxLength > 15;
            return '<div class="' + (wide ? 'col-md-12' : 'col-md-4') + '">' + label + '<input type="text" class="form-control form-control-sm etax-field" autocomplete="off" id="' + id
                + '" data-no="' + c.no + '" data-max="' + c.maxLength + '" data-type="' + c.type + '" value="' + GL.esc(value) + '">'
                + '<div class="form-text etax-count"></div></div>';
        }).join(''));
        const routes = auto && !payroll ? routesOf(x.form, x.section) : [];
        $('#etaxRowRouteBox').toggle(routes.length > 0);
        $('#etaxRowRoute').html('<option value="">' + GL.esc(t('gl.etax.routeNormal')) + '</option>' + routes.map(function (r) {
            const target = x.form.sections.find(function (s) { return s.code === r; });
            return '<option value="' + r + '">' + GL.esc(t('gl.etax.routeTo', [target.code, target.name])) + '</option>';
        }).join('')).val(row && row.route || '');
        $('#etaxRowAlwaysBox').toggle(auto && !payroll);
        $('#etaxRowAlways').prop('checked', Boolean(row && row.always));
        $('#btnEtaxRowDelete').toggleClass('d-none', !(row && row.id)).text(auto ? t('gl.etax.resetRow') : t('common.delete'));
        $('#etaxRowFields .etax-field').trigger('input');
        bootstrap.Modal.getOrCreateInstance(document.getElementById('etaxRowModal')).show();
    }

    /* 直す所の文言にある「短くした案」と同じ案を、押したときだけ入れる。 */
    function shorter(value, max) {
        const rules = [['株式会社', '（株）'], ['有限会社', '（有）'], ['合同会社', '（同）'], ['合資会社', '（資）'], ['合名会社', '（名）'],
            ['信用金庫', '（信）'], ['信用組合', '（信組）'], ['協同組合', '（協）'], ['普通預金', '普通'], ['　', '']];
        let s = value;
        rules.forEach(function (r) { if (Array.from(s).length > max) s = s.split(r[0]).join(r[1]); });
        return Array.from(s).slice(0, max).join('');
    }

    function saved() {
        bootstrap.Modal.getOrCreateInstance(document.getElementById('etaxRowModal')).hide();
        GL.notifyOk(t('gl.etax.saved'));
        load();
    }

    $(document).on('gl-etax:period', function (e, entityId, period) {
        periodId = period ? period.periodId : null;
        load();
    });
    document.getElementById('etaxForms').addEventListener('toggle', function (e) {
        if (e.target.dataset && e.target.dataset.code) open[e.target.dataset.code] = e.target.open;
    }, true);
    $('#etaxFormSummary').on('click', '.etax-form-link', function (e) {
        e.preventDefault();
        const target = document.getElementById('etaxForm' + $(this).data('code'));
        target.open = true;
        target.scrollIntoView({ behavior: 'smooth' });
    }).on('click', '.btn-etax-form', function () {
        GLEtax.download(base() + '/download?target=' + $(this).data('code'), $(this));
    });
    $('#btnEtaxDetailZip').on('click', function () { GLEtax.download(base() + '/download?target=ALL', $(this)); });
    $('#btnEtaxChecklist').on('click', function () { GLEtax.download(base() + '/checklist/download', $(this)); });
    $('#btnEtaxCopy').on('click', function () {
        const $b = $(this).prop('disabled', true);
        GL.api(base() + '/copy-previous', { method: 'POST' }).then(function (count) {
            GL.notifyOk(t('gl.etax.copied', [count]));
            load();
        }).fail(function (e) {
            GL.notifyError(e);
            $b.prop('disabled', false);
        });
    });
    $('#etaxForms').on('click', '.btn-etax-row-add', function () {
        edit($(this).data('form'), String($(this).data('section')), null);
    }).on('click', '.btn-etax-row-edit', function () {
        const $b = $(this);
        const section = String($b.data('section'));
        edit($b.data('form'), section, find($b.data('form'), section).section.rows[$b.data('index')]);
    });
    $('#etaxRowFields').on('input', 'input.etax-field', function () {
        if (this.dataset.type !== 'ZENKAKU') return;
        const max = Number(this.dataset.max);
        const length = Array.from(this.value.trim()).length;
        const $count = $(this).next('.etax-count').toggleClass('text-danger', length > max).text(length + ' / ' + max);
        if (length > max) {
            const plan = shorter(this.value.trim(), max);
            $('<button type="button" class="btn btn-link btn-sm p-0 ms-2 text-start etax-use-short"></button>').text(t('gl.etax.useShort', [plan])).attr('data-plan', plan).appendTo($count);
        }
    }).on('click', '.etax-use-short', function () {
        const plan = $(this).attr('data-plan');
        $(this).closest('.etax-count').prev('input').val(plan).trigger('input');
    });
    $('#btnEtaxRowSave').on('click', function () {
        const $b = $(this).prop('disabled', true);
        const row = editing.row;
        const values = {};
        $('#etaxRowFields .etax-field').each(function () { values[this.dataset.no] = this.value; });
        GL.api(base() + '/rows', {
            method: 'POST',
            json: {
                id: row ? row.id : null, version: row ? row.version : null, formCode: editing.form.code, sectionCode: editing.section.code,
                sourceKey: row ? row.sourceKey : null, values: values, always: $('#etaxRowAlwaysBox').is(':visible') && $('#etaxRowAlways').prop('checked'),
                route: $('#etaxRowRoute').val() || null
            }
        }).then(saved).fail(function (err) {
            GL.notifyError(err);
            if (err && (err.status === 409 || (err.res && err.res.code === 409))) {
                /* 他人が先に直した。閉じて読み直す（文言はサーバーの再読み込み案内）。 */
                bootstrap.Modal.getOrCreateInstance(document.getElementById('etaxRowModal')).hide();
                load();
            }
        }).always(function () { $b.prop('disabled', false); });
    });
    $('#btnEtaxRowDelete').on('click', function () {
        const $b = $(this);
        SES.util.confirm(t('gl.etax.deleteConfirm'), function () {
            $b.prop('disabled', true);
            /* 画面が持った version を送り、他人が直した後の行を古い画面から消さない。 */
            const version = editing.row.version != null ? '?version=' + encodeURIComponent(editing.row.version) : '';
            GL.api(base() + '/rows/' + editing.row.id + version, { method: 'DELETE' }).then(saved)
                .fail(function (err) {
                    GL.notifyError(err);
                    if (err && (err.status === 409 || (err.res && err.res.code === 409))) {
                        bootstrap.Modal.getOrCreateInstance(document.getElementById('etaxRowModal')).hide();
                        load();
                    }
                })
                .always(function () { $b.prop('disabled', false); });
        });
    });
});
