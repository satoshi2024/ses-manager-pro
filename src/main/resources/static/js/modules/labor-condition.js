/**
 * 労働条件カード（#1257〜#1258）。要員詳細と候補者詳細で共用する。
 * 編集は管理者・HR、マネージャーは参照のみ（賃金等はAPI応答に含まれない）、
 * 営業にはカード自体を出さない。確定した版は変えられず、新しい版を作る。
 */
(function () {
    'use strict';
    let targetType = null;
    let targetId = null;
    let canEdit = false;
    let itemsById = {};
    let editingId = null;
    let editingVersion = null;
    let noticeConditionId = null;
    let copySourceId = null;
    let receiptDeliveryId = null;
    let legalEntitiesLoaded = false;
    let legalEntitiesResolved = false;
    let editingPreviousId = null;
    // 一覧の読み込み完了前は「労働条件が無い」と判定しない（#1333）。
    let loaded = false;
    let loadCallbacks = [];

    const FIELDS = [
        {name: 'revisionReason', label: 'laborCondition.reason', type: 'select', options: [{value: 'HIRE', label: 'laborCondition.reason.HIRE'}, {value: 'RENEWAL', label: 'laborCondition.reason.RENEWAL'}, {value: 'CHANGE', label: 'laborCondition.reason.CHANGE'}, {value: 'INDEFINITE_CONVERSION', label: 'laborCondition.reason.INDEFINITE_CONVERSION'}, {value: 'MIGRATION', label: 'laborCondition.reason.MIGRATION'}]},
        {name: 'contractConclusionDate', label: 'laborCondition.contractConclusionDate', type: 'date'},
        {name: 'termType', label: 'laborCondition.termType', type: 'select', options: [{value: 'INDEFINITE', label: 'laborCondition.term.INDEFINITE'}, {value: 'FIXED_TERM', label: 'laborCondition.term.FIXED_TERM'}]},
        {name: 'effectiveFrom', label: 'laborCondition.effectiveFrom', type: 'date'},
        {name: 'effectiveTo', label: 'laborCondition.effectiveTo', type: 'date'},
        {name: 'contractStartDate', label: 'laborCondition.contractStartDate', type: 'date'},
        {name: 'contractEndDate', label: 'laborCondition.contractEndDate', type: 'date'},
        {name: 'continuousStartDate', label: 'laborCondition.continuousStartDate', type: 'date'},
        {name: 'legalEntityId', label: 'laborCondition.legalEntityId', type: 'legalEntity'},
        {name: 'probationFlag', label: 'laborCondition.probationFlag', type: 'flag'},
        {name: 'probationDetail', label: 'laborCondition.probationDetail', type: 'text'},
        {name: 'renewalType', label: 'laborCondition.renewalType', type: 'select', options: [{value: 'AUTOMATIC', label: 'laborCondition.renewalType.AUTOMATIC'}, {value: 'POSSIBLE', label: 'laborCondition.renewalType.POSSIBLE'}, {value: 'NONE', label: 'laborCondition.renewalType.NONE'}, {value: 'OTHER', label: 'laborCondition.renewalType.OTHER'}]},
        {name: 'renewalCriteria', label: 'laborCondition.renewalCriteria', type: 'text'},
        {name: 'renewalLimitType', label: 'laborCondition.renewalLimitType', type: 'select', options: [{value: 'NONE', label: 'laborCondition.renewalLimitType.NONE'}, {value: 'COUNT', label: 'laborCondition.renewalLimitType.COUNT'}, {value: 'TOTAL_YEARS', label: 'laborCondition.renewalLimitType.TOTAL_YEARS'}]},
        {name: 'renewalLimitValue', label: 'laborCondition.renewalLimitValue', type: 'number'},
        {name: 'renewalLimitExplanationDate', label: 'laborCondition.renewalLimitExplanationDate', type: 'date'},
        {name: 'conversionOpportunityDetail', label: 'laborCondition.conversionOpportunityDetail', type: 'text'},
        {name: 'conversionConditionChangeFlag', label: 'laborCondition.conversionConditionChangeFlag', type: 'flag'},
        {name: 'conversionConditionDetail', label: 'laborCondition.conversionConditionDetail', type: 'text'},
        {name: 'specialExceptionType', label: 'laborCondition.specialExceptionType', type: 'select', options: [{value: 'NONE', label: 'laborCondition.specialExceptionType.NONE'}, {value: 'HIGHLY_SKILLED', label: 'laborCondition.specialExceptionType.HIGHLY_SKILLED'}, {value: 'POST_RETIREMENT', label: 'laborCondition.specialExceptionType.POST_RETIREMENT'}]},
        {name: 'specialExceptionDetail', label: 'laborCondition.specialExceptionDetail', type: 'text'},
        {name: 'specialExceptionEndDate', label: 'laborCondition.specialExceptionEndDate', type: 'date'},
        {name: 'workplaceInitial', label: 'laborCondition.workplaceInitial', type: 'text'},
        {name: 'workplaceScope', label: 'laborCondition.workplaceScope', type: 'text'},
        {name: 'jobInitial', label: 'laborCondition.jobInitial', type: 'text'},
        {name: 'jobScope', label: 'laborCondition.jobScope', type: 'text'},
        {name: 'workStartTime', label: 'laborCondition.workStartTime', type: 'time'},
        {name: 'workEndTime', label: 'laborCondition.workEndTime', type: 'time'},
        {name: 'breakMinutes', label: 'laborCondition.breakMinutes', type: 'number'},
        {name: 'breakDetail', label: 'laborCondition.breakDetail', type: 'text'},
        {name: 'workStyle', label: 'laborCondition.workStyle', type: 'select', options: [{value: 'FIXED', label: 'laborCondition.workStyle.FIXED'}, {value: 'VARIABLE', label: 'laborCondition.workStyle.VARIABLE'}, {value: 'FLEX', label: 'laborCondition.workStyle.FLEX'}, {value: 'DEEMED', label: 'laborCondition.workStyle.DEEMED'}, {value: 'DISCRETIONARY', label: 'laborCondition.workStyle.DISCRETIONARY'}, {value: 'SHIFT', label: 'laborCondition.workStyle.SHIFT'}]},
        {name: 'weeklyScheduledHours', label: 'laborCondition.weeklyScheduledHours', type: 'number'},
        {name: 'shortTimeFlag', label: 'laborCondition.shortTimeFlag', type: 'flag'},
        {name: 'dispatchWorkerFlag', label: 'laborCondition.dispatchWorkerFlag', type: 'flag'},
        {name: 'overtimeFlag', label: 'laborCondition.overtimeFlag', type: 'flag'},
        {name: 'overtimeDetail', label: 'laborCondition.overtimeDetail', type: 'text'},
        {name: 'holidaysDetail', label: 'laborCondition.holidaysDetail', type: 'text'},
        {name: 'leaveDetail', label: 'laborCondition.leaveDetail', type: 'text'},
        {name: 'wageType', label: 'laborCondition.wageType', type: 'select', options: [{value: 'MONTHLY', label: 'laborCondition.wageType.MONTHLY'}, {value: 'DAILY', label: 'laborCondition.wageType.DAILY'}, {value: 'HOURLY', label: 'laborCondition.wageType.HOURLY'}, {value: 'ANNUAL', label: 'laborCondition.wageType.ANNUAL'}, {value: 'PIECE', label: 'laborCondition.wageType.PIECE'}]},
        {name: 'wageAmount', label: 'laborCondition.wageAmount', type: 'number'},
        {name: 'overtimePremiumRate', label: 'laborCondition.overtimePremiumRate', type: 'number'},
        {name: 'holidayPremiumRate', label: 'laborCondition.holidayPremiumRate', type: 'number'},
        {name: 'lateNightPremiumRate', label: 'laborCondition.lateNightPremiumRate', type: 'number'},
        {name: 'wageClosingDay', label: 'laborCondition.wageClosingDay', type: 'text'},
        {name: 'wagePaymentDay', label: 'laborCondition.wagePaymentDay', type: 'text'},
        {name: 'wagePaymentMethod', label: 'laborCondition.wagePaymentMethod', type: 'text'},
        {name: 'deductionFlag', label: 'laborCondition.deductionFlag', type: 'flag'},
        {name: 'deductionDetail', label: 'laborCondition.deductionDetail', type: 'text'},
        {name: 'salaryRaiseFlag', label: 'laborCondition.salaryRaiseFlag', type: 'flag'},
        {name: 'salaryRaiseDetail', label: 'laborCondition.salaryRaiseDetail', type: 'text'},
        {name: 'bonusFlag', label: 'laborCondition.bonusFlag', type: 'flag'},
        {name: 'bonusDetail', label: 'laborCondition.bonusDetail', type: 'text'},
        {name: 'retirementAllowanceFlag', label: 'laborCondition.retirementAllowanceFlag', type: 'flag'},
        {name: 'retirementAllowanceDetail', label: 'laborCondition.retirementAllowanceDetail', type: 'text'},
        {name: 'retirementAge', label: 'laborCondition.retirementAge', type: 'number'},
        {name: 'retirementDetail', label: 'laborCondition.retirementDetail', type: 'area'},
        {name: 'continuedEmploymentDetail', label: 'laborCondition.continuedEmploymentDetail', type: 'area'},
        {name: 'resignationNoticeDays', label: 'laborCondition.resignationNoticeDays', type: 'number'},
        {name: 'dismissalGroundsDetail', label: 'laborCondition.dismissalGroundsDetail', type: 'area'},
        {name: 'socialInsuranceDetail', label: 'laborCondition.socialInsuranceDetail', type: 'text'},
        {name: 'employmentInsuranceDetail', label: 'laborCondition.employmentInsuranceDetail', type: 'text'},
        {name: 'consultationContactDetail', label: 'laborCondition.consultationContactDetail', type: 'text'},
        {name: 'explanationRequestContactDetail', label: 'laborCondition.explanationRequestContactDetail', type: 'text'},
        {name: 'workRulesLocation', label: 'laborCondition.workRulesLocation', type: 'text'},
        {name: 'migrationPaperDeliveredDate', label: 'laborCondition.migrationPaperDeliveredDate', type: 'date'},
        {name: 'migrationDeliveryMethod', label: 'laborCondition.migrationDeliveryMethod', type: 'text'},
        {name: 'remarks', label: 'laborCondition.remarks', type: 'area'}
    ];

    // 区切りの見出し（#1462）。from は区切りの最初の欄。
    const SECTIONS = [
        {id: 'term', from: 'revisionReason', label: 'laborCondition.section.term', fallback: '期間'},
        {id: 'renewal', from: 'renewalType', label: 'laborCondition.section.renewal', fallback: '更新・無期転換'},
        {id: 'work', from: 'workplaceInitial', label: 'laborCondition.section.work', fallback: '就業の場所と業務'},
        {id: 'hours', from: 'workStartTime', label: 'laborCondition.section.hours', fallback: '労働時間・休日・休暇'},
        {id: 'wage', from: 'wageType', label: 'laborCondition.section.wage', fallback: '賃金'},
        {id: 'retirement', from: 'retirementAge', label: 'laborCondition.section.retirement', fallback: '退職'},
        {id: 'other', from: 'socialInsuranceDetail', label: 'laborCondition.section.other', fallback: '保険・窓口・その他'}
    ];
    // 有期の時だけ使う欄。
    const FIXED_TERM_ONLY = ['contractEndDate', 'renewalType', 'renewalCriteria', 'renewalLimitType',
        'renewalLimitValue', 'renewalLimitExplanationDate', 'conversionOpportunityDetail',
        'conversionConditionChangeFlag', 'conversionConditionDetail', 'specialExceptionType',
        'specialExceptionDetail', 'specialExceptionEndDate'];

    function formValue(name) {
        const el = document.getElementById('lc-' + name);
        return el && el.value ? String(el.value).trim() : '';
    }

    /** 確定に必須の欄。サーバーの LaborConditionServiceImpl.validateForConfirm と揃える。 */
    function requiredFields() {
        const names = ['revisionReason', 'termType', 'effectiveFrom', 'contractStartDate'];
        const reason = formValue('revisionReason');
        if (reason !== 'CHANGE' && reason !== 'MIGRATION') names.push('contractConclusionDate');
        if (formValue('termType') === 'FIXED_TERM') names.push('contractEndDate');
        if (!formValue('weeklyScheduledHours')) names.push('workStartTime', 'workEndTime');
        if (renewalLimitTightened()) names.push('renewalLimitExplanationDate');
        return names;
    }

    /** 前の版より更新の上限を新しく付けた・短くしたか（サーバーの renewalLimitTightened と揃える）。 */
    function renewalLimitTightened() {
        const previous = editingPreviousId != null ? itemsById[editingPreviousId] : null;
        const type = formValue('renewalLimitType');
        if (!previous || !type || type === 'NONE') return false;
        if (!previous.renewalLimitType || previous.renewalLimitType === 'NONE') return true;
        const value = formValue('renewalLimitValue');
        return previous.renewalLimitType === type && previous.renewalLimitValue != null
            && value !== '' && Number(value) < Number(previous.renewalLimitValue);
    }

    /** 今の選び方では使わない欄か。 */
    function notApplicable(name) {
        if (formValue('termType') === 'INDEFINITE' && FIXED_TERM_ONLY.indexOf(name) >= 0) return true;
        switch (name) {
        case 'probationDetail': return formValue('probationFlag') !== '1';
        case 'renewalLimitValue': return ['', 'NONE'].indexOf(formValue('renewalLimitType')) >= 0;
        case 'conversionConditionDetail': return formValue('conversionConditionChangeFlag') !== '1';
        case 'specialExceptionDetail':
        case 'specialExceptionEndDate': return ['', 'NONE'].indexOf(formValue('specialExceptionType')) >= 0;
        case 'migrationPaperDeliveredDate':
        case 'migrationDeliveryMethod': return formValue('revisionReason') !== 'MIGRATION';
        default: return false;
        }
    }

    /** 使わない欄を隠す。値が入っている欄は、気付かずに保存されないよう隠さない。 */
    function updateVisibility() {
        const required = requiredFields();
        const shown = {};
        let section = null;
        FIELDS.forEach(function (f) {
            const start = SECTIONS.find(function (s) { return s.from === f.name; });
            if (start) section = start.id;
            const hidden = notApplicable(f.name) && !formValue(f.name) && required.indexOf(f.name) < 0;
            $('#lc-field-' + f.name).toggleClass('d-none', hidden);
            if (!hidden) shown[section] = true;
        });
        SECTIONS.forEach(function (s) {
            $('#lc-section-' + s.id).toggleClass('d-none', !shown[s.id]);
        });
    }

    /** 必須の印と、確定に足りない項目の数・名前を出す。 */
    function updateRequired() {
        const names = requiredFields();
        FIELDS.forEach(function (f) {
            $('#lc-req-' + f.name).toggleClass('d-none', names.indexOf(f.name) < 0);
        });
        const missing = names.filter(function (name) { return !formValue(name); });
        $('#lc-missing').toggleClass('text-warning', missing.length > 0)
            .toggleClass('text-success', missing.length === 0)
            .text(missing.length
                ? t2('laborCondition.missingForConfirm',
                    [missing.length, missing.map(function (name) {
                        return t(FIELDS.find(function (f) { return f.name === name; }).label, name);
                    }).join('、')], '確定に足りない項目: {0}件（{1}）')
                : t('laborCondition.readyForConfirm', '確定に必須の項目はすべて入っています'));
    }

    /** 誰の労働条件かを窓の題に出す（#1462）。 */
    function updateTitle() {
        const name = String($(targetType === 'candidate' ? '#info-name' : '#det-name').text() || '').trim();
        $('#lc-modal-title').text(name && name !== '-'
            ? t2('laborCondition.modalTitleFor', [name], '労働条件（{0}）')
            : t('laborCondition.cardTitle', '労働条件'));
    }

    function t2(key, args, fallback) { return SES.i18n.t(key, args, fallback); }
    function t(key, fallback) { return SES.i18n.t(key, fallback); }
    function esc(v) { return SES.escapeHtml(v == null ? '' : String(v)); }

    function load() {
        const card = document.getElementById('labor-condition-card');
        if (!card) return;
        targetType = card.getAttribute('data-target-type');
        targetId = new URLSearchParams(window.location.search).get('id');
        if (!targetId) return;
        const param = targetType === 'candidate' ? 'candidateId' : 'engineerId';
        $.ajax({
            url: '/api/labor-conditions?' + param + '=' + encodeURIComponent(targetId),
            method: 'GET',
            success: function (res) {
                if (res.code === 200 && res.data) render(res.data);
                else renderError(res.message);
            },
            error: function (xhr) {
                // 読み込めなかった時は「無い」前提の案内を出さない（#1333）。
                if (!loaded) loadCallbacks = [];
                renderError(xhr.responseJSON && xhr.responseJSON.message);
            }
        });
    }

    function markLoaded() {
        loaded = true;
        const callbacks = loadCallbacks;
        loadCallbacks = [];
        callbacks.forEach(function (cb) { cb(); });
    }

    function renderError(message) {
        // 読み込めない時に「まだ登録されていません」と出さず、その場で読み直せるようにする（#1453）。
        $('#labor-condition-list').html(
            '<li class="list-group-item bg-transparent text-danger small py-3 text-center"><span role="alert">'
            + esc(message || t('common.listLoadFailed', '読み込めませんでした')) + '</span> '
            + btn('LaborConditionCard.reload()', t('common.listRetry', 'もう一度')) + '</li>');
    }

    function render(data) {
        canEdit = data.canEdit === true;
        $('#labor-condition-add').prop('disabled', !canEdit);
        $('#labor-condition-readonly').toggleClass('d-none', canEdit);
        const diffs = data.dispatchDifferences || [];
        $('#labor-condition-difference')
            .toggleClass('d-none', diffs.length === 0)
            .text(diffs.length ? t('laborCondition.dispatchDifference',
                '派遣の雇用条件と食い違う項目があります') + ': ' + diffs.map(fieldLabel).join('、') : '');
        const items = data.items || [];
        itemsById = {};
        items.forEach(function (item) { itemsById[item.id] = item; });
        markLoaded();
        if (!items.length) {
            $('#labor-condition-list').html(
                '<li class="list-group-item bg-transparent text-muted small py-3 text-center">'
                + esc(t('laborCondition.empty', '労働条件はまだ登録されていません')) + '</li>');
            return;
        }
        $('#labor-condition-list').html(items.map(function (item) {
            const current = data.currentId === item.id
                ? ' <span class="badge bg-success">' + esc(t('laborCondition.current', '現在の版')) + '</span>' : '';
            const status = item.status === 'CONFIRMED'
                ? '<span class="badge bg-primary">' + esc(t('laborCondition.confirmed', '確定')) + '</span>'
                : '<span class="badge bg-secondary">' + esc(t('laborCondition.draft', '下書き')) + '</span>';
            const notice = item.status === 'CONFIRMED' && item.revisionReason !== 'MIGRATION'
                ? (item.noticeDelivered
                    ? ' <span class="badge bg-success">' + esc(t('laborCondition.noticeDelivered', '通知書交付済み')) + '</span>'
                    : ' <span class="badge bg-warning text-dark">' + esc(t('laborCondition.noticeUndelivered', '通知書未交付')) + '</span>')
                : '';
            const revert = item.status === 'DRAFT' && item.remarks
                && item.remarks.indexOf('【自動作成】') >= 0
                ? ' <span class="badge bg-warning text-dark">'
                    + esc(t('laborCondition.revertDraft', '復帰版（自動作成）')) + '</span>' : '';
            const changed = (item.changedFields && item.changedFields.length)
                ? '<div class="text-muted small">' + esc(t('laborCondition.changedFields', '前の版との違い'))
                    + ': ' + esc(item.changedFields.map(fieldLabel).join('、')) + '</div>' : '';
            let buttons = '';
            if (canEdit) {
                if (item.status === 'DRAFT') {
                    buttons += btn('LaborConditionCard.openEdit(' + item.id + ')', t('laborCondition.edit', '編集'))
                        + btn('LaborConditionCard.confirm(' + item.id + ')', t('laborCondition.confirm', '確定する'))
                        + btn('LaborConditionCard.remove(' + item.id + ')', t('laborCondition.delete', '削除'));
                } else {
                    buttons += btn('LaborConditionCard.copy(' + item.id + ')', t('laborCondition.copy', '新しい版を作る'));
                    if (item.revisionReason !== 'MIGRATION') {
                        buttons += btn('LaborConditionCard.openNotice(' + item.id + ')',
                            t('laborNotice.generate', '通知書を作って渡す'));
                    }
                }
            }
            return '<li class="list-group-item bg-transparent text-light py-3">'
                // 左の文に最低限の幅（240px）を確保し、収まらなければボタンを
                // 下の行へ回す（#1473。ボタン側を縮まない固定にすると狭いカードで
                // 左の文が数十pxまで潰れて日付が途中で折れる）。
                + '<div class="d-flex flex-wrap justify-content-between align-items-start gap-2">'
                + '<div style="flex:1 1 240px;min-width:0">'
                + status + current + notice + revert
                + ' <span class="fw-bold">' + esc(t('laborCondition.reason.' + item.revisionReason, item.revisionReason)) + '</span>'
                + ' <span class="text-muted small text-nowrap">' + esc(item.effectiveFrom || '-') + ' 〜 ' + esc(item.effectiveTo || '-') + '</span>'
                + '<div class="small">' + esc(t('laborCondition.term.' + item.termType, item.termType || ''))
                + ' <span class="text-nowrap">' + esc(item.contractStartDate || '-') + ' 〜 ' + esc(item.contractEndDate || '-') + '</span></div>'
                + '<div class="small text-muted text-break">' + esc(item.workplaceInitial || '') + ' / ' + esc(item.jobInitial || '')
                + ' / ' + esc(item.workStartTime || '') + '〜' + esc(item.workEndTime || '') + '</div>'
                + changed + '</div><div class="d-flex flex-wrap gap-1 justify-content-end ms-auto">' + buttons + '</div></div></li>';
        }).join(''));
    }

    function btn(onclick, label) {
        return '<button type="button" class="btn btn-sm btn-outline-info px-2 text-nowrap tap-target-32" onclick="'
            + onclick + '">' + esc(label) + '</button>';
    }

    function buildForm() {
        const container = document.getElementById('lc-fields');
        if (!container) return;
        if (container.dataset.built) {
            loadLegalEntities(); // 前回失敗していれば取り直す
            return;
        }
        container.dataset.built = '1';
        container.innerHTML = FIELDS.map(function (f) {
            const cls = 'form-control form-control-dark bg-secondary text-white border-dark';
            const selCls = 'form-select form-select-dark bg-secondary text-white border-dark';
            let input;
            if (f.type === 'select' || f.type === 'flag' || f.type === 'legalEntity') {
                let options = '<option value=""></option>';
                if (f.type === 'flag') {
                    options += '<option value="1">' + esc(t('common.yes', 'はい')) + '</option>'
                        + '<option value="0">' + esc(t('common.no', 'いいえ')) + '</option>';
                } else if (f.options) {
                    options += f.options.map(function (o) {
                        return '<option value="' + esc(o.value) + '">' + esc(t(o.label, o.value)) + '</option>';
                    }).join('');
                }
                input = '<select id="lc-' + f.name + '" class="' + selCls + '">' + options + '</select>';
            } else if (f.type === 'area') {
                input = '<textarea id="lc-' + f.name + '" rows="2" class="' + cls + '"></textarea>';
            } else {
                const type = f.type === 'date' ? 'date' : (f.type === 'number' ? 'number' : 'text');
                const step = f.type === 'number' ? ' step="any" min="0"' : '';
                // 時刻は 24:00（終業）も入るため type="time" にせず、形の目安だけ出す。
                // 形の判定はサーバーが行い、項目名を出して断る（#1335）。
                const ph = f.type === 'time'
                    ? ' placeholder="09:00" inputmode="numeric" pattern="[0-9]{1,2}:[0-9]{2}"' : '';
                input = '<input type="' + type + '"' + step + ph + ' id="lc-' + f.name + '" class="' + cls + '">';
            }
            const wide = f.type === 'area' ? 'col-12' : 'col-md-4';
            const section = SECTIONS.find(function (s) { return s.from === f.name; });
            const heading = section
                ? '<h6 class="col-12 text-white fw-bold border-bottom border-secondary pb-1 mt-4 mb-0" id="lc-section-'
                    + section.id + '">' + esc(t(section.label, section.fallback)) + '</h6>' : '';
            return heading + '<div class="' + wide + '" id="lc-field-' + f.name
                + '"><label class="form-label text-muted small" for="lc-'
                + f.name + '">' + esc(t(f.label, f.name))
                + ' <span class="text-danger d-none" id="lc-req-' + f.name + '">*</span></label>' + input + '</div>';
        }).join('');
        container.addEventListener('input', updateRequired);
        // 打っている途中の欄が消えないよう、隠す判定は選び直した時だけ行う。
        container.addEventListener('change', function (e) {
            if (e.target && e.target.tagName === 'SELECT') updateVisibility();
            updateRequired();
        });
        ['lc-overtimePremiumRate', 'lc-holidayPremiumRate', 'lc-lateNightPremiumRate']
            .forEach(function (id) {
                const premium = document.getElementById(id);
                if (premium) premium.addEventListener('input', checkPremium);
            });
        loadLegalEntities();
    }

    /** 名前を取れなかった法人は、番号ではなくその旨を出す（#1450）。 */
    function nameUnresolvedLegalEntity() {
        const select = document.getElementById('lc-legalEntityId');
        if (!select) return;
        Array.from(select.options).forEach(function (o) {
            if (o.dataset && o.dataset.pending) {
                o.textContent = t('laborCondition.legalEntityUnknown', '（法人の名前を取得できません）');
            }
        });
    }

    function loadLegalEntities() {
        if (legalEntitiesLoaded) return;
        legalEntitiesLoaded = true;
        $.ajax({
            url: '/api/autocomplete/legal-entities', method: 'GET',
            success: function (res) {
                const select = document.getElementById('lc-legalEntityId');
                if (!select || !res.data) return;
                const current = select.value;
                res.data.forEach(function (o) {
                    // 先に仮の選択肢があれば、足さずに名前へ直す（#1450）。
                    let option = Array.from(select.options)
                        .find(function (x) { return x.value === String(o.id); });
                    if (!option) {
                        option = document.createElement('option');
                        option.value = o.id;
                        select.appendChild(option);
                    }
                    option.textContent = o.name;
                    delete option.dataset.pending;
                });
                if (current) select.value = current;
                legalEntitiesResolved = true;
                nameUnresolvedLegalEntity();
            },
            error: function () {
                // 次に窓を開いた時に取り直す。
                legalEntitiesLoaded = false;
                nameUnresolvedLegalEntity();
            }
        });
    }

    function allowanceRow(a) {
        a = a || {};
        const cls = 'form-control form-control-dark bg-secondary text-white border-dark';
        return '<div class="row g-2 mb-2 lc-allowance-row">'
            + '<div class="col-md-3"><label class="form-label text-muted small">' + esc(t('laborCondition.allowanceName', '手当名')) + '</label>'
            + '<input class="' + cls + ' lc-allowance-name" value="' + esc(a.name || '') + '"></div>'
            + '<div class="col-md-3"><label class="form-label text-muted small">' + esc(t('laborCondition.allowanceAmount', '手当の額')) + '</label>'
            + '<input type="number" step="any" class="' + cls + ' lc-allowance-amount" value="' + esc(a.amount == null ? '' : a.amount) + '"></div>'
            + '<div class="col-md-3"><label class="form-label text-muted small">' + esc(t('laborCondition.allowanceCalculationMethod', '計算方法')) + '</label>'
            + '<input class="' + cls + ' lc-allowance-method" value="' + esc(a.calculationMethod || '') + '"></div>'
            + '<div class="col-md-2"><label class="form-label text-muted small">' + esc(t('laborCondition.allowanceFixedOvertimeHours', '固定残業時間')) + '</label>'
            + '<input type="number" step="any" class="' + cls + ' lc-allowance-hours" value="' + esc(a.fixedOvertimeHours == null ? '' : a.fixedOvertimeHours) + '"></div>'
            + '<div class="col-md-1 d-flex align-items-end"><button type="button" class="btn btn-sm btn-outline-danger" '
            + 'onclick="this.closest(\'.lc-allowance-row\').remove()">' + esc(t('laborCondition.delete', '削除')) + '</button></div></div>';
    }

    // 使用中のひな型を選べるようにする。空欄を埋めるのは保存時のサーバー側。
    function loadTemplates() {
        const select = document.getElementById('lc-templateId');
        if (!select) return;
        select.innerHTML = '<option value=""></option>';
        if (!canEdit) return;
        $.ajax({
            url: '/api/labor-conditions/templates', method: 'GET',
            success: function (res) {
                select.innerHTML = '<option value=""></option>' + ((res && res.data) || [])
                    .filter(function (x) { return x.activeFlag === 1; })
                    .map(function (x) { return '<option value="' + x.id + '">' + esc(x.name) + '</option>'; }).join('');
            },
            error: failed
        });
    }

    function failed(xhr) {
        Toast.error((xhr.responseJSON && xhr.responseJSON.message) || t('common.msg.networkError'));
    }

    function fieldLabel(name) { return t('laborCondition.' + name, name); }

    function fillForm(item) {
        buildForm();
        loadTemplates();
        FIELDS.forEach(function (f) {
            const el = document.getElementById('lc-' + f.name);
            if (!el) return;
            const value = item && item[f.name] != null ? String(item[f.name]) : '';
            if (el.tagName === 'SELECT' && value
                    && !Array.from(el.options).some(function (o) { return o.value === value; })) {
                const option = document.createElement('option');
                option.value = value; option.textContent = value;
                if (f.type === 'legalEntity') {
                    // 名前が届く前に番号を見せない（#1450）。
                    option.dataset.pending = '1';
                    option.textContent = legalEntitiesResolved
                        ? t('laborCondition.legalEntityUnknown', '（法人の名前を取得できません）')
                        : t('common.loading', '読み込み中...');
                }
                el.appendChild(option);
            }
            el.value = value;
        });
        if (!item) {
            document.getElementById('lc-revisionReason').value = 'HIRE';
            // 法定の初期値を3つとも出す（#1326）。
            document.getElementById('lc-overtimePremiumRate').value = '25';
            document.getElementById('lc-holidayPremiumRate').value = '35';
            document.getElementById('lc-lateNightPremiumRate').value = '25';
        }
        const allowances = item && item.allowances ? item.allowances : [];
        document.getElementById('lc-allowances').innerHTML =
            allowances.map(allowanceRow).join('');
        checkPremium();
        updateTitle();
        updateVisibility();
        updateRequired();
    }

    function checkPremium() {
        // 時間外25%・休日35%・深夜25%のどれを下げても注意を出す（#1326）。
        const below = [['lc-overtimePremiumRate', 25], ['lc-holidayPremiumRate', 35],
            ['lc-lateNightPremiumRate', 25]].some(function (pair) {
            const el = document.getElementById(pair[0]);
            const v = el ? parseFloat(el.value) : NaN;
            return v < pair[1];
        });
        $('#lc-premium-warning').toggleClass('d-none', !below);
    }

    function showModal(id) {
        bootstrap.Modal.getOrCreateInstance(document.getElementById(id)).show();
    }
    function hideModal(id) {
        const m = bootstrap.Modal.getInstance(document.getElementById(id));
        if (m) m.hide();
    }

    function collect() {
        const body = {};
        FIELDS.forEach(function (f) {
            const el = document.getElementById('lc-' + f.name);
            const v = el ? el.value.trim() : '';
            if (v === '') body[f.name] = null;
            else if (f.type === 'number' || f.type === 'flag' || f.type === 'legalEntity') {
                body[f.name] = Number(v);
            } else body[f.name] = v;
        });
        const template = document.getElementById('lc-templateId');
        body.templateId = template && template.value ? Number(template.value) : null;
        body.allowances = Array.from(document.querySelectorAll('.lc-allowance-row'))
            .map(function (row) {
                const value = function (cls) {
                    const el = row.querySelector(cls);
                    return el ? el.value.trim() : '';
                };
                return {
                    name: value('.lc-allowance-name'),
                    amount: value('.lc-allowance-amount') === '' ? null
                        : Number(value('.lc-allowance-amount')),
                    calculationMethod: value('.lc-allowance-method') || null,
                    fixedOvertimeHours: value('.lc-allowance-hours') === '' ? null
                        : Number(value('.lc-allowance-hours'))
                };
            }).filter(function (a) {
                // 完全に空の行だけ除く。手当名が空でも額などが入っていれば
                // サーバーへ送り、「手当名は必須です」と断らせる（#1325）。
                return a.name !== '' || a.amount !== null
                    || a.calculationMethod !== null || a.fixedOvertimeHours !== null;
            });
        if (targetType === 'candidate') body.candidateId = Number(targetId);
        else body.engineerId = Number(targetId);
        // 前の版とのつながりを編集保存で落とさない（#1321。サーバー側でも保持する）。
        if (editingId) body.previousId = editingPreviousId;
        return body;
    }

    function confirmAction(title, text, confirmText, color, action) {
        if (window.Swal) {
            const options = {
                title: title, text: text, icon: 'warning', showCancelButton: true,
                confirmButtonText: confirmText,
                cancelButtonText: t('common.cancel', 'キャンセル')
            };
            if (color) options.confirmButtonColor = color;
            Swal.fire(options).then(function (result) {
                if (result.isConfirmed) action();
            });
        } else if (window.confirm(title + '\n' + text)) {
            action();
        }
    }

    window.LaborConditionCard = {
        checkPremium: checkPremium,
        openNew: function () {
            editingId = null; editingVersion = null; editingPreviousId = null; fillForm(null);
            showModal('labor-condition-modal');
        },
        openEdit: function (id) {
            const item = itemsById[id];
            editingId = id; editingVersion = item.version;
            editingPreviousId = item.previousId != null ? item.previousId : null;
            fillForm(item);
            showModal('labor-condition-modal');
        },
        save: function () {
            let body;
            try { body = collect(); } catch (e) { Toast.error(String(e)); return; }
            if (editingId) body.version = editingVersion;
            $.ajax({
                url: '/api/labor-conditions' + (editingId ? '/' + editingId : ''),
                method: editingId ? 'PUT' : 'POST',
                contentType: 'application/json',
                data: JSON.stringify(body),
                success: function (res) {
                    if (res.code === 200) { hideModal('labor-condition-modal'); load(); }
                    else Toast.error(res.message);
                },
                error: function (xhr) {
                    failed(xhr);
                }
            });
        },
        confirm: function (id) {
            // 確定した版は変えられないため、確認してから確定する（#1336）。
            confirmAction(
                t('laborCondition.confirm.confirmTitle', 'この版を確定しますか'),
                t('laborCondition.confirm.confirmText',
                    '確定した版は変えられません。直すときは新しい版を作ります。よろしいですか。'),
                t('laborCondition.confirm', '確定する'), null,
                function () { LaborConditionCard.doConfirm(id); });
        },
        doConfirm: function (id) {
            const item = itemsById[id];
            $.ajax({
                url: '/api/labor-conditions/' + id + '/confirm?version=' + item.version,
                method: 'POST',
                success: function (res) {
                    if (res.code !== 200) { Toast.error(res.message); return; }
                    load();
                    if (res.data && res.data.revertDraftId) {
                        const created = res.data.revertDraftCreated === true;
                        // {0} がある文では第2引数は予備の文ではなく差し込み値になるため、
                        // 日付を配列で渡し、予備の文は第3引数にする（#1322。文の2重化防止）。
                        const message = SES.i18n.t(created
                            ? 'laborCondition.revertDraftCreated'
                            : 'laborCondition.revertDraftExists',
                            [res.data.revertDraftEffectiveFrom || ''],
                            created
                                ? 'この版の終了後（{0}〜）に有効な労働条件が無くなるため、元の条件に戻す復帰版の下書きを自動作成しました。内容を確認して確定してください。'
                                : 'この版の終了後（{0}〜）に有効な労働条件が無くなります。既にある下書きを確認して確定してください。');
                        if (window.Swal) Swal.fire({icon: 'warning', text: message});
                        else Toast.error(message);
                    }
                },
                error: function (xhr) {
                    failed(xhr);
                }
            });
        },
        remove: function (id) {
            // 入力した下書きが1回押しで消えないよう、確認してから消す（#1336）。
            confirmAction(
                t('laborCondition.confirm.deleteTitle', '下書きを削除しますか'),
                t('laborCondition.confirm.deleteText',
                    'この下書きの入力内容が無くなります。よろしいですか。'),
                t('laborCondition.delete', '削除'), '#dc3545',
                function () { LaborConditionCard.doRemove(id); });
        },
        doRemove: function (id) {
            const item = itemsById[id];
            $.ajax({
                url: '/api/labor-conditions/' + id + '?version=' + item.version,
                method: 'DELETE',
                success: function () { load(); },
                error: function (xhr) {
                    failed(xhr);
                }
            });
        },
        copy: function (id) {
            copySourceId = id;
            document.getElementById('lc-copy-reason').value = 'CHANGE';
            const date = document.getElementById('lc-copy-effectiveFrom');
            const now = new Date();
            const pad = function (n) { return String(n).padStart(2, '0'); };
            date.value = now.getFullYear() + '-' + pad(now.getMonth() + 1) + '-' + pad(now.getDate());
            showModal('labor-condition-copy-modal');
        },
        submitCopy: function () {
            // 二重押しで同じ下書きが2件できないよう、送信中は止める（#1497）。
            const submitBtn = document.getElementById('lc-copy-submit');
            if (submitBtn && submitBtn.disabled) return;
            if (submitBtn) submitBtn.disabled = true;
            const reason = document.getElementById('lc-copy-reason').value;
            const effectiveFrom = document.getElementById('lc-copy-effectiveFrom').value;
            $.ajax({
                url: '/api/labor-conditions/' + copySourceId + '/copy?revisionReason='
                    + encodeURIComponent(reason)
                    + (effectiveFrom ? '&effectiveFrom=' + encodeURIComponent(effectiveFrom) : ''),
                method: 'POST',
                success: function (res) {
                    if (res.code === 200) { hideModal('labor-condition-copy-modal'); load(); }
                    else Toast.error(res.message);
                },
                error: function (xhr) {
                    failed(xhr);
                },
                complete: function () {
                    if (submitBtn) submitBtn.disabled = false;
                }
            });
        },
        addAllowance: function () {
            buildForm();
            document.getElementById('lc-allowances')
                .insertAdjacentHTML('beforeend', allowanceRow(null));
        },
        openNotice: function (id) {
            noticeConditionId = id;
            $.ajax({
                url: '/api/labor-conditions/' + id + '/notices',
                method: 'GET',
                success: function (res) {
                    const items = (res && res.data) || [];
                    $('#labor-notice-list').html(items.map(function (n) {
                        return '<li class="list-group-item bg-transparent text-light small d-flex justify-content-between">'
                            + '<span>' + esc(t('laborNotice.form.' + n.formType, n.formType)) + ' / '
                            + esc(n.deliveryMethod ? t('laborNotice.method.' + n.deliveryMethod, n.deliveryMethod) : '-')
                            + ' / ' + esc(String(n.deliveredAt || '').replace('T', ' ').substring(0, 16))
                            + (n.confirmedAt ? ' / ' + esc(t('laborNotice.receipt', '受け取りました')) : '')
                            + '</span><span>'
                            + btn('LaborConditionCard.downloadNotice(' + n.deliveryId + ')',
                                t('laborNotice.download', '通知書を開く（PDF）'))
                            + (n.confirmedAt ? '' : btn('LaborConditionCard.recordReceipt(' + n.deliveryId + ')',
                                t('laborNotice.recordReceipt', '受け取りを記録')))
                            + '</span></li>';
                    }).join(''));
                }
            });
            showModal('labor-notice-modal');
        },
        deliverNotice: function () {
            // 二重押しで2回送らない（#1370）。処理中はボタンを無効にする。
            const deliverBtn = document.getElementById('ln-deliver-btn');
            if (deliverBtn && deliverBtn.disabled) return;
            if (deliverBtn) deliverBtn.disabled = true;
            const body = {
                formType: document.getElementById('ln-formType').value || null,
                deliveryMethod: document.getElementById('ln-method').value,
                recipientWishConfirmed: document.getElementById('ln-wish').checked,
                recipientWishConfirmedDate: document.getElementById('ln-wishDate').value || null,
                recipientEmail: document.getElementById('ln-email').value || null
            };
            $.ajax({
                url: '/api/labor-conditions/' + noticeConditionId + '/notice',
                method: 'POST',
                contentType: 'application/json',
                data: JSON.stringify(body),
                success: function (res) {
                    if (res.code === 200) {
                        hideModal('labor-notice-modal'); load();
                        if (body.deliveryMethod === 'PAPER' && res.data) {
                            window.open('/api/labor-conditions/notices/'
                                + res.data.deliveryId + '/download', '_blank');
                        }
                    } else Toast.error(res.message);
                },
                error: function (xhr) {
                    failed(xhr);
                },
                complete: function () {
                    if (deliverBtn) deliverBtn.disabled = false;
                }
            });
        },
        downloadNotice: function (deliveryId) {
            window.open('/api/labor-conditions/notices/' + deliveryId + '/download', '_blank');
        },
        recordReceipt: function (deliveryId) {
            receiptDeliveryId = deliveryId;
            const now = new Date();
            const pad = function (n) { return String(n).padStart(2, '0'); };
            document.getElementById('lr-date').value = now.getFullYear() + '-' + pad(now.getMonth() + 1) + '-' + pad(now.getDate());
            document.getElementById('lr-note').value = '';
            hideModal('labor-notice-modal');
            showModal('labor-receipt-modal');
        },
        submitReceipt: function () {
            const query = new URLSearchParams();
            const date = document.getElementById('lr-date').value;
            const note = document.getElementById('lr-note').value.trim();
            if (date) query.set('receivedDate', date);
            if (note) query.set('note', note);
            $.ajax({
                url: '/api/labor-conditions/notices/' + receiptDeliveryId + '/receipt?' + query.toString(),
                method: 'POST',
                success: function (res) {
                    if (res.code !== 200) { Toast.error(res.message); return; }
                    hideModal('labor-receipt-modal');
                    Toast.success(t('common.msg.saved'));
                    LaborConditionCard.openNotice(noticeConditionId); load();
                },
                error: failed
            });
        },
        hasConditions: function () {
            return Object.keys(itemsById).length > 0;
        },
        isLoaded: function () { return loaded; },
        // 一覧を読み終わってから判定するための待ち合わせ（#1333）。
        whenLoaded: function (callback) {
            if (loaded) callback();
            else loadCallbacks.push(callback);
        },
        reload: load
    };

    $(document).ready(load);
})();
