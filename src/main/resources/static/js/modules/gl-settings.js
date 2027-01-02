/* 会計設定・会計期間・勘定科目・税区分・ひな形・履歴 */
$(function () {
    'use strict';
    const tt = function (key, args) { return SES.i18n.t(key, args || []); };

    let entityId = null;
    let periods = [];
    let accounts = [];
    let settings = [];
    // 開いた設定の id と version（保存で送り返す。#1675）
    // id があると、適用開始日を別の既存設定の日付へ変えた場合を更新競合と区別できる。
    let settingId = null;
    let settingVersion = null;
    let periodVersion = null;
    let accountVersion = null;

    function syncExemptGuard() {
        const payer = $('#setTaxPayerType').val();
        const $method = $('#setTaxMethod');
        if (payer === 'EXEMPT') {
            $method.val('INCLUSIVE');
            $method.find('option[value="EXCLUSIVE"]').prop('disabled', true);
        } else {
            $method.find('option[value="EXCLUSIVE"]').prop('disabled', false);
        }
    }

    function loadAll() {
        if (!entityId) return;
        loadSettings();
        loadPeriods();
        loadAccounts();
        loadTaxCodes();
        loadTemplates();
        loadPostingRules();
        loadFreeeDateDiffs();
        loadExpenseCategories();
        loadHistory();
    }

    function fillSettingForm(s) {
        settingId = s.id != null ? s.id : null;
        settingVersion = s.version != null ? s.version : null;
        $('#setEffectiveFrom').val(s.effectiveFrom || '');
        $('#setBookkeepingStart').val(s.bookkeepingStartDate || '');
        $('#setTaxPayerType').val(s.taxPayerType || 'TAXABLE');
        $('#setTaxMethod').val(s.taxAccountingMethod || 'EXCLUSIVE');
        $('#setRoundingMode').val(s.taxRoundingMode || 'DOWN');
        $('#setCycleMonths').val(String(s.normalBusinessCycleMonths || 2));
        $('#setCycleDays').val(s.normalBusinessCycleDays || '');
        $('#setAutoPostingStart').val(s.autoPostingStartDate || '');
        $('#setDeprFreq').val(s.depreciationPostingFrequency || 'YEAR_END');
        $('#setOutsourcingSec').val(s.outsourcingDisplaySection || 'COST_OF_SALES');
        $('#setSmallAmountEnabled').prop('checked', s.smallAmountExceptionEnabled !== 0);
        syncExemptGuard();
    }

    function loadSettings() {
        GL.api('/api/general-ledger/settings/current?legalEntityId=' + entityId).then(function (s) {
            if (!s) {
                $('#glNotConfiguredBanner').removeClass('d-none');
                settingId = null;
                settingVersion = null;
                $('#setEffectiveFrom').val(GL.today());
                $('#setBookkeepingStart').val(GL.today());
            } else {
                $('#glNotConfiguredBanner').addClass('d-none');
                fillSettingForm(s);
            }
        }).fail(GL.notifyError);

        GL.api('/api/general-ledger/settings?legalEntityId=' + entityId).then(function (list) {
            settings = list || [];
            const $b = $('#glSettingHistoryBody').empty();
            if (settings.length === 0) {
                $b.append('<tr><td colspan="7" class="text-center text-muted py-3">' + GL.esc(tt('gl.js.empty')) + '</td></tr>');
                return;
            }
            settings.forEach(function (s) {
                $b.append('<tr><td>' + GL.esc(s.effectiveFrom) + '</td><td>' + GL.esc(s.bookkeepingStartDate) + '</td>'
                    + '<td>' + GL.esc(GL.label('taxPayerType', s.taxPayerType)) + '</td><td>' + GL.esc(GL.label('taxAccountingMethod', s.taxAccountingMethod)) + '</td>'
                    + '<td>' + GL.esc(GL.label('taxRoundingMode', s.taxRoundingMode)) + '</td>'
                    + '<td>' + GL.esc(tt('gl.settings.js.cycleMonths', [s.normalBusinessCycleMonths]))
                    + (s.normalBusinessCycleDays ? ' / ' + GL.esc(tt('gl.settings.js.cycleDays', [s.normalBusinessCycleDays])) : '') + '</td>'
                    + '<td><button type="button" data-gl-write class="btn btn-sm btn-outline-primary btn-edit-setting" data-id="' + s.id + '">' + GL.esc(tt('common.edit')) + '</button></td></tr>');
            });
        }).fail(GL.notifyError);

        GL.api('/api/general-ledger/meta').then(function (m) {
            if (m && m.defaultFiscalYearStartMonth) {
                $('#glFiscalHint').text(tt('gl.settings.js.fiscalHint', [m.defaultFiscalYearStartMonth]));
            }
        });
    }

    function loadPeriods() {
        GL.api('/api/general-ledger/periods?legalEntityId=' + entityId).then(function (list) {
            periods = list || [];
            const $b = $('#glPeriodBody').empty();
            if (periods.length === 0) {
                $b.append('<tr><td colspan="7" class="text-center text-muted py-3">' + GL.esc(tt('gl.js.empty')) + '</td></tr>');
                return;
            }
            periods.forEach(function (p) {
                const editBtn = p.status === 'FINALIZED' ? ''
                    : '<button type="button" data-gl-write class="btn btn-sm btn-outline-primary btn-edit-period" data-id="' + p.id + '">' + GL.esc(tt('common.edit')) + '</button>';
                $b.append('<tr><td>' + GL.esc(p.periodNumber) + '</td><td>' + GL.esc(p.name) + '</td>'
                    + '<td>' + GL.esc(p.startDate) + '</td><td>' + GL.esc(p.endDate) + '</td>'
                    + '<td><span class="badge bg-secondary">' + GL.esc(GL.label('periodStatus', p.status)) + '</span></td>'
                    + '<td>' + GL.esc(p.taxFiledDate || '—') + '</td><td>' + editBtn + '</td></tr>');
            });
        }).fail(GL.notifyError);
    }

    function loadAccounts() {
        GL.api('/api/general-ledger/accounts?legalEntityId=' + entityId + '&includeDisabled=true').then(function (list) {
            accounts = list || [];
            renderPostingRules();
            const $b = $('#glAccountBody').empty();
            if (accounts.length === 0) {
                $b.append('<tr><td colspan="10" class="text-center text-muted py-3">' + GL.esc(tt('gl.settings.js.accountsEmpty')) + '</td></tr>');
                return;
            }
            accounts.forEach(function (a) {
                const etaxBadge = a.hasEtaxCode
                    ? '<span class="badge bg-success">' + GL.esc(a.etaxAccountCode) + '</span>'
                    : '<span class="badge bg-light text-muted">' + GL.esc(tt('gl.settings.js.notSet')) + '</span>';
                const usedBadge = a.usedInPostedEntry
                    ? '<span class="badge bg-info text-dark">' + GL.esc(tt('gl.settings.js.inUse')) + '</span>'
                    : '<span class="text-muted small">—</span>';
                const delBtn = a.usedInPostedEntry ? ''
                    : ' <button type="button" data-gl-write class="btn btn-sm btn-outline-danger btn-del-acct" data-id="' + a.id + '">' + GL.esc(tt('common.delete')) + '</button>';
                const disabledBadge = a.enabled === 0
                    ? ' <span class="badge bg-secondary">' + GL.esc(tt('gl.account.disabled')) + '</span>' : '';
                $b.append('<tr><td><code>' + GL.esc(a.code) + '</code></td><td>' + GL.esc(a.name) + disabledBadge + '</td>'
                    + '<td>' + GL.esc(GL.label('accountCategory', a.category)) + '</td><td>' + GL.esc(GL.label('displaySection', a.displaySection)) + '</td>'
                    + '<td>' + GL.esc(GL.label('normalBalance', a.normalBalance)) + '</td><td>' + GL.esc(GL.label('subledgerType', a.subledgerType)) + '</td>'
                    + '<td>' + etaxBadge + '</td><td>' + GL.esc(a.sortOrder != null ? a.sortOrder : '') + '</td><td>' + usedBadge + '</td>'
                    + '<td><button type="button" data-gl-write class="btn btn-sm btn-outline-primary btn-edit-acct" data-id="' + a.id + '">' + GL.esc(tt('common.edit')) + '</button>' + delBtn + '</td></tr>');
            });
        }).fail(GL.notifyError);
    }

    function loadTaxCodes() {
        const asOf = $('#glTaxAsOf').val() || GL.today();
        GL.api('/api/general-ledger/tax-codes?asOf=' + encodeURIComponent(asOf)).then(function (list) {
            const $b = $('#glTaxBody').empty();
            if (!list || list.length === 0) {
                $b.append('<tr><td colspan="7" class="text-center text-muted py-3">' + GL.esc(tt('gl.js.empty')) + '</td></tr>');
                return;
            }
            list.forEach(function (t) {
                const ratePct = (Number(t.taxRate) * 100).toFixed(2).replace(/\.00$/, '') + '%';
                const natPct = (Number(t.nationalRate) * 100).toFixed(2) + '%';
                const locPct = (Number(t.localRate) * 100).toFixed(2) + '%';
                const dedPct = (Number(t.deductibleRatio) * 100).toFixed(0) + '%';
                const periodStr = GL.esc(t.effectiveFrom) + ' 〜 ' + GL.esc(t.effectiveTo || tt('gl.settings.js.noExpiry'));
                const nextStr = t.nextChangeDate
                    ? GL.esc(t.nextChangeDate) + ' (' + (Number(t.nextTaxRate) * 100).toFixed(0) + '% / ' + tt('gl.settings.js.deduction', [(Number(t.nextDeductibleRatio) * 100).toFixed(0)]) + ')'
                    : '—';
                $b.append('<tr><td><code>' + GL.esc(t.code) + '</code></td><td>' + GL.esc(t.name) + '</td>'
                    + '<td>' + ratePct + '</td><td class="small">' + natPct + ' / ' + locPct + '</td>'
                    + '<td>' + dedPct + '</td><td class="small">' + periodStr + '</td><td class="small">' + nextStr + '</td></tr>');
            });
        }).fail(GL.notifyError);
    }

    function loadTemplates() {
        GL.api('/api/general-ledger/templates').then(function (list) {
            const $b = $('#glTemplateBody').empty();
            if (!list || list.length === 0) {
                $b.append('<tr><td colspan="5" class="text-center text-muted py-3">' + GL.esc(tt('gl.js.empty')) + '</td></tr>');
                return;
            }
            list.forEach(function (t) {
                const linesDesc = (t.lines || []).map(function (l) {
                    return GL.esc(l.side === 'DEBIT' ? tt('gl.settings.js.debitShort') : tt('gl.settings.js.creditShort')) + ':' + GL.esc(l.accountCode) + ' ' + GL.esc(l.description || '');
                }).join(' / ');
                $b.append('<tr><td><code>' + GL.esc(t.templateCode) + '</code></td><td>' + GL.esc(t.name) + '</td>'
                    + '<td>' + GL.esc(t.defaultSummary) + '</td>'
                    + '<td>' + (t.recurringMonthly === 1 ? GL.esc(tt('gl.settings.js.monthlyDay', [t.recurringDay || ''])) : '—') + '</td>'
                    + '<td class="small">' + linesDesc + '</td></tr>');
            });
        }).fail(GL.notifyError);
    }

    const HISTORY_OPERATIONS = {
        CREATE: 'gl.history.op.CREATE', INIT: 'gl.history.op.INIT', UPDATE: 'gl.history.op.UPDATE',
        DISABLE: 'gl.history.op.DISABLE', DELETE: 'gl.history.op.DELETE'
    };
    const HISTORY_LABEL_GROUPS = {
        taxPayerType: 'taxPayerType', taxAccountingMethod: 'taxAccountingMethod', taxRoundingMode: 'taxRoundingMode',
        category: 'accountCategory', displaySection: 'displaySection', outsourcingDisplaySection: 'displaySection',
        normalBalance: 'normalBalance', subledgerType: 'subledgerType'
    };
    const HISTORY_VALUE_KEYS = {
        depreciationTreatment: {
            NORMAL: 'gl.fa.js.treatment.NORMAL', LUMP_SUM_3Y: 'gl.fa.js.treatment.LUMP_SUM_3Y', SME_IMMEDIATE: 'gl.fa.js.treatment.SME_IMMEDIATE',
            EXPENSE: 'gl.fa.js.treatment.EXPENSE', DEFERRED_ARBITRARY: 'gl.fa.js.treatment.DEFERRED_ARBITRARY'
        },
        depreciationMethod: {
            DECLINING_BALANCE_200: 'gl.fa.js.method.DECLINING_BALANCE_200', STRAIGHT_LINE: 'gl.fa.js.method.STRAIGHT_LINE',
            LUMP_SUM_3Y: 'gl.fa.js.method.LUMP_SUM_3Y', IMMEDIATE: 'gl.fa.js.method.IMMEDIATE', ARBITRARY: 'gl.fa.js.method.ARBITRARY'
        },
        assetKind: { TANGIBLE: 'gl.fa.js.kind.TANGIBLE', INTANGIBLE: 'gl.fa.js.kind.INTANGIBLE', DEFERRED: 'gl.fa.js.kind.DEFERRED' },
        depreciationPostingFrequency: { YEAR_END: 'gl.setting.deprFreq.yearEnd', MONTHLY: 'gl.setting.deprFreq.monthly' },
        taxCalculationMethod: { GENERAL: 'gl.historyField.taxCalc.GENERAL' },
        depositSource: { FREEE: 'gl.bank.sourceFreee', CSV: 'gl.bank.sourceCsv' },
        source: { ISSUER_PROFILE: 'gl.historyField.source.ISSUER_PROFILE', ORGANIZATION: 'gl.historyField.source.ORGANIZATION' },
        disposalType: { SALE: 'gl.historyField.disposal.SALE', RETIREMENT: 'gl.historyField.disposal.RETIREMENT' },
        entityType: {
            CORPORATE: 'bpCompany.entityType.CORPORATE', INDIVIDUAL: 'bpCompany.entityType.INDIVIDUAL',
            FREELANCE: 'bpCompany.entityType.FREELANCE', PROVISIONAL: 'bpCompany.entityType.PROVISIONAL'
        },
        accountType: { ORDINARY: 'bpCompany.bankAccount.type.ORDINARY', CURRENT: 'bpCompany.bankAccount.type.CURRENT' },
        approvalStatus: {
            PENDING: 'bpCompany.bankAccount.approval.PENDING', APPROVED: 'bpCompany.bankAccount.approval.APPROVED',
            REJECTED: 'bpCompany.bankAccount.approval.REJECTED'
        }
    };
    const BP_STATUS = {
        ACTIVE: 'bpCompany.status.ACTIVE', INACTIVE: 'bpCompany.status.INACTIVE', SUSPENDED: 'bpCompany.status.SUSPENDED',
        DRAFT: 'bpCompany.status.DRAFT', CLOSED: 'bpCompany.status.CLOSED'
    };
    const HISTORY_FLAGS = ['enabled', 'smallAmountExceptionEnabled', 'eltReportFlag', 'defaultFlag', 'deleted'];
    const HISTORY_AMOUNTS = ['acquisitionCost', 'salePriceExclTax'];

    /** 変更前後のJSONから、変わった項目だけを「項目: 前 → 後」で出す。 */
    function historyDiff(h) {
        const labels = {
            companyName: SES.i18n.t('gl.historyField.name', '名称'), legalName: SES.i18n.t('gl.historyField.name', '名称'), name: SES.i18n.t('gl.historyField.name', '名称'),
            companyNameKana: SES.i18n.t('gl.historyField.kana', 'カナ'), nameKana: SES.i18n.t('gl.historyField.kana', 'カナ'),
            address: SES.i18n.t('gl.historyField.address', '住所'), addressLine1: SES.i18n.t('gl.historyField.address', '住所'),
            addressLine2: SES.i18n.t('gl.historyField.address2', '住所2'),
            postalCode: SES.i18n.t('gl.historyField.postalCode', '郵便番号'),
            corporateNumber: SES.i18n.t('gl.historyField.corporateNumber', '法人番号'),
            registrationNumber: SES.i18n.t('gl.historyField.registrationNumber', '登録番号'), invoiceRegistrationNumber: SES.i18n.t('gl.historyField.registrationNumber', '登録番号'),
            invoiceRegDate: SES.i18n.t('gl.historyField.registrationDate', '登録日'),
            invoiceCancelDate: SES.i18n.t('gl.historyField.cancelDate', '取消日'),
            bankName: SES.i18n.t('gl.historyField.bankName', '銀行'), bankNameOverride: SES.i18n.t('gl.historyField.bankName', '銀行'),
            branchName: SES.i18n.t('gl.historyField.branchName', '支店'), branchNameOverride: SES.i18n.t('gl.historyField.branchName', '支店'),
            branchNumber: SES.i18n.t('gl.historyField.branchNumber', '支店番号'),
            accountType: SES.i18n.t('gl.historyField.accountType', '口座種別'), accountTypeOverride: SES.i18n.t('gl.historyField.accountType', '口座種別'),
            accountNumber: SES.i18n.t('gl.historyField.accountNumber', '口座番号'), accountNumberOverride: SES.i18n.t('gl.historyField.accountNumber', '口座番号'), maskedLabel: SES.i18n.t('gl.historyField.accountNumber', '口座番号'),
            accountHolder: SES.i18n.t('gl.historyField.accountHolder', '口座名義'), accountHolderKana: SES.i18n.t('gl.historyField.accountHolder', '口座名義'), accountHolderKanaOverride: SES.i18n.t('gl.historyField.accountHolder', '口座名義'),
            assetCode: SES.i18n.t('gl.historyField.assetCode', '管理番号'),
            entityType: SES.i18n.t('gl.historyField.entityType', '事業者の種別'),
            depreciationTreatment: SES.i18n.t('gl.historyField.depreciationTreatment', '償却の扱い'),
            depreciationMethod: SES.i18n.t('gl.historyField.depreciationMethod', '償却方法'),
            assetKind: SES.i18n.t('gl.historyField.assetKind', '資産区分'),
            source: SES.i18n.t('gl.historyField.source', '登録元'),
            legalEntityId: SES.i18n.t('gl.historyField.legalEntityId', '法人の番号'),
            bpCompanyId: SES.i18n.t('gl.historyField.bpCompanyId', 'BP会社の番号'),
            defaultFlag: SES.i18n.t('gl.historyField.defaultFlag', '既定の口座'),
            depositSource: SES.i18n.t('gl.historyField.depositSource', '入金の取込方法'),
            disposalType: SES.i18n.t('gl.historyField.disposalType', '除却・売却の種別'),
            salePriceExclTax: SES.i18n.t('gl.historyField.salePrice', '売却価額（税抜）'),
            deleted: SES.i18n.t('gl.historyField.deleted', '削除'),
            assetCategory: SES.i18n.t('gl.historyField.assetCategory', '細分類'),
            acquisitionDate: SES.i18n.t('gl.historyField.acquisitionDate', '取得日'),
            inServiceDate: SES.i18n.t('gl.historyField.inServiceDate', '供用日'),
            acquisitionCost: SES.i18n.t('gl.historyField.acquisitionCost', '取得価額'),
            usefulLifeYears: SES.i18n.t('gl.historyField.usefulLifeYears', '耐用年数'),
            location: SES.i18n.t('gl.historyField.location', '設置場所'),
            disposalDate: SES.i18n.t('gl.historyField.disposalDate', '除却・売却日'),
            status: SES.i18n.t('gl.historyField.status', '状態'), approvalStatus: SES.i18n.t('gl.historyField.status', '状態'),
            validFrom: SES.i18n.t('gl.historyField.validFrom', '適用の始まり'), effectiveFrom: SES.i18n.t('gl.historyField.validFrom', '適用の始まり'),
            validTo: SES.i18n.t('gl.historyField.validTo', '適用の終わり'), effectiveTo: SES.i18n.t('gl.historyField.validTo', '適用の終わり'),
            // 会計の設定・会計期間・勘定科目・固定資産の申告の項目（#1728）
            bookkeepingStartDate: tt('gl.setting.bookkeepingStart'),
            autoPostingStartDate: tt('gl.setting.autoPostingStart'),
            taxAccountingMethod: tt('gl.setting.taxAccountingMethod'),
            taxPayerType: tt('gl.setting.taxPayerType'),
            taxCalculationMethod: tt('gl.setting.taxCalcMethod'),
            smallAmountExceptionEnabled: tt('gl.setting.smallAmountException'),
            depreciationPostingFrequency: tt('gl.setting.deprFreq'),
            outsourcingDisplaySection: tt('gl.setting.outsourcingSec'),
            taxRoundingMode: tt('gl.setting.roundingMode'),
            normalBusinessCycleMonths: tt('gl.setting.cycleMonths'),
            normalBusinessCycleDays: tt('gl.setting.cycleDays'),
            code: tt('gl.account.code'),
            category: tt('gl.account.category'),
            displaySection: tt('gl.account.displaySection'),
            normalBalance: tt('gl.account.normalBalance'),
            subledgerType: tt('gl.account.subledgerType'),
            defaultTaxCode: tt('gl.account.defaultTax'),
            etaxAccountCode: tt('gl.historyField.etaxCode'),
            detailStatementType: tt('gl.account.detailType'),
            sortOrder: tt('gl.account.sortOrder'),
            enabled: tt('gl.account.enabled'),
            periodNumber: tt('gl.period.number'),
            startDate: tt('gl.period.startDate'),
            endDate: tt('gl.period.endDate'),
            taxFiledDate: tt('gl.period.taxFiledDate'),
            eltDepreciableType: tt('gl.eltax.type'),
            eltSubmissionGroupCode: tt('gl.eltax.groupCode'),
            eltSubmissionOfficeCode: tt('gl.eltax.officeCode'),
            eltSubmissionName: tt('gl.eltax.submissionName'),
            eltReportFlag: tt('gl.eltax.declaration'),
            eltReportReason: tt('gl.eltax.declarationReason'),
            eltQuantity: tt('gl.eltax.quantity'),
            eltOwnerCode: tt('gl.eltax.ownerCode'),
            tenantId: tt('gl.historyField.tenantId'), id: tt('gl.historyField.id')
        };
        function parse(json) {
            try {
                return JSON.parse(json || '{}') || {};
            } catch (e) {
                return {};
            }
        }
        function shown(v) {
            return v === null || v === undefined || v === '' ? '—' : (typeof v === 'object' ? JSON.stringify(v) : String(v));
        }
        // 項目の値も画面の言葉にし、金額には桁区切りを付ける（#1728）
        function shownField(key, v) {
            if (v === null || v === undefined || v === '') return '—';
            const group = HISTORY_LABEL_GROUPS[key];
            if (key === 'status' && h.masterType === 'BP_COMPANY') return BP_STATUS[v] ? tt(BP_STATUS[v]) : shown(v);
            if (key === 'status') return GL.label(h.masterType === 'PERIOD' ? 'periodStatus' : 'fixedAssetStatus', v);
            if (group) return GL.label(group, v);
            if (HISTORY_VALUE_KEYS[key] && HISTORY_VALUE_KEYS[key][v]) return tt(HISTORY_VALUE_KEYS[key][v]);
            if (HISTORY_FLAGS.indexOf(key) >= 0) return tt(Number(v) === 1 || v === true ? 'gl.historyField.yes' : 'gl.historyField.no');
            if (HISTORY_AMOUNTS.indexOf(key) >= 0 && !Number.isNaN(Number(v))) return GL.yen(v);
            return shown(v);
        }
        const before = parse(h.beforeJson);
        const after = parse(h.afterJson);
        const changed = Object.keys(Object.assign({}, before, after)).filter(function (key) {
            return shown(before[key]) !== shown(after[key]);
        }).map(function (key) {
            return GL.esc((labels[key] || key) + ': ' + shownField(key, before[key]) + ' → ' + shownField(key, after[key]));
        });
        if (changed.length <= 3) return changed.join('<br>') || '—';
        // 項目が多い行は畳み、一覧の高さを抑える（#1728）
        return '<details><summary>' + GL.esc(tt('gl.history.op.details', [changed.length])) + '</summary>' + changed.join('<br>') + '</details>';
    }

    function historyTypeLabel(type) {
        return $('#glHistoryType option').filter(function () { return this.value === type; }).text() || type;
    }

    function loadHistory() {
        const type = $('#glHistoryType').val() || '';
        const url = '/api/general-ledger/master-history?legalEntityId=' + entityId + (type ? '&masterType=' + encodeURIComponent(type) : '');
        GL.api(url).then(function (list) {
            const $b = $('#glHistoryBody').empty();
            if (!list || list.length === 0) {
                $b.append('<tr><td colspan="6" class="text-center text-muted py-3">' + GL.esc(tt('gl.js.empty')) + '</td></tr>');
                return;
            }
            list.forEach(function (h) {
                $b.append('<tr><td class="small text-nowrap">' + GL.esc((h.changedAt || '').replace('T', ' ').slice(0, 19)) + '</td>'
                    + '<td>' + GL.esc(historyTypeLabel(h.masterType)) + '</td><td>' + GL.esc(HISTORY_OPERATIONS[h.operation] ? tt(HISTORY_OPERATIONS[h.operation]) : h.operation) + '</td>'
                    + '<td>' + GL.esc(h.changedByName || '') + '</td><td>' + GL.esc(h.reason || '') + '</td>'
                    + '<td class="small" style="max-width:480px;word-break:break-all;">'
                    + historyDiff(h) + '</td></tr>');
            });
        }).fail(GL.notifyError);
    }

    $('#setTaxPayerType').on('change', syncExemptGuard);
    $('#glTaxAsOf').val(GL.today()).on('change', loadTaxCodes);
    $('#glTemplateMonth').val(GL.currentMonth());
    $('#glHistoryType').on('change', loadHistory);

    $('#glSettingForm').on('submit', function (e) {
        e.preventDefault();
        GL.api('/api/general-ledger/settings', {
            method: 'POST',
            json: {
                id: settingId,
                legalEntityId: entityId,
                effectiveFrom: $('#setEffectiveFrom').val(),
                bookkeepingStartDate: $('#setBookkeepingStart').val(),
                taxPayerType: $('#setTaxPayerType').val(),
                taxAccountingMethod: $('#setTaxMethod').val(),
                taxCalculationMethod: 'GENERAL',
                taxRoundingMode: $('#setRoundingMode').val(),
                normalBusinessCycleMonths: Number($('#setCycleMonths').val()),
                normalBusinessCycleDays: $('#setCycleDays').val() ? Number($('#setCycleDays').val()) : null,
                autoPostingStartDate: $('#setAutoPostingStart').val() || null,
                depreciationPostingFrequency: $('#setDeprFreq').val() || 'YEAR_END',
                outsourcingDisplaySection: $('#setOutsourcingSec').val() || 'COST_OF_SALES',
                smallAmountExceptionEnabled: $('#setSmallAmountEnabled').is(':checked') ? 1 : 0,
                reason: $('#setReason').val() || null,
                version: settingVersion
            }
        }).then(function () {
            GL.notifyOk(tt('gl.settings.js.settingSaved'));
            loadSettings();
            loadHistory();
        }).fail(GL.notifyError);
    });

    $(document).on('click', '.btn-edit-setting', function () {
        const id = Number($(this).data('id'));
        const s = settings.find(function (x) { return x.id === id; });
        if (!s) return;
        fillSettingForm(s);
        document.getElementById('glSettingForm').scrollIntoView({ behavior: 'smooth', block: 'start' });
    });

    $('#btnNewPeriod').on('click', function () {
        if (!entityId) { GL.notifyWarn(SES.i18n.t('error.gl.validation.legalEntityRequired', '法人を指定してください。')); return; }
        $('#perId').val('');
        periodVersion = null;
        $('#perNumber').val(periods.length + 1);
        $('#perName').val('第' + (periods.length + 1) + '期');
        $('#perStart').val('');
        $('#perEnd').val('');
        $('#perReason').val('');
        new bootstrap.Modal('#glPeriodModal').show();
    });

    $(document).on('click', '.btn-edit-period', function () {
        const id = Number($(this).data('id'));
        const p = periods.find(function (x) { return x.id === id; });
        if (!p) return;
        $('#perId').val(p.id);
        periodVersion = p.version != null ? p.version : null;
        $('#perNumber').val(p.periodNumber);
        $('#perName').val(p.name);
        $('#perStart').val(p.startDate);
        $('#perEnd').val(p.endDate);
        $('#perReason').val('');
        new bootstrap.Modal('#glPeriodModal').show();
    });

    $('#btnSavePeriod').on('click', function () {
        const id = $('#perId').val();
        const body = {
            legalEntityId: entityId,
            periodNumber: Number($('#perNumber').val()),
            name: $('#perName').val(),
            startDate: $('#perStart').val(),
            endDate: $('#perEnd').val(),
            reason: $('#perReason').val() || null,
            version: periodVersion
        };
        GL.api(id ? '/api/general-ledger/periods/' + id : '/api/general-ledger/periods', {
            method: id ? 'PUT' : 'POST',
            json: body
        }).then(function () {
            bootstrap.Modal.getInstance(document.getElementById('glPeriodModal')).hide();
            GL.notifyOk(tt('gl.settings.js.periodSaved'));
            loadPeriods();
            loadHistory();
        }).fail(GL.notifyError);
    });

    $('#btnInitAccounts').on('click', function () {
        if (!entityId) { GL.notifyWarn(SES.i18n.t('error.gl.validation.legalEntityRequired', '法人を指定してください。')); return; }
        GL.api('/api/general-ledger/accounts/initialize-defaults?legalEntityId=' + entityId, { method: 'POST' })
            .then(function (res) {
                GL.notifyOk(tt('gl.settings.js.initialAccountsInserted', [res.inserted]));
                loadAccounts();
                loadHistory();
            }).fail(GL.notifyError);
    });

    $('#btnNewAccount').on('click', function () {
        $('#acctId').val('');
        accountVersion = null;
        $('#acctCode,#acctName,#acctKana,#acctDefaultTax,#acctEtax,#acctDetailType,#acctValidTo,#acctReason,#acctSortOrder').val('');
        $('#acctEnabled').prop('checked', true);
        $('#acctValidFrom').val('2000-01-01');
        $('#acctCategory,#acctNormal').prop('disabled', false);
        $('#acctCode').prop('disabled', false);
        new bootstrap.Modal('#glAccountModal').show();
    });

    $(document).on('click', '.btn-edit-acct', function () {
        const id = Number($(this).data('id'));
        const a = accounts.find(function (x) { return x.id === id; });
        if (!a) return;
        $('#acctId').val(a.id);
        accountVersion = a.version != null ? a.version : null;
        $('#acctCode').val(a.code).prop('disabled', a.usedInPostedEntry);
        $('#acctName').val(a.name);
        $('#acctKana').val(a.nameKana || '');
        $('#acctCategory').val(a.category).prop('disabled', a.usedInPostedEntry);
        $('#acctSection').val(a.displaySection);
        $('#acctNormal').val(a.normalBalance).prop('disabled', a.usedInPostedEntry);
        $('#acctSubledger').val(a.subledgerType);
        $('#acctDefaultTax').val(a.defaultTaxCode || '');
        $('#acctEtax').val(a.etaxAccountCode || '');
        $('#acctDetailType').val(a.detailStatementType || '');
        $('#acctValidFrom').val(a.validFrom || '2000-01-01');
        $('#acctValidTo').val(a.validTo || '');
        $('#acctSortOrder').val(a.sortOrder != null ? a.sortOrder : '');
        $('#acctEnabled').prop('checked', a.enabled !== 0);
        $('#acctReason').val('');
        new bootstrap.Modal('#glAccountModal').show();
    });

    // 科目区分に合う表示区分だけを選べるようにする（#1852）。GlFoundationServiceImpl の SECTIONS_BY_CATEGORY と同じ内容
    const SECTIONS_BY_CATEGORY = {
        ASSET: ['CURRENT_ASSET', 'FIXED_ASSET', 'DEFERRED_ASSET'],
        LIABILITY: ['CURRENT_LIABILITY', 'FIXED_LIABILITY'],
        EQUITY: ['EQUITY'],
        REVENUE: ['REVENUE', 'NON_OPERATING_INCOME', 'EXTRAORDINARY_INCOME'],
        EXPENSE: ['COST_OF_SALES', 'SGA', 'NON_OPERATING_EXPENSE', 'EXTRAORDINARY_EXPENSE', 'INCOME_TAX']
    };
    function syncSectionOptions() {
        const allowed = SECTIONS_BY_CATEGORY[$('#acctCategory').val()] || [];
        const select = document.getElementById('acctSection');
        if (!select) return;
        Array.from(select.options).forEach(function (option) {
            option.disabled = option.hidden = allowed.indexOf(option.value) < 0;
        });
        if (allowed.indexOf(select.value) < 0 && allowed.length) select.value = allowed[0];
    }
    $('#acctCategory').on('change', syncSectionOptions);
    $('#glAccountModal').on('show.bs.modal', syncSectionOptions);

    $('#btnSaveAccount').on('click', function () {
        const id = $('#acctId').val();
        const body = {
            legalEntityId: entityId,
            code: $('#acctCode').val(),
            name: $('#acctName').val(),
            nameKana: $('#acctKana').val() || null,
            category: $('#acctCategory').val(),
            displaySection: $('#acctSection').val(),
            normalBalance: $('#acctNormal').val(),
            subledgerType: $('#acctSubledger').val(),
            defaultTaxCode: $('#acctDefaultTax').val() || null,
            etaxAccountCode: $('#acctEtax').val() || null,
            detailStatementType: $('#acctDetailType').val() || null,
            validFrom: $('#acctValidFrom').val() || '2000-01-01',
            validTo: $('#acctValidTo').val() || null,
            // 空欄は未送信として、新規はコード数値の既定・編集は既存値を保持する
            sortOrder: $('#acctSortOrder').val() === '' ? null : Number($('#acctSortOrder').val()),
            enabled: $('#acctEnabled').is(':checked') ? 1 : 0,
            reason: $('#acctReason').val() || null,
            version: accountVersion
        };
        GL.api(id ? '/api/general-ledger/accounts/' + id : '/api/general-ledger/accounts', {
            method: id ? 'PUT' : 'POST',
            json: body
        }).then(function () {
            bootstrap.Modal.getInstance(document.getElementById('glAccountModal')).hide();
            GL.notifyOk(tt('gl.settings.js.accountSaved'));
            loadAccounts();
            loadHistory();
        }).fail(GL.notifyError);
    });

    $(document).on('click', '.btn-del-acct', function () {
        const id = Number($(this).data('id'));
        Swal.fire({
            title: tt('gl.settings.js.deleteAccountTitle'),
            icon: 'warning',
            showCancelButton: true,
            confirmButtonText: tt('common.delete'),
            cancelButtonText: tt('common.cancel')
        }).then(function (r) {
            if (!r.isConfirmed) return;
            GL.api('/api/general-ledger/accounts/' + id, { method: 'DELETE' }).then(function () {
                GL.notifyOk(tt('common.deleted'));
                loadAccounts();
                loadHistory();
            }).fail(GL.notifyError);
        });
    });

    $('#btnGenRecurring').on('click', function () {
        const month = $('#glTemplateMonth').val();
        if (!month) return;
        GL.api('/api/general-ledger/templates/generate-monthly?legalEntityId=' + entityId + '&workMonth=' + encodeURIComponent(month), {
            method: 'POST'
        }).then(function (res) {
            const created = Number((res && res.created) || 0);
            const pending = Number((res && res.pending) || 0);
            if (pending > 0) {
                GL.notifyWarn(tt('gl.settings.js.draftsCreatedPending', [created, pending]));
            } else {
                GL.notifyOk(tt('gl.settings.js.draftsCreated', [created]));
            }
        }).fail(GL.notifyError);
    });

    let postingRules = null;
    let postingTaxCodes = [];

    /* 科目はコードを覚えていなくても選べるよう、名前付きの選択欄にする（#1728）。
       無効科目でも、規則が今使っている科目は残す（保存で消さないため）。 */
    function ruleAccountSelect(side, current, label) {
        const used = current || '';
        let known = !used;
        const options = accounts.filter(function (a) {
            return a.enabled !== 0 || a.code === used;
        }).map(function (a) {
            if (a.code === used) known = true;
            return '<option value="' + GL.esc(a.code) + '"' + (a.code === used ? ' selected' : '') + '>'
                + GL.esc(a.code + ' ' + a.name + (a.enabled === 0 ? '（' + tt('gl.account.disabled') + '）' : '')) + '</option>';
        }).join('');
        return '<select class="form-select form-select-sm rule-' + side + '" style="min-width:180px" aria-label="' + GL.esc(label) + '">'
            + '<option value="">—</option>'
            + (known ? '' : '<option value="' + GL.esc(used) + '" selected>' + GL.esc(used) + '</option>')
            + options + '</select>';
    }

    function loadPostingRules() {
        const requested = entityId;
        GL.api('/api/general-ledger/tax-codes').then(function (codes) {
            postingTaxCodes = codes || [];
            return GL.api('/api/general-ledger/posting-rules?legalEntityId=' + requested);
        }).then(function (list) {
            if (requested !== entityId) return;
            postingRules = list || [];
            renderPostingRules();
        }).fail(GL.notifyError);
    }

    function renderPostingRules() {
        const list = postingRules;
        if (!list) return;
        const $b = $('#glPostingRuleBody').empty();
        if (list.length === 0) {
            $b.append('<tr><td colspan="6" class="text-center text-muted py-3">' + GL.esc(SES.i18n.t('common.noData', 'データがありません')) + '</td></tr>');
            return;
        }
        list.forEach(function (r) {
            $b.append('<tr><td><code>' + GL.esc(r.ruleCode) + '</code></td>'
                + '<td>' + GL.esc(r.name) + ' <span class="text-muted small">(' + GL.esc(GL.label('postingEventType', r.eventType)) + ')</span></td>'
                + '<td>' + ruleAccountSelect('debit', r.debitAccountCode, tt('gl.autoRules.debitOf', [r.name])) + '</td>'
                + '<td>' + ruleAccountSelect('credit', r.creditAccountCode, tt('gl.autoRules.creditOf', [r.name])) + '</td>'
                + '<td class="small">' + GL.esc(GL.taxCodeLabel(postingTaxCodes, r.taxCode)) + '</td>'
                + '<td><button type="button" data-gl-write class="btn btn-sm btn-outline-primary btn-save-rule" data-code="' + GL.esc(r.ruleCode) + '">' + GL.esc(SES.i18n.t('common.save', '保存')) + '</button></td></tr>');
        });
    }

    function loadFreeeDateDiffs() {
        GL.api('/api/general-ledger/auto-posting/freee-date-diffs?legalEntityId=' + entityId).then(function (list) {
            const $b = $('#glFreeeDiffBody').empty();
            if (!list || list.length === 0) {
                $b.append('<tr><td colspan="5" class="text-center text-muted py-3">' + GL.esc(SES.i18n.t('gl.freeeDiff.empty', '差異はありません')) + '</td></tr>');
                return;
            }
            list.forEach(function (d) {
                $b.append('<tr><td>' + GL.esc(d.invoiceNo || d.invoiceId) + '</td>'
                    + '<td>' + GL.esc(d.billingMonth || '') + '</td>'
                    + '<td>' + GL.esc(d.sentIssueDate || '—') + '</td>'
                    + '<td>' + GL.esc(d.expectedRevenueDate || '—') + '</td>'
                    + '<td class="small">' + GL.esc(d.reason || '') + '</td></tr>');
            });
        }).fail(GL.notifyError);
    }

    function expenseTaxCodeLabel(code) {
        if (!code) return '—';
        const map = {
            PUR_10_INV: ['expense.taxCode.pur10Inv', '10% 適格請求書あり'],
            PUR_10_NO_INV: ['expense.taxCode.pur10NoInv', '10% 経過措置'],
            PUR_FOOD_INV: ['expense.taxCode.purFoodInv', '飲食料品 軽減'],
            PUR_FOOD_NO_INV: ['expense.taxCode.purFoodNoInv', '飲食料品 軽減・登録なし'],
            PUR_8_REDUCED: ['expense.taxCode.pur8Reduced', '8% 軽減税率'],
            PUR_NEWSPAPER_8: ['expense.taxCode.purNewspaper8', '新聞 8%'],
            NON_TAXABLE: ['expense.taxCode.nonTaxable', '非課税'],
            OUT_OF_SCOPE: ['expense.taxCode.outOfScope', '不課税・対象外']
        };
        const entry = map[code];
        return entry ? SES.i18n.t(entry[0], entry[1]) : code;
    }

    function expenseLedgerOnlyLabel(reason) {
        const key = reason || 'NONE';
        const map = {
            NONE: ['expense.ledgerOnly.none', '適用なし'],
            PUBLIC_TRANSIT: ['expense.ledgerOnly.publicTransit', '公共交通機関（3万円未満）'],
            SMALL_AMOUNT: ['expense.ledgerOnly.smallAmount', '少額特例（1万円未満）'],
            BUSINESS_TRIP: ['expense.ledgerOnly.businessTrip', '出張旅費等特例'],
            COMMUTE: ['expense.ledgerOnly.commute', '通勤手当特例'],
            VENDING: ['expense.ledgerOnly.vending', '自動販売機等（3万円未満）']
        };
        const entry = map[key];
        return entry ? SES.i18n.t(entry[0], entry[1]) : key;
    }

    function loadExpenseCategories() {
        GL.api('/api/general-ledger/expense-categories?legalEntityId=' + entityId).then(function (list) {
            const $b = $('#glExpenseCatBody').empty();
            if (!list || list.length === 0) {
                $b.append('<tr><td colspan="5" class="text-center text-muted py-3">' + GL.esc(SES.i18n.t('common.noData', 'データがありません')) + '</td></tr>');
                return;
            }
            list.forEach(function (c) {
                $b.append('<tr><td><code>' + GL.esc(c.categoryCode) + '</code></td>'
                    + '<td>' + GL.esc(c.name) + '</td>'
                    + '<td><code>' + GL.esc(c.accountCode) + '</code></td>'
                    + '<td>' + GL.esc(expenseTaxCodeLabel(c.defaultTaxCode)) + '</td>'
                    + '<td class="small">' + GL.esc(expenseLedgerOnlyLabel(c.defaultLedgerOnlyReason)) + '</td></tr>');
            });
        }).fail(GL.notifyError);
    }

    $(document).on('click', '.btn-save-rule', function () {
        const $tr = $(this).closest('tr');
        const code = $(this).data('code');
        if (!$tr.find('.rule-debit').val() || !$tr.find('.rule-credit').val()) {
            GL.notifyWarn(tt('error.gl.postingRule.accountRequired'));
            return;
        }
        GL.api('/api/general-ledger/posting-rules/' + encodeURIComponent(code), {
            method: 'PUT',
            json: {
                legalEntityId: entityId,
                debitAccountCode: $tr.find('.rule-debit').val().trim() || null,
                creditAccountCode: $tr.find('.rule-credit').val().trim() || null
            }
        }).then(function () {
            GL.notifyOk(SES.i18n.t('common.saved', '保存しました'));
            loadPostingRules();
            loadHistory();
        }).fail(GL.notifyError);
    });

    $('#btnRunBackfill').on('click', function () {
        if (!entityId) { GL.notifyWarn(SES.i18n.t('error.gl.validation.legalEntityRequired', '法人を指定してください。')); return; }
        const from = $('#bfFrom').val();
        const to = $('#bfTo').val();
        const params = new URLSearchParams({ legalEntityId: entityId });
        if (from) params.set('fromDate', from);
        if (to) params.set('toDate', to);
        GL.api('/api/general-ledger/auto-posting/backfill?' + params.toString(), { method: 'POST' })
            .then(function (r) {
                const msg = SES.i18n.t('gl.backfill.result', [r.enqueued || 0, r.posted || 0, r.stopped || 0, r.skipped || 0],
                    '対象: ' + (r.enqueued || 0) + ' / 作成: ' + (r.posted || 0) + ' / 停止: ' + (r.stopped || 0) + ' / スキップ: ' + (r.skipped || 0));
                $('#glBackfillResult').text(msg);
                GL.notifyOk(msg);
            }).fail(GL.notifyError);
    });

    $('#btnReloadFreeeDiffs').on('click', loadFreeeDateDiffs);

    $('#btnNewExpenseCat').on('click', function () {
        Swal.fire({
            title: SES.i18n.t('gl.expenseCat.add', '種別を追加'),
            html: '<input id="ecCode" class="swal2-input" placeholder="' + GL.esc(SES.i18n.t('gl.expenseCat.code', '種別コード')) + '">'
                + '<input id="ecName" class="swal2-input" placeholder="' + GL.esc(SES.i18n.t('gl.tax.name', '名称')) + '">'
                + '<input id="ecAcct" class="swal2-input" placeholder="' + GL.esc(SES.i18n.t('gl.account.code', '勘定科目コード')) + '">'
                + '<input id="ecTax" class="swal2-input" placeholder="PUR_10_INV">',
            showCancelButton: true,
            confirmButtonText: SES.i18n.t('common.save', '保存'),
            cancelButtonText: SES.i18n.t('common.cancel', 'キャンセル'),
            preConfirm: function () {
                const code = document.getElementById('ecCode').value.trim();
                const acct = document.getElementById('ecAcct').value.trim();
                if (!code || !acct) {
                    Swal.showValidationMessage(SES.i18n.t('common.required', '必須項目を入力してください'));
                    return false;
                }
                return {
                    legalEntityId: entityId,
                    categoryCode: code,
                    name: document.getElementById('ecName').value.trim() || code,
                    accountCode: acct,
                    defaultTaxCode: document.getElementById('ecTax').value.trim() || null
                };
            }
        }).then(function (res) {
            if (!res.isConfirmed || !res.value) return;
            GL.api('/api/general-ledger/expense-categories', { method: 'POST', json: res.value }).then(function () {
                GL.notifyOk(SES.i18n.t('common.saved', '保存しました'));
                loadExpenseCategories();
            }).fail(GL.notifyError);
        });
    });

    GL.loadLegalEntities('#glLegalEntitySelect', function (id) {
        entityId = id;
        loadAll();
    }).then(function (id) {
        entityId = id;
        loadAll();
    }).fail(GL.notifyError);
});
