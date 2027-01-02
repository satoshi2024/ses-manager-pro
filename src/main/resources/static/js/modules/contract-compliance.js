/**
 * 契約詳細（T063 A1: compliance profile / findings）。
 * GET /api/contracts/{id}/compliance-profile で取得し、role別mask済みの値を表示する。
 * - 派遣/準委任/請負で表示sectionを切替える。
 * - maskLevel != FULL のsensitive field（cpp-sensitive）は編集不可（値は非表示）。
 * - 保存はfull DTOのPUT。masked roleはsensitive keyを省略する（サーバが現値維持）。
 * - findingsはサーバがcompliance menu権限を持つ場合のみ返す（design §5.3）。
 */
const ContractCompliance = (function () {
    let contractId = null;
    let detail = null;
    // 派遣の記録は、契約形態が分かった最初の1回だけ読む（保存の後の再表示では読み直さない。#1730）
    let dispatchRecordsRequested = false;

    // 原価閲覧権限（contract.cost.view）。BP注文書の発行・PDF取得はサーバが403で
    // 拒否するため、権限が無い利用者にはボタンを出さない（#868。単価改定 #684 と同型）。
    function canViewCost() {
        return !!(detail && detail.canViewCost === true);
    }
    // #723: 必須明示事項カード用に保持する契約本体（GET /api/contracts/{id}）
    let bpContract = null;

    function init() {
        const match = location.pathname.match(/^\/contract\/detail\/(\d+)/);
        if (!match) {
            showError(SES.i18n.t('error.scope.notFound', '対象が存在しません'));
            return;
        }
        contractId = match[1];
        load();
    }

    function load() {
        $.ajax({
            url: '/api/contracts/' + contractId + '/compliance-profile',
            method: 'GET',
            success: function (res) {
                if (res.code !== 200 || !res.data) {
                    showError(res.message || SES.i18n.t('error.scope.notFound', '対象が存在しません'));
                    return;
                }
                detail = res.data;
                render();
            },
            error: function (err) {
                showError((err.responseJSON && err.responseJSON.message)
                    || SES.i18n.t('error.scope.notFound', '対象が存在しません'));
            }
        });
    }

    function showError(message) {
        $('#contract-detail-loading').addClass('d-none');
        $('#contract-detail-error-message').text(message);
        $('#contract-detail-error').removeClass('d-none');
    }

    function render() {
        $('#contract-detail-loading').addClass('d-none');
        $('#contract-detail-content').removeClass('d-none');

        const contractNo = detail.contractNo != null ? detail.contractNo : ('C-' + detail.contractId);
        $('#cd-contractNo').text(contractNo);
        // 契約形態の表示名は表示言語に合わせる（判定ロジックはDB格納値のまま使う。#432）
        const contractTypeLabels = {
            '請負': SES.i18n.t('contract.contractType.contract', '請負'),
            '準委任': SES.i18n.t('contract.contractType.quasiMandate', '準委任'),
            '派遣': SES.i18n.t('contract.contractType.dispatch', '派遣')
        };
        $('#cd-contractType').text(contractTypeLabels[detail.contractType] || detail.contractType || '');
        $('#cd-subtitle').text([detail.customerName, detail.projectName, detail.engineerName]
            .filter(v => v != null && v !== '').join(' / '));

        fillWorkplaceOptions(detail.workplaces || [],
            detail.profile ? detail.profile.workplaceId : null);
        // 組織単位は選んだ就業事業所の単位だけを表示する（#1020）
        fillWorkplaceUnitOptions(detail.profile ? detail.profile.workplaceId : null,
            detail.profile ? detail.profile.workplaceUnitId : null);
        fillSelectOptions('#cpp-dispatchOfficeId', detail.dispatchOffices || [],
            detail.profile ? detail.profile.dispatchOfficeId : null);
        // 事業報告の業務の分類（日本標準職業分類の中分類。#1028）。空のまま保存でき、
        // 集計画面の不足一覧で知らせる。
        (function () {
            const select = $('#cpp-businessClassificationCode');
            const current = detail.profile ? detail.profile.businessClassificationCode : null;
            select.empty().append('<option value="">—</option>');
            (detail.businessClassifications || []).forEach(function (option) {
                select.append('<option value="' + SES.escapeHtml(option.code) + '">'
                    + SES.escapeHtml(option.name) + '</option>');
            });
            if (current && !select.find('option[value="' + current + '"]').length) {
                select.append('<option value="' + SES.escapeHtml(current) + '">'
                    + SES.escapeHtml(current) + '</option>');
            }
            select.val(current || '');
        })();
        $('#cpp-workplaceId').off('change.cppUnit').on('change.cppUnit', function () {
            // 事業所を変えたら、配下でない組織単位の選択は外す
            fillWorkplaceUnitOptions(this.value === '' ? null : parseInt(this.value, 10), null);
        });
        fillSelectOptions('#cpp-commandPersonContactId', detail.customerContacts || [],
            detail.profile ? detail.profile.commandPersonContactId : null);
        fillSelectOptions('#cpp-clientResponsibleContactId', detail.customerContacts || [],
            detail.profile ? detail.profile.clientResponsibleContactId : null);
        fillSelectOptions('#cpp-dispatchResponsibleUserId', detail.dispatchResponsibleUsers || [],
            detail.profile ? detail.profile.dispatchResponsibleUserId : null);
        fillSelectOptions('#cpp-agreementReferenceId', detail.overtimeAgreements || [],
            detail.profile ? detail.profile.agreementReferenceId : null);
        fillSelectOptions('#cpp-laborAgreementId', detail.laborAgreements || [],
            detail.profile ? detail.profile.laborAgreementId : null);

        const profile = detail.profile || {};
        // 保険3種は選択式（#1021）。自由入力の既存値は消さず「要確認（原文）」として出し、
        // そのまま保存するとサーバが400で選び直しを求める。
        ['healthInsuranceStatus', 'pensionInsuranceStatus', 'employmentInsuranceStatus'].forEach(function (key) {
            const select = $('#cpp-' + key);
            select.find('option[data-legacy]').remove();
            const value = profile[key];
            if (value != null && value !== '' && value !== 'SUBMITTED' && value !== 'NOT_SUBMITTED') {
                select.append($('<option>').val(value).attr('data-legacy', '1')
                    .text(SES.i18n.t('cpp.insurance.needsReview', [value], '要確認（' + value + '）')));
            }
        });
        // 待遇方式の旧自由入力は消さず「要確認（原文）」として出し、選び直しを求める（#1026）。
        const schemeSelect = $('#cpp-treatmentScheme');
        schemeSelect.find('option[data-legacy]').remove();
        if (profile.treatmentScheme != null && profile.treatmentScheme !== ''
                && profile.treatmentScheme !== 'LABOR_AGREEMENT'
                && profile.treatmentScheme !== 'CLIENT_EQUAL_BALANCED') {
            schemeSelect.append($('<option>').val(profile.treatmentScheme).attr('data-legacy', '1')
                .text(SES.i18n.t('cpp.treatmentScheme.needsReview', [profile.treatmentScheme],
                    '要確認（' + profile.treatmentScheme + '）')));
        }
        $('[data-key]').each(function () {
            const key = $(this).data('key');
            const value = profile[key];
            if ($(this).is(':checkbox')) {
                $(this).prop('checked', value === 1);
            } else {
                $(this).val(value != null ? String(value) : '');
            }
        });

        // 対象外の理由は選択式（#1025）。旧・自由入力の値は消さず「要確認（原文）」として出す。
        const exemptionSelect = $('#cpp-limitationExemptionType');
        exemptionSelect.find('option[data-legacy]').remove();
        const exemptionValue = profile.limitationExemptionType;
        const knownExemptions = ['INDEFINITE_EMPLOYMENT', 'AGE_60_OR_OVER', 'FIXED_TERM_PROJECT',
            'LOW_FREQUENCY_WORK', 'CHILDCARE_CARE_LEAVE_SUBSTITUTE'];
        if (exemptionValue != null && exemptionValue !== '' && knownExemptions.indexOf(exemptionValue) === -1) {
            exemptionSelect.append($('<option>').val(exemptionValue).attr('data-legacy', '1')
                .text(SES.i18n.t('cpp.insurance.needsReview', [exemptionValue], '要確認（' + exemptionValue + '）')));
            exemptionSelect.val(exemptionValue);
        }
        // 無期・60歳以上は自動判定を画面にも出す（保存時にサーバが同じ値を入れる）。
        const assessment = detail.limitationAssessment;
        if (assessment && assessment.exempt && assessment.exemptionAutomatic
                && assessment.exemptionType) {
            exemptionSelect.val(assessment.exemptionType);
            if (assessment.exemptionBasis) {
                // 自動判定の根拠はサーバの日本語文ではなく理由から画面の言語で出す（#1235）。
                // 保存時はサーバが自動判定の根拠で上書きするため、表示文を送り返しても問題ない。
                $('#cpp-limitationExemptionBasis').val(
                    automaticExemptionBasis(assessment) || assessment.exemptionBasis);
            }
        }
        renderLimitationAssessment();

        $('#cd-profile-version').text(profile.version != null ? ('v' + profile.version) : '');
        if (!detail.profileExists) {
            $('#cpp-no-profile').removeClass('d-none');
        }
        refreshAllMinuteHints();
        $('#cpp-form').off('input.cppTimeHint').on('input.cppTimeHint', '.cpp-minute-input', function () {
            refreshMinuteHintFor(this.id);
        });
        $('#cpp-form').off('input.cppTimePicker').on('input.cppTimePicker', '.cpp-time-picker', function () {
            const targetId = this.getAttribute('data-minute-target');
            const target = targetId ? document.getElementById(targetId) : null;
            if (!target) return;
            target.value = parseHhmmToMinutes(this.value);
            refreshMinuteHintFor(targetId, true);
        });

        ['health', 'pension', 'employment'].forEach(function (kind) {
            $('#cpp-' + kind + 'InsuranceStatus').off('change.cppInsurance').on('change.cppInsurance', function () {
                if (this.value === 'SUBMITTED') {
                    $('#cpp-' + kind + 'InsuranceMissingReason').val('');
                    $('#cpp-' + kind + 'InsuranceExpectedDate').val('');
                }
            });
        });

        renderBreaks(detail.breakDetails || []);
        applyContractType(detail.contractType);
        if (!dispatchRecordsRequested && typeof DispatchRecords !== 'undefined') {
            dispatchRecordsRequested = true;
            DispatchRecords.showForContract(detail.contractType);
        }
        updateRecipientWishVisibility();
        $('#cd-doc-type, #cd-doc-method').off('change.cppWish')
            .on('change.cppWish', updateRecipientWishVisibility);
        applyMask(detail.maskLevel, detail.canEdit);
        applyTreatmentSchemeVisibility(detail);
        $('#cpp-treatmentScheme').off('change.cppTreatmentScheme').on('change.cppTreatmentScheme', function () {
            applyTreatmentSchemeVisibility(detail);
        });
        if (detail.maskLevel === 'FULL' && detail.contractType === '派遣') {
            $('#cd-client-treatment-card').removeClass('d-none');
            loadClientTreatmentInfo();
        }

        renderFindings(detail.findings || []);

        if (detail.canEdit) {
            $('#cd-save-btn').prop('disabled', false);
        } else {
            // 書けない人（営業）には保存ボタンを出さない（#1194）。
            $('#cd-save-btn').addClass('d-none');
        }

        loadBpCompliance();

        // 法定帳票・交付（T064 B1。営業=LIMITEDはcompliance権限なしとして非表示）
        // 帳票はすべて派遣契約用。派遣以外では、過去の交付記録がある時だけ出す（renderDocuments）。
        if (detail.maskLevel !== 'LIMITED') {
            $('#cd-documents-card').toggleClass('d-none', detail.contractType !== '派遣');
            if (detail.canEdit) {
                $('#cd-doc-generate-btn').prop('disabled', false);
                $('#cd-doc-preview-btn').prop('disabled', false);
            }
            loadDocuments();
        }

        // BP注文書（#827）。営業も自分が見られる契約で発行・閲覧できるため（#1016）、法定帳票とは分け、
        // 発行の可否は API（BpOrderApiController）と同じ原価閲覧権限だけで決める。canEdit は
        // compliance profile の編集権限で、注文書の発行とは別のもの。
        $('#cd-bp-order-card').removeClass('d-none');
        if (canViewCost() && (SES.action?.can('contract.create') ?? true)) {
            $('#cd-bp-order-issue-btn').prop('disabled', false);
        } else {
            // 発行は原価閲覧権限必須（#868）。押しても403になるボタンは出さない。
            $('#cd-bp-order-issue-btn').addClass('d-none').prop('disabled', true);
        }
        loadBpOrders();
    }

    // 就業事業所も他の選択欄と同様に現在値を保持する。候補外（無効化・範囲外）の現在値を
    // optionなしで描くと、後の data-key 反映で空になり保存時に黙って消えてしまう。
    function fillWorkplaceOptions(workplaces, currentValue) {
        fillSelectOptions('#cpp-workplaceId', workplaces, currentValue);
    }

    // 組織単位の選択肢を選択中の就業事業所の配下だけに絞る（#1020）。
    // 現在値が配下に無い場合（無効化等）は現在値optionを残して保存で黙って消さない。
    function fillWorkplaceUnitOptions(workplaceId, currentValue) {
        const units = (detail.workplaceUnits || [])
            .filter(u => workplaceId != null && String(u.workplaceId) === String(workplaceId));
        fillSelectOptions('#cpp-workplaceUnitId', units, currentValue);
        if (currentValue != null) {
            $('#cpp-workplaceUnitId').val(String(currentValue));
        }
    }

    /**
     * 担当者・責任者・36協定の選択肢を氏名・名称で埋める（#576）。
     * 現在値が選択肢に無い（無効化・範囲外・削除済み）場合も現在値のoptionを残し、保存で黙って消さない。
     */
    function fillSelectOptions(selector, options, currentValue) {
        const select = $(selector);
        select.find('option:not([value=""])').remove();
        let hasCurrent = currentValue == null;
        options.forEach(function (o) {
            select.append($('<option>').val(o.id).text(o.name));
            if (String(o.id) === String(currentValue)) {
                hasCurrent = true;
            }
        });
        if (!hasCurrent) {
            select.append($('<option>').val(currentValue)
                .text(SES.i18n.t('cpp.select.currentValue', [currentValue], '現在の設定（ID: ' + currentValue + '）')));
        }
    }

    function applyContractType(contractType) {
        const isDispatch = contractType === '派遣';
        const isQuasi = contractType === '準委任' || contractType === '請負';
        $('[data-section="dispatch"]').toggle(isDispatch);
        $('[data-section="quasi"]').toggle(isQuasi);
        // #1097: 就業事業所・派遣元事業所・指揮命令者など派遣だけの項目は
        // 準委任・請負では出さない（値は保持したまま送信する）。
        $('.cpp-dispatch-only').toggle(isDispatch);
        // 就業時間・36協定は、派遣では常に開き、派遣以外では入力済みの時だけ開いておく（#1552）。
        const worktime = document.getElementById('cpp-worktime-details');
        if (worktime) {
            const profile = (detail && detail.profile) || {};
            worktime.open = isDispatch || Array.from(worktime.querySelectorAll('[data-key]')).some(function (el) {
                const value = profile[el.dataset.key];
                return value != null && value !== '' && value !== 0 && value !== false;
            });
            $('#cpp-worktime-summary').toggleClass('d-none', isDispatch);
        }
        // 休憩の複数入力は派遣だけ。準委任・請負は従来の1件のまま（#1024）。
        $('.cpp-break-single').toggle(!isDispatch);
        // 見出しは派遣では「業務に伴う責任の程度」、準委任・請負では従来の「責任分界」。
        $('#cpp-responsibilityLevel-label').text(isDispatch
            ? SES.i18n.t('cpp.responsibilityLevel', '業務に伴う責任の程度')
            : SES.i18n.t('cpp.responsibilityBoundary', '責任分界'));
        $('#cpp-responsibilityDetail-label').text(isDispatch
            ? SES.i18n.t('cpp.responsibilityDetail', '業務に伴う責任の程度の詳細')
            : SES.i18n.t('cpp.responsibilityBoundaryDetail', '責任分界詳細'));
    }

    // 休憩（複数可、#1024）。行ごとに開始・終了の時刻を入れる。
    function renderBreaks(breaks) {
        const list = $('#cpp-break-list');
        list.empty();
        (breaks || []).forEach(function (b) {
            appendBreakRow(b.startMinute, b.endMinute);
        });
    }

    function appendBreakRow(startMinute, endMinute) {
        const row = $('<div class="row g-2 align-items-end mb-2 cpp-break-row">'
            + '<div class="col-md-4"><label class="form-label text-muted small">'
            + SES.escapeHtml(SES.i18n.t('cpp.breakStartMinute', '休憩開始時刻')) + '</label>'
            + '<input type="time" class="form-control form-control-sm form-control-dark bg-secondary text-white border-dark cpp-break-start"></div>'
            + '<div class="col-md-4"><label class="form-label text-muted small">'
            + SES.escapeHtml(SES.i18n.t('cpp.breakEndMinute', '休憩終了時刻')) + '</label>'
            + '<input type="time" class="form-control form-control-sm form-control-dark bg-secondary text-white border-dark cpp-break-end"></div>'
            + '<div class="col-md-4"><button type="button" class="btn btn-sm btn-outline-danger cpp-break-remove">'
            + SES.escapeHtml(SES.i18n.t('common.delete', '削除')) + '</button></div></div>');
        row.find('.cpp-break-start').val(formatMinutesToHhmm(startMinute));
        row.find('.cpp-break-end').val(formatMinutesToHhmm(endMinute));
        row.find('.cpp-break-remove').on('click', function () { row.remove(); });
        if (detail && !detail.canEdit) {
            row.find('input, button').prop('disabled', true);
        }
        $('#cpp-break-list').append(row);
    }

    function addBreak() {
        appendBreakRow(null, null);
    }

    function collectBreaks() {
        if (!detail || detail.contractType !== '派遣') {
            // 準委任・請負は従来の1件をそのまま送る。
            const start = $('#cpp-breakStartMinute').val();
            const end = $('#cpp-breakEndMinute').val();
            return start !== '' && start != null && end !== '' && end != null
                ? [{ startMinute: parseInt(start, 10), endMinute: parseInt(end, 10) }] : [];
        }
        const breaks = [];
        $('#cpp-break-list .cpp-break-row').each(function () {
            const start = parseHhmmToMinutes($(this).find('.cpp-break-start').val());
            const end = parseHhmmToMinutes($(this).find('.cpp-break-end').val());
            if (start !== '' && end !== '') {
                breaks.push({ startMinute: parseInt(start, 10), endMinute: parseInt(end, 10) });
            }
        });
        return breaks;
    }

    // 派遣元事業所の既定文を契約の入力へ入れる（契約ごとに直せる。既定文は空のことがある）。
    function fillDefaultText(key) {
        const officeId = $('#cpp-dispatchOfficeId').val();
        const defaults = (detail && detail.dispatchOfficeDefaultTexts) || {};
        const texts = officeId ? defaults[officeId] : null;
        const text = texts ? texts[key] : null;
        if (!text) {
            Toast.warning(SES.i18n.t('cpp.defaultText.empty',
                '既定文が未登録です（派遣管理の派遣元事業所で登録してください）'));
            return;
        }
        $('#cpp-' + key).val(text);
    }

    // 就業条件明示書をFAX・メールで渡すときだけ本人希望の確認欄を出す（#1024）。
    // 台帳は「今の内容を表示・印刷」と「確定して保管」に分け、交付方法は選ばせない（#1023）。
    function updateRecipientWishVisibility() {
        const needed = $('#cd-doc-type').val() === 'EMPLOYMENT_CONDITIONS_STATEMENT'
            && ($('#cd-doc-method').val() === 'EMAIL' || $('#cd-doc-method').val() === 'FAX');
        $('#cd-doc-wish').toggleClass('d-none', !needed);
        const ledger = $('#cd-doc-type').val() === 'DISPATCH_LEDGER';
        $('#cd-doc-method').prop('disabled', ledger);
        $('#cd-doc-preview-label').text(ledger
            ? SES.i18n.t('cpp.document.ledgerCurrent', '今の内容を表示・印刷')
            : SES.i18n.t('cpp.document.preview', '透かし付きプレビュー'));
        $('#cd-doc-generate-label').text(ledger
            ? SES.i18n.t('cpp.document.ledgerStore', '確定して保管')
            : SES.i18n.t('cpp.document.generate', '帳票を生成'));
    }

    // 待遇方式まわりの表示（#1026）: 協定の選択欄は協定方式のときだけ。
    // マネージャー（MASK）は方式と協定期限だけ、営業（LIMITED）は協定対象か否かだけ。
    function applyTreatmentSchemeVisibility(currentDetail) {
        const scheme = $('#cpp-treatmentScheme').val();
        const isAgreementScheme = scheme === 'LABOR_AGREEMENT';
        $('#cpp-labor-agreement-wrap').toggleClass('d-none',
            !isAgreementScheme || currentDetail.maskLevel !== 'FULL');
        const validTo = currentDetail.laborAgreementValidTo;
        $('#cpp-labor-agreement-valid-to-wrap').toggleClass('d-none',
            !isAgreementScheme || currentDetail.maskLevel === 'LIMITED' || !validTo);
        $('#cpp-laborAgreementValidTo').text(validTo || '-');
        $('.cpp-manager-visible').toggleClass('d-none', currentDetail.maskLevel === 'LIMITED');
        if (currentDetail.maskLevel === 'MASK') {
            $('#cpp-treatmentScheme').prop('disabled', true);
            $('#cpp-agreementTargetFlag').prop('disabled', true);
        }
    }

    function loadClientTreatmentInfo() {
        $.ajax({
            url: '/api/contracts/' + contractId + '/client-treatment-info',
            method: 'GET',
            success: function (res) {
                if (res.code === 200) {
                    renderClientTreatmentInfo(res.data || []);
                }
            }
        });
    }

    function renderClientTreatmentInfo(items) {
        const list = $('#cd-client-treatment-list');
        if (!items.length) {
            list.html('<li class="list-group-item bg-transparent text-muted small py-3 text-center">'
                + SES.escapeHtml(SES.i18n.t('clientTreatmentInfo.empty', '派遣先待遇情報はまだありません')) + '</li>');
            return;
        }
        list.html(items.map(function (item) {
            const scheme = item.treatmentScheme === 'LABOR_AGREEMENT'
                ? SES.i18n.t('cpp.treatmentScheme.laborAgreement', '労使協定方式')
                : (item.treatmentScheme === 'CLIENT_EQUAL_BALANCED'
                    ? SES.i18n.t('cpp.treatmentScheme.clientEqualBalanced', '派遣先均等・均衡方式')
                    : (item.treatmentScheme || '-'));
            const file = item.documentId
                ? ' <button type="button" class="btn btn-sm btn-outline-secondary py-0 px-2" onclick="ContractCompliance.downloadClientTreatmentFile('
                    + item.documentId + ')"><i class="bi bi-file-earmark"></i></button>'
                : '';
            return '<li class="list-group-item bg-transparent border-dark">'
                + '<span class="badge bg-secondary me-2">' + SES.escapeHtml(scheme) + '</span>'
                + '<span class="text-light small">' + SES.escapeHtml(item.receivedDate || '-') + '</span>' + file
                + (item.summary ? '<div class="small text-muted mt-1">' + SES.escapeHtml(item.summary) + '</div>' : '')
                + '</li>';
        }).join(''));
    }

    function applyMask(maskLevel, canEdit) {
        if (maskLevel === 'MASK') {
            $('#cd-mask-note').removeClass('d-none');
            // textarea/selectも含めて編集不可にする（inputだけだと機微項目を入力できてしまい保存時に黙って捨てられる）。
            $('#cpp-form .cpp-sensitive input, #cpp-form .cpp-sensitive select, #cpp-form .cpp-sensitive textarea').each(function () {
                $(this).prop('disabled', true).attr('placeholder', '—');
            });
        }
        if (!canEdit) {
            $('#cpp-form input, #cpp-form select, #cpp-form textarea').prop('disabled', true);
        }
    }

    const FINDING_STATUS_META = {
        OPEN: { key: 'compliance.status.open', fallback: '未対応', cls: 'status-danger' },
        ACK: { key: 'compliance.status.acknowledged', fallback: '確認済', cls: 'status-warning' },
        ACKNOWLEDGED: { key: 'compliance.status.acknowledged', fallback: '確認済', cls: 'status-warning' },
        IN_PROGRESS: { key: 'compliance.status.inProgress', fallback: '対応中', cls: 'status-warning' },
        RESOLVED: { key: 'compliance.status.resolved', fallback: '解決済', cls: 'status-success' },
        EXCEPTION_APPROVED: { key: 'compliance.status.exceptionApproved', fallback: '例外承認', cls: 'status-info' },
        WAIVED: { key: 'compliance.status.waived', fallback: '免除', cls: 'status-secondary' }
    };

    // 指摘コードの表示名（#577）。内部コードをそのまま並べず、表示言語の文言で出す。
    // {0} を持つ文言は fingerprint から対象（帳票・保険種別）を補って重複行を区別する。
    const FINDING_CODE_LABELS = {
        INDIVIDUAL_CONTRACT_MISSING: { key: 'compliance.finding.individualContractMissing', fallback: '個別契約書未登録' },
        DISPATCH_NOTICE_MISSING: { key: 'compliance.finding.dispatchNoticeMissing', fallback: '派遣通知書未登録' },
        LEDGER_MISSING: { key: 'compliance.finding.ledgerMissing', fallback: '派遣元管理台帳未登録' },
        WORKPLACE_MISSING: { key: 'compliance.finding.workplaceMissing', fallback: '就業事業所未設定' },
        TIME_RANGE_REQUIRED: { key: 'compliance.finding.timeRangeRequired', fallback: '就業時間未設定' },
        OVERTIME_AGREEMENT_MISSING: { key: 'compliance.finding.overtimeAgreementMissing', fallback: '36協定未紐付け' },
        COMMAND_PERSON_MISSING: { key: 'compliance.finding.missingCommandPerson', fallback: '指揮命令者が未設定です' },
        COMPLAINT_CONTACT_MISSING: { key: 'compliance.finding.complaintContactMissing', fallback: '苦情申出先未設定' },
        MISSING_DOCUMENT_DELIVERY: { key: 'compliance.finding.missingDocumentDelivery', fallback: '法定帳票の交付記録がありません（{0}）' },
        MISSING_INSURANCE_CONFIRMATION: { key: 'compliance.finding.missingInsuranceConfirmation', fallback: '社会保険の加入状態が未確認です（{0}）' },
        MISSING_DISPATCH_RESPONSIBLE: { key: 'compliance.finding.missingDispatchResponsible', fallback: '派遣元責任者が未設定です' },
        MISSING_CLIENT_RESPONSIBLE: { key: 'compliance.finding.missingClientResponsible', fallback: '派遣先責任者が未設定です' },
        MISSING_COMMAND_PERSON: { key: 'compliance.finding.missingCommandPerson', fallback: '指揮命令者が未設定です' },
        MISSING_ORGANIZATION_LIMITATION_DATE: { key: 'compliance.finding.missingOrganizationLimitationDate', fallback: '組織単位（個人単位）の派遣可能期間の抵触日が未算定です' },
        MISSING_WORKPLACE_LIMITATION_DATE: { key: 'compliance.finding.missingWorkplaceLimitationDate', fallback: '事業所単位の派遣可能期間の抵触日が未算定です' },
        LIMITATION_DATE_MISMATCH: { key: 'compliance.finding.limitationDateMismatch', fallback: '手入力の抵触日が計算した日付より遅くなっています' },
        LIMITATION_END_ON_OR_AFTER: { key: 'compliance.finding.limitationEndOnOrAfter', fallback: '派遣終了が抵触日以後になっています' },
        MISSING_INSTRUCTION_ROUTE: { key: 'compliance.finding.missingInstructionRoute', fallback: '作業指示経路が未設定です（偽装請負リスク）' },
        SETTLEMENT_MISMATCH: { key: 'compliance.finding.settlementMismatch', fallback: '請負契約ですが時間精算（精算基準時間）が設定されています（実態不整合の兆候）' },
        TIER_EXCEEDED: { key: 'cpp.finding.code.tierExceeded', fallback: '多重下請けの階層数が上限を超えています' },
        DIRECT_COMMAND: { key: 'cpp.finding.code.directCommand', fallback: '指揮命令の実態フラグが設定されています（偽装請負の兆候）' },
        DOUBLE_DISPATCH: { key: 'cpp.finding.code.doubleDispatch', fallback: '派遣契約で階層が複数段になっています（二重派遣の兆候）' },
        DEADLINE_DOCUMENT_DELIVERY: { key: 'cpp.finding.code.deadlineDocumentDelivery', fallback: '就業条件明示書の交付期限までに交付記録がありません' },
        DEADLINE_DISPATCH_NOTICE: { key: 'cpp.finding.code.deadlineDispatchNotice', fallback: '派遣先通知書の交付期限までに交付記録がありません' },
        RISK_WORK_OUTSIDE_PERIOD: { key: 'cpp.finding.code.riskWorkOutsidePeriod', fallback: '契約期間外の稼働記録があります' },
        LABOR_AGREEMENT_EXPIRED: { key: 'compliance.finding.laborAgreementExpired', fallback: '使う労使協定の有効期間が終わっています' },
        LABOR_AGREEMENT_WAGE_YEAR_STALE: { key: 'compliance.finding.laborAgreementWageYearStale', fallback: '労使協定の一般賃金の確認が済んでいません（{0}年度）' },
        LABOR_AGREEMENT_WAGE_BELOW: { key: 'compliance.finding.laborAgreementWageBelow', fallback: '労使協定の賃金が一般賃金を下回ると記録されています（{0}年度）。協定の締結し直しが必要です' },
        CLIENT_TREATMENT_INFO_MISSING: { key: 'compliance.finding.clientTreatmentInfoMissing', fallback: '派遣先待遇情報がまだありません' },
        DISPATCH_TREATMENT_STATEMENT_MISSING: { key: 'compliance.finding.dispatchTreatmentStatementMissing', fallback: '派遣時の待遇明示書がまだ交付されていません' },
        MISSING_WORKER_EMPLOYMENT: { key: 'compliance.finding.missingWorkerEmployment', fallback: '派遣労働者の雇用条件が未登録です（不足項目: {0}）' },
        CLIENT_NOTICE_CHANGE_REQUIRED: { key: 'compliance.finding.clientNoticeChangeRequired', fallback: '派遣先へ通知した内容が変わりました（{0}）。派遣先通知書を作り直して交付してください' },
        BP_WORKER_DISPATCH: { key: 'compliance.finding.bpWorkerDispatch', fallback: '派遣できるのは自社で雇用している人だけです（BP所属の要員は派遣できません）' }
    };

    /** fingerprint から重複指摘の対象名（帳票種別・保険種別）を表示言語で返す。 */
    function findingTargetLabel(finding) {
        const fingerprint = finding.conditionFingerprint || '';
        if (fingerprint === 'DOC:EMPLOYMENT_CONDITIONS_STATEMENT') {
            return SES.i18n.t('doc.title.EMPLOYMENT_CONDITIONS_STATEMENT', '就業条件明示書');
        }
        if (fingerprint === 'DOC:DISPATCH_NOTICE') {
            return SES.i18n.t('doc.title.DISPATCH_NOTICE', '派遣先通知書');
        }
        if (fingerprint === 'HEALTH') {
            return SES.i18n.t('cpp.insurance.health', '健康保険');
        }
        if (fingerprint === 'PENSION') {
            return SES.i18n.t('cpp.insurance.pension', '厚生年金');
        }
        if (fingerprint === 'EMPLOYMENT') {
            return SES.i18n.t('cpp.insurance.employment', '雇用保険');
        }
        // 雇用条件の不足項目は fingerprint に項目コードが並ぶ（#1080）。
        // コードのまま出さず、直す項目が分かる名前へ直す。未知のコードはそのまま残す。
        if (finding.code === 'MISSING_WORKER_EMPLOYMENT' && fingerprint) {
            const itemFallbacks = {
                WORKER_NAME: '氏名', GENDER: '性別', DISPATCH_START: '派遣開始日',
                BIRTH_DATE: '生年月日',
                EMPLOYMENT: '雇用条件（無期・有期の別、雇用契約期間）',
                EMPLOYMENT_TERM_TYPE: '無期・有期の別',
                EMPLOYMENT_START_DATE: '雇用契約期間（開始日）',
                EMPLOYMENT_END_DATE: '雇用契約期間（終了日）'
            };
            return fingerprint.split(',').filter(Boolean).map(function (itemCode) {
                return SES.i18n.t('compliance.finding.missingWorkerItem.' + itemCode,
                    itemFallbacks[itemCode] || itemCode);
            }).join(SES.i18n.t('compliance.finding.itemSeparator', '、'));
        }
        // 一般賃金の指摘（#1519）は fingerprint の末尾の年度を出す。
        if (finding.code === 'LABOR_AGREEMENT_WAGE_YEAR_STALE' || finding.code === 'LABOR_AGREEMENT_WAGE_BELOW') {
            return fingerprint.split(':')[2] || '';
        }
        // 変更通知が要る項目（#1518）も fingerprint の項目コードから名前へ直す。
        if (finding.code === 'CLIENT_NOTICE_CHANGE_REQUIRED' && fingerprint) {
            const changeFallbacks = { EMPLOYMENT_TERM: '無期・有期の別', AGE_OVER_60: '60歳以上の別' };
            return fingerprint.split(',').filter(Boolean).map(function (itemCode) {
                return SES.i18n.t('compliance.finding.clientNoticeChange.' + itemCode,
                    changeFallbacks[itemCode] || itemCode);
            }).join(SES.i18n.t('compliance.finding.itemSeparator', '、'));
        }
        return '';
    }

    function findingCodeLabel(finding) {
        const entry = FINDING_CODE_LABELS[finding.code];
        if (!entry) {
            return SES.i18n.t('cpp.finding.code.unknown', 'コンプライアンス指摘');
        }
        const target = findingTargetLabel(finding);
        if (finding.code === 'CLIENT_NOTICE_CHANGE_REQUIRED' && !target) {
            return SES.i18n.t('compliance.finding.clientNoticeChangeRequired.masked',
                '派遣先へ通知した内容が変わりました。派遣先通知書を作り直して交付してください');
        }
        const label = SES.i18n.t(entry.key, [target], entry.fallback);
        // {0} の無い文言や対象不明のときは末尾の空括弧・プレースホルダーを残さない。
        return label.replace(/\s*[（(]\s*[）)]\s*$/, '').replace(/\{\d+\}/g, '').trim();
    }

    function renderFindings(findings) {
        if (!findings || findings.length === 0) {
            $('#cpp-findings-empty').removeClass('d-none');
            return;
        }
        $('#cpp-findings-empty').addClass('d-none');
        $('#cpp-findings-table-wrap').removeClass('d-none');
        const body = $('#cpp-findings-body');
        body.empty();
        const canAct = detail && detail.canEdit && detail.maskLevel !== 'LIMITED';
        findings.forEach(function (f) {
            const statusMeta = FINDING_STATUS_META[f.status];
            const statusLabel = statusMeta
                ? SES.i18n.t(statusMeta.key, statusMeta.fallback)
                : SES.i18n.t('cpp.finding.status.unknown', '状態不明');
            const statusBadge = '<span class="status-badge ' + (statusMeta ? statusMeta.cls : 'status-secondary') + ' text-nowrap">'
                + SES.escapeHtml(statusLabel) + '</span>';
            const codeLabel = findingCodeLabel(f);
            let actions = '';
            if (canAct) {
                // 「確認済にする」（/ack → ACKNOWLEDGED）と「対応開始」（/in-progress → IN_PROGRESS）を
                // 分け、ボタン名と遷移先を一致させる（#843）。表示条件はサーバ側の遷移許可と揃える。
                const canAck = f.status === 'OPEN' || f.status === 'IN_PROGRESS';
                const canStart = f.status === 'OPEN' || f.status === 'ACKNOWLEDGED';
                const canResolve = f.status !== 'RESOLVED';
                const canException = f.status === 'OPEN' || f.status === 'ACKNOWLEDGED' || f.status === 'IN_PROGRESS';
                if (canAck) {
                    actions += '<button type="button" class="btn btn-sm btn-outline-warning py-0 px-2 me-1 tap-target-32" title="' + SES.escapeHtml(SES.i18n.t('cpp.finding.ack', '確認済にする')) + '" onclick="ContractCompliance.ackFinding(' + f.id + ')"><i class="bi bi-check2-square"></i></button>';
                }
                if (canStart) {
                    actions += '<button type="button" class="btn btn-sm btn-outline-primary py-0 px-2 me-1 tap-target-32" title="' + SES.escapeHtml(SES.i18n.t('cpp.finding.start', '対応開始')) + '" onclick="ContractCompliance.startFinding(' + f.id + ')"><i class="bi bi-play-circle"></i></button>';
                }
                if (canResolve) {
                    actions += '<button type="button" class="btn btn-sm btn-outline-success py-0 px-2 me-1 tap-target-32" title="' + SES.i18n.t('cpp.finding.resolve', '解消') + '" onclick="ContractCompliance.resolveFinding(' + f.id + ')"><i class="bi bi-check-circle"></i></button>';
                }
                if (canException) {
                    actions += '<button type="button" class="btn btn-sm btn-outline-info py-0 px-2 tap-target-32" title="' + SES.i18n.t('cpp.finding.exception', '例外承認') + '" onclick="ContractCompliance.exceptionFinding(' + f.id + ')"><i class="bi bi-shield-check"></i></button>';
                }
            }
            // 期限列: 対応期限に加え、例外承認中は有効期限も表示する（#844）。
            const deadlineLines = [];
            if (f.dueDate) {
                deadlineLines.push(SES.escapeHtml(f.dueDate));
            }
            if (f.status === 'EXCEPTION_APPROVED' && f.exceptionExpiresAt) {
                deadlineLines.push(SES.escapeHtml(SES.i18n.t('cpp.finding.expiresAt', '有効期限'))
                    + ':<br>' + SES.escapeHtml(String(f.exceptionExpiresAt).replace('T', ' ').slice(0, 16)));
            }
            body.append(
                '<tr>' +
                '<td class="px-3 py-2 text-nowrap">' + statusBadge + '</td>' +
                '<td class="py-2 small prose-cell"><div class="fw-medium">' + SES.escapeHtml(codeLabel) + '</div></td>' +
                '<td class="px-3 py-2 small text-muted text-nowrap">' + (deadlineLines.join('<br>') || '—') + '</td>' +
                '<td class="px-3 py-2 text-end text-nowrap">' + actions + '</td>' +
                '</tr>');
        });
    }

    // 期間制限の対象外の理由名（画面の言語。#1235）。未知コードは null（サーバ文言へ倒す）。
    function exemptionLabel(type) {
        const known = ['INDEFINITE_EMPLOYMENT', 'AGE_60_OR_OVER', 'FIXED_TERM_PROJECT',
            'LOW_FREQUENCY_WORK', 'CHILDCARE_CARE_LEAVE_SUBSTITUTE'];
        if (!type || known.indexOf(type) === -1) return null;
        return SES.i18n.t('cpp.limitation.exemptionLabel.' + type);
    }

    // 自動判定（無期・60歳以上）の根拠文（画面の言語。#1235）。
    function automaticExemptionBasis(assessment) {
        const type = assessment.exemptionType;
        const during = assessment.exemptDuringDispatch;
        if (type === 'INDEFINITE_EMPLOYMENT') {
            return during
                ? SES.i18n.t('cpp.limitation.exemptionBasis.indefiniteDuring', '雇用条件の登録（派遣の途中で無期）')
                : SES.i18n.t('cpp.limitation.exemptionBasis.indefinite', '雇用条件の登録（無期）');
        }
        if (type === 'AGE_60_OR_OVER') {
            return during
                ? SES.i18n.t('cpp.limitation.exemptionBasis.age60During', '生年月日（派遣の途中で60歳以上）')
                : SES.i18n.t('cpp.limitation.exemptionBasis.age60', '生年月日と派遣開始日（60歳以上）');
        }
        return null;
    }

    // 抵触日の計算日付と理由（起点の契約・日付・数えた契約）を出す（#1025）。
    function renderLimitationAssessment() {
        const box = $('#cpp-limitation-assessment');
        const button = $('#cpp-limitation-apply');
        const a = detail.limitationAssessment;
        button.addClass('d-none').off('click.cppLimitation');
        if (!a || !a.dispatch) {
            box.text('');
            return;
        }
        const lines = [];
        if (a.exempt) {
            // 理由・根拠はサーバの日本語文ではなく理由コードから画面の言語で出す（#1235）。
            // 手入力の根拠（自動判定でないもの）は利用者の入力なので原文のまま出す。
            const reason = exemptionLabel(a.exemptionType) || a.exemptionLabel || a.exemptionType || '';
            const basis = (a.exemptionAutomatic && automaticExemptionBasis(a))
                || a.exemptionBasis;
            lines.push(reason
                ? SES.i18n.t('cpp.limitation.exempt', [reason],
                    '期間制限の対象外（' + reason + '）')
                : SES.i18n.t('cpp.limitation.exemptNoReason', '期間制限の対象外'));
            if (basis) {
                lines.push(SES.i18n.t('cpp.limitation.exemptionBasisLine', [basis],
                    '根拠: ' + basis));
            }
            if (a.exemptDuringDispatch && a.exemptFrom) {
                lines.push(SES.i18n.t('cpp.limitation.exemptFrom', [a.exemptFrom],
                    '対象外になった日: ' + a.exemptFrom));
            }
            box.html(lines.map(function (line) {
                return '<div>' + SES.escapeHtml(line) + '</div>';
            }).join(''));
            return;
        }
        const counted = function (ids) {
            return ids && ids.length
                ? SES.i18n.t('cpp.limitation.countedContracts', [ids.join(', ')],
                    '数えた契約: ' + ids.join(', '))
                : '';
        };
        if (a.workplaceDate) {
            const label = a.workplaceReference
                ? SES.i18n.t('cpp.limitation.workplaceReference', [a.workplaceDate],
                    '事業所単位: ' + a.workplaceDate + '（参考値（派遣先の通知がありません））')
                : SES.i18n.t('cpp.limitation.workplaceNotice', [a.workplaceDate],
                    '事業所単位: ' + a.workplaceDate + '（派遣先の通知）');
            lines.push(label);
            if (a.workplaceOriginStart) {
                lines.push(SES.i18n.t('cpp.limitation.origin',
                    [a.workplaceOriginContractId, a.workplaceOriginStart],
                    '起点の契約: ' + a.workplaceOriginContractId + '（' + a.workplaceOriginStart + '開始）'));
            }
            const workplaceCounted = counted(a.workplaceCountedContractIds);
            if (workplaceCounted) lines.push(workplaceCounted);
        }
        if (a.organizationDate) {
            lines.push(SES.i18n.t('cpp.limitation.organizationComputed', [a.organizationDate],
                '個人単位（組織単位）: ' + a.organizationDate + '（計算）'));
            if (a.organizationOriginStart) {
                lines.push(SES.i18n.t('cpp.limitation.origin',
                    [a.organizationOriginContractId, a.organizationOriginStart],
                    '起点の契約: ' + a.organizationOriginContractId + '（' + a.organizationOriginStart + '開始）'));
            }
            const organizationCounted = counted(a.organizationCountedContractIds);
            if (organizationCounted) lines.push(organizationCounted);
        }
        if (a.workplaceMismatch || a.organizationMismatch) {
            lines.push(SES.i18n.t('compliance.finding.limitationDateMismatch',
                '手入力の抵触日が計算した日付より遅くなっています'));
        }
        if (a.dispatchEndOnOrAfterLimitation) {
            lines.push(SES.i18n.t('compliance.finding.limitationEndOnOrAfter',
                '派遣終了が抵触日以後になっています'));
        }
        box.html(lines.map(function (line) {
            return '<div>' + SES.escapeHtml(line) + '</div>';
        }).join(''));
        if (detail.canEdit && (a.workplaceDate || a.organizationDate)) {
            button.removeClass('d-none').on('click.cppLimitation', function () {
                if (a.workplaceDate) $('#cpp-workplaceLimitationDate').val(a.workplaceDate);
                if (a.organizationDate) $('#cpp-organizationLimitationDate').val(a.organizationDate);
            });
        }
    }

    function buildPayload() {
        const payload = { version: detail.profile ? detail.profile.version : null };
        $('[data-key]').each(function () {
            const key = $(this).data('key');
            if (detail.maskLevel !== 'FULL' && $(this).closest('.cpp-sensitive').length > 0) {
                return;
            }
            // 待遇方式・協定対象はマネージャー（MASK）が変更できない。選択欄の既定値を送ると
            // profileが無い契約で403になるため、省略して現値維持にする（#1194）。
            if (detail.maskLevel === 'MASK' && (key === 'treatmentScheme' || key === 'agreementTargetFlag')) {
                return;
            }
            if (detail.maskLevel === 'LIMITED' && $(this).closest('.cpp-manager-visible').length > 0) {
                return;
            }
            const input = $(this);
            if (input.is(':checkbox')) {
                payload[key] = input.is(':checked') ? 1 : 0;
            } else if (input.is('select')) {
                const v = input.val();
                // 保険の提出有無など文字列の選択肢はそのまま送る（IDの選択肢だけ数値化する）。
                payload[key] = v === '' || v == null ? null
                    : (input.attr('data-value-type') === 'string' ? v : parseInt(v, 10));
            } else if (input.attr('type') === 'number') {
                const v = input.val();
                payload[key] = v !== '' && v != null ? (key === 'dispatchFeeAmount' ? parseFloat(v) : parseInt(v, 10)) : null;
            } else if (input.attr('type') === 'date') {
                const v = input.val();
                payload[key] = v !== '' && v != null ? v : null;
            } else {
                const v = input.val();
                payload[key] = v !== '' && v != null ? v : null;
            }
        });
        payload.breakDetails = collectBreaks();
        payload.breakStartMinute = payload.breakDetails.length
            ? payload.breakDetails[0].startMinute : null;
        payload.breakEndMinute = payload.breakDetails.length
            ? payload.breakDetails[0].endMinute : null;
        return payload;
    }

    function save() {
        $('#cd-save-btn').prop('disabled', true);
        $.ajax({
            url: '/api/contracts/' + contractId + '/compliance-profile',
            method: 'PUT',
            contentType: 'application/json',
            data: JSON.stringify(buildPayload()),
            success: function (res) {
                if (res.code === 200) {
                    Toast.success(SES.i18n.t('cpp.saved', '保存しました'));
                    // #1025: 派遣終了が抵触日以後になる場合は保存を止めず警告する。
                    const assessment = res.data && res.data.limitationAssessment;
                    if (assessment && assessment.dispatchEndOnOrAfterLimitation) {
                        Toast.warning(SES.i18n.t('compliance.finding.limitationEndOnOrAfter',
                            '派遣終了が抵触日以後になっています'));
                    }
                    load();
                } else {
                    Toast.error(res.message || SES.i18n.t('js.common.error_network', '通信エラー'));
                    $('#cd-save-btn').prop('disabled', false);
                }
            },
            error: function (err) {
                const msg = err.responseJSON && err.responseJSON.message
                    ? err.responseJSON.message : SES.i18n.t('js.common.error_network', '通信エラー');
                Toast.error(msg);
                $('#cd-save-btn').prop('disabled', false);
            }
        });
    }

    // ===== #723 BP発注コンプライアンス必須明示事項 =====
    // 契約本体の項目のため compliance-profile とは別に取得・保存する。
    // 保存は通常の契約更新（PUT /api/contracts/{id}）へ、取得済みの現在値を
    // そのまま載せて送り、このカードの6項目だけを差し替える。
    function loadBpCompliance() {
        $.ajax({
            url: '/api/contracts/' + contractId,
            method: 'GET',
            success: function (res) {
                if (res.code !== 200 || !res.data) {
                    return;
                }
                bpContract = res.data;
                renderBasicInfo(bpContract);
                $('#cd-bp-contractDate').val(bpContract.contractDate || '');
                $('#cd-bp-jobDescription').val(bpContract.jobDescription || '');
                $('#cd-bp-workLocation').val(bpContract.workLocation || '');
                $('#cd-bp-inspectionDueDate').val(bpContract.inspectionDueDate || '');
                $('#cd-bp-paymentMethod').val(bpContract.paymentMethod || '');
                $('#cd-bp-paymentDueDate').val(bpContract.paymentDueDate || '');
                // 保存は契約そのものの更新なので、契約を変えられない人（HR等。#1776）は参照だけにする。
                const editable = !!(detail && detail.canEdit)
                    && (SES.action?.can('contract.update') ?? true);
                $('#cd-bp-compliance-card input, #cd-bp-compliance-card textarea')
                    .prop('disabled', !editable);
                $('#cd-bp-save-btn').prop('disabled', !editable);
                $('#cd-bp-compliance-card').removeClass('d-none');
            },
            error: function () {
                // 契約本体が読めない場合はカードを出さない（編集モーダル側で入力できる）。
            }
        });
    }

    // 契約の基本情報（状態・期間・単価・精算条件）。原価は閲覧権限がある人だけに出す。
    function renderBasicInfo(c) {
        const yen = v => v != null ? '¥' + Number(v).toLocaleString() : '-';
        const statusKeys = {
            '準備中': 'contract.detail.status.preparing', '稼動中': 'contract.detail.status.active',
            '終了': 'contract.detail.status.ended', '解約': 'contract.detail.status.cancelled'
        };
        const methodKeys = {
            '上下割': 'contract.settlementMethod.upDown', '中間割': 'contract.settlementMethod.midpoint',
            '直接指定': 'contract.settlementMethod.direct'
        };
        $('#cd-basic-status').text(statusKeys[c.status] ? SES.i18n.t(statusKeys[c.status]) : (c.status || '-'));
        // 状態変更の申請が反映されていない理由（#1595）。
        const statusRequest = SES.contractStatusRequest ? SES.contractStatusRequest.text(c.statusRequest) : null;
        $('#cd-basic-status-request').text(statusRequest || '').toggleClass('d-none', !statusRequest);
        if (statusRequest && c.statusRequest.requestId) {
            // 申請先（承認者）と進み具合は申請の詳細で見られる（#1751）。
            $('#cd-basic-status-request').append(' ', $('<a>')
                .attr('href', '/approval/requests/' + encodeURIComponent(c.statusRequest.requestId))
                .text(c.statusRequest.requestNo || SES.i18n.t('common.detail')));
        }
        $('#cd-basic-period').text((c.startDate || '-') + ' 〜 ' + (c.endDate || ''));
        $('#cd-basic-sellingPrice').text(yen(c.sellingPrice));
        $('#cd-basic-costPrice').text(yen(c.costPrice)).parent().toggleClass('d-none', !c.canViewCost);
        $('#cd-basic-settlement').text(c.settlementHoursMin != null || c.settlementHoursMax != null
            ? (c.settlementHoursMin != null ? c.settlementHoursMin : '') + ' 〜 '
                + (c.settlementHoursMax != null ? c.settlementHoursMax : '') + 'h' : '-');
        $('#cd-basic-settlementMethod').text(methodKeys[c.settlementMethod]
            ? SES.i18n.t(methodKeys[c.settlementMethod]) : (c.settlementMethod || '-'));
        $('#cd-basic-overUnder').text(yen(c.overUnitPrice) + ' / ' + yen(c.underUnitPrice));
        $('#cd-basic-unitMinutes').text(c.settlementUnitMinutes != null ? c.settlementUnitMinutes : '-');
        $('#cd-basic-card').removeClass('d-none');
    }

    function saveBpCompliance() {
        if (!bpContract) return;
        const val = function (sel) {
            const v = $(sel).val();
            return v !== '' && v != null ? v : null;
        };
        const c = bpContract;
        const payload = {
            version: c.version,
            engineerId: c.engineerId,
            projectId: c.projectId,
            customerId: c.customerId,
            salesUserId: c.salesUserId != null ? c.salesUserId : null,
            costCenterId: c.costCenterId != null ? c.costCenterId : null,
            contractType: c.contractType,
            startDate: c.startDate,
            endDate: c.endDate != null ? c.endDate : null,
            sellingPrice: c.sellingPrice,
            // 原価を見られない利用者は送らない（サーバが旧値を保つ。#636）
            costPrice: c.canViewCost === true ? c.costPrice : null,
            settlementHoursMin: c.settlementHoursMin != null ? c.settlementHoursMin : null,
            settlementHoursMax: c.settlementHoursMax != null ? c.settlementHoursMax : null,
            fractionRule: c.fractionRule != null ? c.fractionRule : null,
            directCommandFlag: !!c.directCommandFlag,
            acceptanceRequired: c.acceptanceRequired !== false,
            acceptanceExemptionReason: c.acceptanceExemptionReason != null ? c.acceptanceExemptionReason : null,
            autoRenew: c.autoRenew != null ? c.autoRenew : 0,
            commissionBaseType: c.commissionBaseType != null ? c.commissionBaseType : null,
            commissionRate: c.commissionRate != null ? c.commissionRate : null,
            remarks: c.remarks != null ? c.remarks : null,
            contractDate: val('#cd-bp-contractDate'),
            jobDescription: val('#cd-bp-jobDescription'),
            workLocation: val('#cd-bp-workLocation'),
            inspectionDueDate: val('#cd-bp-inspectionDueDate'),
            paymentMethod: val('#cd-bp-paymentMethod'),
            paymentDueDate: val('#cd-bp-paymentDueDate')
        };
        $('#cd-bp-save-btn').prop('disabled', true);
        $.ajax({
            url: '/api/contracts/' + contractId,
            method: 'PUT',
            contentType: 'application/json',
            data: JSON.stringify(payload),
            success: function (res) {
                if (res.code === 200) {
                    Toast.success(SES.i18n.t('cpp.saved', '保存しました'));
                    loadBpCompliance();
                } else {
                    Toast.error(res.message || SES.i18n.t('js.common.error_network', '通信エラー'));
                    $('#cd-bp-save-btn').prop('disabled', false);
                }
            },
            error: function (err) {
                const msg = err.responseJSON && err.responseJSON.message
                    ? err.responseJSON.message : SES.i18n.t('js.common.error_network', '通信エラー');
                Toast.error(msg);
                $('#cd-bp-save-btn').prop('disabled', false);
            }
        });
    }

    // ===== 法定帳票・交付（T064 B1） =====

    function loadDocuments() {
        $.ajax({
            url: '/api/contracts/' + contractId + '/compliance-documents',
            method: 'GET',
            success: function (res) {
                if (res.code !== 200) {
                    return;
                }
                renderDocuments(res.data || []);
            },
            error: function () {
                // 一覧取得失敗はカードを空のままにする（画面は継続）
            }
        });
    }

    function renderDocuments(deliveries) {
        if (!deliveries || deliveries.length === 0) {
            $('#cd-doc-empty').removeClass('d-none');
            $('#cd-doc-table-wrap').addClass('d-none');
            return;
        }
        $('#cd-documents-card').removeClass('d-none');
        $('#cd-doc-empty').addClass('d-none');
        $('#cd-doc-table-wrap').removeClass('d-none');
        const body = $('#cd-doc-body');
        body.empty();
        deliveries.forEach(function (d) {
            const typeLabel = SES.i18n.t('doc.title.' + d.documentType, d.documentType);
            const deliveryStatusLabels = {
                STORED: SES.i18n.t('cpp.document.status.stored', '保管済'),
                DELIVERED: SES.i18n.t('cpp.document.status.delivered', '交付済'),
                PENDING: SES.i18n.t('cpp.document.status.pending', '交付待ち'),
                FAILED: SES.i18n.t('cpp.document.status.failed', '交付失敗')
            };
            const deliveryStatusLabel = deliveryStatusLabels[d.deliveryStatus]
                || SES.i18n.t('cpp.document.status.unknown', '状態不明');
            const statusBadge = (d.deliveryStatus === 'DELIVERED' || d.deliveryStatus === 'STORED')
                ? '<span class="badge bg-success">' + SES.escapeHtml(deliveryStatusLabel) + '</span>'
                : '<span class="badge bg-secondary">' + SES.escapeHtml(deliveryStatusLabel) + '</span>';
            // 台帳は渡す相手がいないため受領確認を出さず、保存期限を出す（#1023）。
            const confirmed = d.documentType === 'DISPATCH_LEDGER'
                ? '<span class="text-muted small">' + SES.escapeHtml(SES.i18n.t('cpp.document.ledgerRetention', '保存期限'))
                    + ': ' + SES.escapeHtml(d.ledgerRetentionDueDate
                        || SES.i18n.t('cpp.document.ledgerOngoing', '派遣中')) + '</span>'
                : d.confirmedAt
                ? '<span class="text-success small"><i class="bi bi-check-circle"></i> ' + SES.escapeHtml(String(d.confirmedAt).replace('T', ' ').substring(0, 16)) + '</span>'
                : '<button type="button" class="btn btn-sm btn-outline-success py-0 px-2" onclick="ContractCompliance.confirmDelivery(' + d.id + ')">'
                    + SES.i18n.t('cpp.document.confirm', '受領確認') + '</button>';
            const methodLabels = {
                EMAIL: SES.i18n.t('cpp.document.method.EMAIL', 'メール送付'),
                FAX: SES.i18n.t('cpp.document.method.FAX', 'FAX送付'),
                PORTAL: SES.i18n.t('cpp.document.method.PORTAL', 'ポータル交付'),
                PAPER: SES.i18n.t('cpp.document.method.PAPER', '書面交付'),
                OTHER: SES.i18n.t('cpp.document.method.OTHER', 'その他'),
                INTERNAL: SES.i18n.t('cpp.document.status.stored', '保管済')
            };
            const methodLabel = methodLabels[d.deliveryMethod] || d.deliveryMethod || '—';
            const wishLabel = d.recipientWishConfirmed
                ? '<br><span class="text-muted">' + SES.escapeHtml(
                    SES.i18n.t('cpp.document.recipientWishConfirmed', '本人の希望を確認した')
                    + (d.recipientWishConfirmedDate ? ': ' + d.recipientWishConfirmedDate : ''))
                    + '</span>'
                : '';
            const changedBadge = d.contentChangedAfterDelivery
                ? ' <span class="badge bg-warning text-dark">'
                    + SES.escapeHtml(SES.i18n.t('cpp.document.contentChanged',
                        '交付後に内容が変わっています')) + '</span>'
                : '';
            body.append(
                '<tr>' +
                '<td class="px-3 py-2 small">' + SES.escapeHtml(typeLabel) + changedBadge + '</td>' +
                '<td class="py-2 small text-muted">v' + SES.escapeHtml(String(d.templateVersion)) + '</td>' +
                '<td class="py-2">' + statusBadge + '</td>' +
                '<td class="py-2 small">' + SES.escapeHtml(methodLabel) + wishLabel + '</td>' +
                '<td class="py-2 small text-muted">' + SES.escapeHtml(d.deliveredAt ? String(d.deliveredAt).replace('T', ' ').substring(0, 16) : '—') + '</td>' +
                '<td class="py-2 small">' + confirmed + '</td>' +
                '<td class="px-3 py-2 text-end text-nowrap">' +
                '<button type="button" class="btn btn-outline-info btn-sm" title="' + SES.i18n.t('cpp.document.download', 'ダウンロード') + '" onclick="ContractCompliance.downloadDelivery(' + d.id + ')"><i class="bi bi-download"></i></button>' +
                '</td>' +
                '</tr>');
        });
    }

    // 帳票生成は snapshot を進めて profile の版も進める（#1088）。
    // 画面が古い版を持ったままだと、自分の生成の直後の保存が
    // 「他のユーザーが更新しました」で断られる。入力中の値は消さず、
    // 版（と snapshot の指し先）だけを読み直す。版以外の項目が
    // 画面の値と違う時は、他の人の変更を取り込まないよう版も取り込まない。
    function refreshProfileVersion() {
        $.ajax({
            url: '/api/contracts/' + contractId + '/compliance-profile',
            method: 'GET',
            success: function (res) {
                if (res.code !== 200 || !res.data || !res.data.profile
                        || !detail || !detail.profile) {
                    return;
                }
                const fresh = res.data.profile;
                const current = detail.profile;
                const versionKeys = ['version', 'currentSnapshotId',
                    'currentSnapshotVersion', 'updatedAt'];
                const othersChanged = Object.keys(current).some(function (key) {
                    return versionKeys.indexOf(key) < 0
                        && JSON.stringify(current[key]) !== JSON.stringify(fresh[key]);
                });
                if (othersChanged) {
                    return;
                }
                versionKeys.forEach(function (key) {
                    current[key] = fresh[key];
                });
                $('#cd-profile-version').text(
                    current.version != null ? ('v' + current.version) : '');
            }
        });
    }

    function generateDocument() {
        const documentType = $('#cd-doc-type').val();
        const deliveryMethod = $('#cd-doc-method').val();
        $('#cd-doc-generate-btn').prop('disabled', true);
        $.ajax({
            url: '/api/contracts/' + contractId + '/compliance-documents/generate',
            method: 'POST',
            contentType: 'application/json',
            data: JSON.stringify({
                documentType: documentType,
                deliveryMethod: documentType === 'DISPATCH_LEDGER' ? 'INTERNAL' : deliveryMethod,
                recipientContactId: null,
                recipientWishConfirmed: $('#cd-doc-wish-confirmed').is(':checked'),
                recipientWishConfirmedDate: $('#cd-doc-wish-date').val() || null
            }),
            success: function (res) {
                if (res.code === 200) {
                    Toast.success(documentType === 'DISPATCH_LEDGER'
                        ? SES.i18n.t('cpp.document.ledgerStored', '台帳を確定して保管しました')
                        : SES.i18n.t('cpp.documents.generated', '帳票を生成し交付記録を作成しました'));
                    loadDocuments();
                    refreshProfileVersion();
                } else {
                    Toast.error(res.message || SES.i18n.t('js.common.error_network', '通信エラー'));
                }
                $('#cd-doc-generate-btn').prop('disabled', false);
            },
            error: function (err) {
                Toast.error((err.responseJSON && err.responseJSON.message)
                    || SES.i18n.t('js.common.error_network', '通信エラー'));
                $('#cd-doc-generate-btn').prop('disabled', false);
            }
        });
    }

    // #1092: 押しただけで記録せず、受け取った日とメモを入れる窓を出す。
    function confirmDelivery(deliveryId) {
        $('#cd-doc-confirm-delivery-id').val(deliveryId);
        const today = new Date();
        $('#cd-doc-confirm-received-date').val(today.getFullYear() + '-' + String(today.getMonth() + 1).padStart(2, '0') + '-' + String(today.getDate()).padStart(2, '0'));
        $('#cd-doc-confirm-note').val('');
        new bootstrap.Modal(document.getElementById('cd-doc-confirm-modal')).show();
    }

    function submitConfirmDelivery() {
        const deliveryId = $('#cd-doc-confirm-delivery-id').val();
        $.ajax({
            url: '/api/contracts/' + contractId + '/compliance-documents/' + deliveryId + '/confirm',
            method: 'POST',
            data: {
                receivedDate: $('#cd-doc-confirm-received-date').val() || null,
                note: $('#cd-doc-confirm-note').val() || null
            },
            success: function (res) {
                if (res.code === 200) {
                    bootstrap.Modal.getInstance(document.getElementById('cd-doc-confirm-modal')).hide();
                    Toast.success(SES.i18n.t('cpp.documents.confirmed', '受領確認を記録しました'));
                    loadDocuments();
                } else {
                    Toast.error(res.message || SES.i18n.t('js.common.error_network', '通信エラー'));
                }
            },
            error: function (err) {
                Toast.error((err.responseJSON && err.responseJSON.message)
                    || SES.i18n.t('js.common.error_network', '通信エラー'));
                loadDocuments();
            }
        });
    }

function downloadDelivery(deliveryId) {
window.open('/api/contracts/' + contractId + '/compliance-documents/' + deliveryId + '/download', '_blank');
}

/* 応答を blob で受ける要求は、失敗したときの理由も blob に入る。読み出してから出す（#1739）。 */
function blobErrorMessage(nativeXhr) {
    const fallback = SES.i18n.t('js.common.error_network', '通信エラー');
    const body = nativeXhr && nativeXhr.response;
    if (!body || typeof body.text !== 'function') return Promise.resolve(fallback);
    return body.text().then(function (text) {
        return JSON.parse(text).message || fallback;
    }).catch(function () { return fallback; });
}

// P1-6: watermark preview（archive 0・delivery 0・新規タブでinline表示）
function previewDocument() {
const documentType = $('#cd-doc-type').val();
if (!documentType) {
Toast.warning(SES.i18n.t('cpp.document.selectType', '帳票種別を選択してください'));
return;
}
// jQuery は失敗時に blob の中身を渡さないため、元の応答を持っておく
const nativeXhr = $.ajaxSettings.xhr();
$.ajax({
url: '/api/contracts/' + contractId + '/compliance-documents/preview',
xhr: function () { return nativeXhr; },
method: 'POST',
contentType: 'application/json',
data: JSON.stringify({ documentType: documentType, deliveryMethod: 'NONE' }),
xhrFields: { responseType: 'blob' },
// 理由は下の error で読み出して出すため、共通の失敗表示を重ねない
sesErrorHandledByScreen: true,
success: function (blob, status, xhr) {
refreshProfileVersion();
const url = URL.createObjectURL(blob);
window.open(url, '_blank');
setTimeout(function () { URL.revokeObjectURL(url); }, 60000);
},
error: function () {
blobErrorMessage(nativeXhr).then(function (message) { Toast.error(message); });
}
});
}

    // ===== BP注文書（#827） =====
    // API: GET/POST /api/contracts/{id}/bp-orders、GET /api/bp-orders/{id}/pdf。
    // 未定事項の field は BpComplianceServiceImpl の finding field と同値。
    const BP_ORDER_UNDECIDED_FIELDS = [
        { value: 'contractDate', fallback: '委託日' },
        { value: 'period', fallback: '役務の提供期間' },
        { value: 'jobDescription', fallback: '役務内容' },
        { value: 'workLocation', fallback: '提供場所' },
        { value: 'inspectionDueDate', fallback: '検査完了期日' },
        { value: 'paymentMethod', fallback: '支払方法' },
        { value: 'costPrice', fallback: '委託料（月額）' },
        { value: 'paymentDay', fallback: '支払日' },
        { value: 'terms', fallback: '支払条件' },
        { value: 'paymentDueDate', fallback: '支払期日' }
    ];

    function bpOrderUndecidedFieldLabel(field) {
        const entry = BP_ORDER_UNDECIDED_FIELDS.find(function (f) { return f.value === field; });
        return SES.i18n.t('bpOrder.undecided.field.' + field, entry ? entry.fallback : field);
    }

    function bpOrderDateTime(value) {
        return value ? String(value).replace('T', ' ').substring(0, 16) : null;
    }

    function loadBpOrders() {
        $.ajax({
            url: '/api/contracts/' + contractId + '/bp-orders',
            method: 'GET',
            success: function (res) {
                if (res.code !== 200) {
                    return;
                }
                renderBpOrders(res.data || []);
            },
            error: function () {
                // 一覧取得失敗はカードを空のままにする（画面は継続）
            }
        });
    }

    function renderBpOrders(orders) {
        const summary = $('#cd-bp-order-ack-summary');
        if (!orders || orders.length === 0) {
            $('#cd-bp-order-empty').removeClass('d-none');
            $('#cd-bp-order-table-wrap').addClass('d-none');
            summary.text('');
            return;
        }
        $('#cd-bp-order-empty').addClass('d-none');
        $('#cd-bp-order-table-wrap').removeClass('d-none');
        // 一覧は版降順のため先頭が最新版。受領日時をカード見出しにも出す。
        const latest = orders[0];
        const latestLabel = (latest.orderNo || '') + ' '
            + SES.i18n.t('bpOrder.versionLabel', [latest.versionNo], '第' + latest.versionNo + '版');
        summary.text(latest.acknowledgedAt
            ? SES.i18n.t('bpOrder.latestAcknowledgedAt',
                [latestLabel, bpOrderDateTime(latest.acknowledgedAt)],
                '最新版（' + latestLabel + '）受領日時: ' + bpOrderDateTime(latest.acknowledgedAt))
            : SES.i18n.t('bpOrder.latestNotAcknowledged', [latestLabel],
                '最新版（' + latestLabel + '）は未受領です'));
        const body = $('#cd-bp-order-body');
        body.empty();
        orders.forEach(function (o) {
            const statusLabel = SES.i18n.t('bpOrder.status.' + o.status, o.status || '');
            const statusBadge = o.status === 'ISSUED'
                ? '<span class="badge bg-success">' + SES.escapeHtml(statusLabel) + '</span>'
                : '<span class="badge bg-secondary">' + SES.escapeHtml(statusLabel) + '</span>';
            const deliveryLabel = o.deliveryMethod
                ? SES.i18n.t('bpOrder.delivery.' + o.deliveryMethod, o.deliveryMethod) : '—';
            const delivered = bpOrderDateTime(o.deliveredAt)
                || SES.i18n.t('bpOrder.notDelivered', '未交付');
            const acknowledged = o.acknowledgedAt
                ? '<span class="text-success small"><i class="bi bi-check-circle"></i> '
                    + SES.escapeHtml(bpOrderDateTime(o.acknowledgedAt)) + '</span>'
                    + (o.ackMethod
                        ? '<div class="small text-muted">'
                            + SES.escapeHtml(SES.i18n.t('bpOrder.ack.' + o.ackMethod, o.ackMethod)) + '</div>'
                        : '')
                : '<span class="text-muted small">'
                    + SES.escapeHtml(SES.i18n.t('bpOrder.notAcknowledged', '未受領')) + '</span>';
            const amount = o.monthlyAmount != null
                ? '¥' + Number(o.monthlyAmount).toLocaleString() : '—';
            body.append(
                '<tr>' +
                '<td class="px-3 py-2 small">' + SES.escapeHtml(o.orderNo || '—') + '</td>' +
                '<td class="py-2 small text-nowrap">'
                    + SES.escapeHtml(SES.i18n.t('bpOrder.versionLabel', [o.versionNo],
                        '第' + o.versionNo + '版'))
                    + ' ' + statusBadge + '</td>' +
                '<td class="py-2 small text-muted text-nowrap">' + SES.escapeHtml(o.orderDate || '—') + '</td>' +
                '<td class="py-2 small">' + SES.escapeHtml(o.bpCompanyName || '—') + '</td>' +
                '<td class="py-2 small text-end text-nowrap">' + SES.escapeHtml(amount) + '</td>' +
                '<td class="py-2 small text-muted text-nowrap">' + SES.escapeHtml(deliveryLabel) + '</td>' +
                '<td class="py-2 small text-muted text-nowrap">' + SES.escapeHtml(delivered) + '</td>' +
                '<td class="py-2 small text-nowrap">' + acknowledged + '</td>' +
                '<td class="px-3 py-2 text-end text-nowrap">' +
                // PDFは委託料（原価）を含む書面のため原価閲覧権限が無い利用者には出さない（#868）
                (canViewCost()
                    ? '<button type="button" class="btn btn-outline-info btn-sm" title="'
                        + SES.escapeHtml(SES.i18n.t('bpOrder.downloadPdf', 'PDFダウンロード'))
                        + '" onclick="ContractCompliance.downloadBpOrderPdf(' + o.id + ')">'
                        + '<i class="bi bi-download"></i></button>'
                    : '') +
                '</td>' +
                '</tr>');
            const undecided = o.undecidedItems || [];
            if (undecided.length > 0) {
                const items = undecided.map(function (u) {
                    return SES.escapeHtml(SES.i18n.t('bpOrder.undecided.display',
                        [bpOrderUndecidedFieldLabel(u.field), u.reason || '', u.decideBy || ''],
                        '未定: ' + bpOrderUndecidedFieldLabel(u.field)
                            + '（' + (u.reason || '') + '。' + (u.decideBy || '') + 'までに決定）'));
                }).join('<br>');
                body.append('<tr><td colspan="9" class="px-3 py-2 small text-warning">' + items + '</td></tr>');
            }
        });
    }

    function downloadBpOrderPdf(orderId) {
        // ボタンを隠すだけに頼らず、権限なしではPDF取得も開かない（#868）
        if (!canViewCost()) return;
        window.open('/api/bp-orders/' + orderId + '/pdf', '_blank');
        // DOWNLOAD交付はdownload時に交付日時が記録されるため一覧を取り直す。
        setTimeout(loadBpOrders, 1500);
    }

    function openBpOrderModal() {
        // ボタンを隠すだけに頼らず、権限なしでは発行モーダルも開かない（#868）
        if (!canViewCost()) return;
        $('#bp-order-modal-error').addClass('d-none').text('');
        $('#bp-order-orderDate').val('');
        $('#bp-order-deliveryMethod').val('PORTAL');
        $('#bp-order-remarks').val('');
        $('#bp-order-undecided-rows').empty();
        $('#bp-order-issue-submit-btn').prop('disabled', false);
        bootstrap.Modal.getOrCreateInstance('#bpOrderModal').show();
    }

    function addBpOrderUndecidedRow() {
        const options = BP_ORDER_UNDECIDED_FIELDS.map(function (f) {
            return '<option value="' + f.value + '">'
                + SES.escapeHtml(bpOrderUndecidedFieldLabel(f.value)) + '</option>';
        }).join('');
        const row = $(
            '<div class="row g-2 mb-2 bp-order-undecided-row">' +
            '<div class="col-md-3">' +
            '<label class="form-label text-muted small">'
                + SES.escapeHtml(SES.i18n.t('bpOrder.undecided.field', '項目')) + '</label>' +
            '<select class="form-select form-select-sm form-select-dark bg-secondary text-white border-dark bp-order-undecided-field">'
                + options + '</select></div>' +
            '<div class="col-md-5">' +
            '<label class="form-label text-muted small">'
                + SES.escapeHtml(SES.i18n.t('bpOrder.undecided.reason', '未定の理由')) + '</label>' +
            '<input type="text" maxlength="500" class="form-control form-control-sm form-control-dark bg-secondary text-white border-dark bp-order-undecided-reason"></div>' +
            '<div class="col-md-3">' +
            '<label class="form-label text-muted small">'
                + SES.escapeHtml(SES.i18n.t('bpOrder.undecided.decideBy', '決定予定日')) + '</label>' +
            '<input type="date" class="form-control form-control-sm form-control-dark bg-secondary text-white border-dark bp-order-undecided-decideBy"></div>' +
            '<div class="col-md-1 d-flex align-items-end">' +
            '<button type="button" class="btn btn-sm btn-outline-danger bp-order-undecided-remove" title="'
                + SES.escapeHtml(SES.i18n.t('bpOrder.undecided.remove', '削除'))
                + '"><i class="bi bi-trash"></i></button></div>' +
            '</div>');
        row.find('.bp-order-undecided-remove').on('click', function () {
            row.remove();
        });
        $('#bp-order-undecided-rows').append(row);
    }

    function issueBpOrder() {
        if (!canViewCost()) return;
        const undecidedItems = [];
        const seenFields = new Set();
        let validationError = null;
        $('.bp-order-undecided-row').each(function () {
            const field = $(this).find('.bp-order-undecided-field').val();
            const reason = $(this).find('.bp-order-undecided-reason').val().trim();
            const decideBy = $(this).find('.bp-order-undecided-decideBy').val();
            if (!field || !reason || !decideBy) {
                validationError = SES.i18n.t('bpOrder.undecided.required',
                    '未定事項は項目・理由・決定予定日をすべて入力してください');
                return false;
            }
            if (seenFields.has(field)) {
                validationError = SES.i18n.t('bpOrder.undecided.duplicate',
                    '同じ項目の未定事項が重複しています');
                return false;
            }
            seenFields.add(field);
            undecidedItems.push({ field: field, reason: reason, decideBy: decideBy });
        });
        if (validationError) {
            $('#bp-order-modal-error').text(validationError).removeClass('d-none');
            return;
        }
        const orderDate = $('#bp-order-orderDate').val();
        const remarks = $('#bp-order-remarks').val().trim();
        const payload = {
            orderDate: orderDate !== '' && orderDate != null ? orderDate : null,
            deliveryMethod: $('#bp-order-deliveryMethod').val() || 'PORTAL',
            undecidedItems: undecidedItems,
            remarks: remarks !== '' ? remarks : null
        };
        $('#bp-order-modal-error').addClass('d-none').text('');
        $('#bp-order-issue-submit-btn').prop('disabled', true);
        $.ajax({
            url: '/api/contracts/' + contractId + '/bp-orders',
            method: 'POST',
            contentType: 'application/json',
            data: JSON.stringify(payload),
            success: function (res) {
                if (res.code === 200) {
                    bootstrap.Modal.getInstance('#bpOrderModal').hide();
                    Toast.success(SES.i18n.t('bpOrder.issued', '注文書を発行しました'));
                    const warnings = (res.data && res.data.warnings) || [];
                    warnings.forEach(function (code) {
                        const label = SES.i18n.t('bpOrder.warning.' + code, code);
                        Toast.warning(SES.i18n.t('bpOrder.warnings', [label], '警告: ' + label));
                    });
                    loadBpOrders();
                } else {
                    // compliance不足等は未定事項を追記して再発行できるようmodal内に表示する。
                    $('#bp-order-modal-error')
                        .text(res.message || SES.i18n.t('js.common.error_network', '通信エラー'))
                        .removeClass('d-none');
                    $('#bp-order-issue-submit-btn').prop('disabled', false);
                }
            },
            error: function (err) {
                $('#bp-order-modal-error')
                    .text((err.responseJSON && err.responseJSON.message)
                        || SES.i18n.t('js.common.error_network', '通信エラー'))
                    .removeClass('d-none');
                $('#bp-order-issue-submit-btn').prop('disabled', false);
            }
        });
    }

    // ===== finding対応（T065 B2） =====

    function findingAction(url, body, successKey) {
        $.ajax({
            url: url,
            method: 'POST',
            contentType: 'application/json',
            data: body ? JSON.stringify(body) : '{}',
            success: function (res) {
                if (res.code === 200) {
                    Toast.success(SES.i18n.t(successKey, '記録しました'));
                    load();
                } else {
                    Toast.error(res.message || SES.i18n.t('js.common.error_network', '通信エラー'));
                }
            },
            error: function (err) {
                Toast.error((err.responseJSON && err.responseJSON.message)
                    || SES.i18n.t('js.common.error_network', '通信エラー'));
            }
        });
    }

    function ackFinding(findingId) {
        findingAction('/api/contracts/' + contractId + '/compliance-findings/' + findingId + '/ack',
            null, 'cpp.finding.ackDone');
    }

    function startFinding(findingId) {
        findingAction('/api/contracts/' + contractId + '/compliance-findings/' + findingId + '/in-progress',
            null, 'cpp.finding.startDone');
    }

    function resolveFinding(findingId) {
        Swal.fire({
            title: SES.i18n.t('cpp.finding.resolve', '解消'),
            input: 'textarea',
            inputLabel: SES.i18n.t('cpp.finding.notePrompt', '対応内容・根拠'),
            inputPlaceholder: SES.i18n.t('cpp.finding.notePrompt', '対応内容・根拠'),
            inputAttributes: { required: 'required' },
            showCancelButton: true,
            confirmButtonText: SES.i18n.t('common.register', '登録'),
            cancelButtonText: SES.i18n.t('common.cancel', 'キャンセル')
        }).then(function (result) {
            if (!result.isConfirmed || !result.value) {
                return;
            }
            findingAction('/api/contracts/' + contractId + '/compliance-findings/' + findingId + '/resolve',
                { note: result.value, evidenceDocumentId: null }, 'cpp.finding.resolveDone');
        });
    }

    function exceptionFinding(findingId) {
        // ブラウザ標準promptではなく、根拠と有効期限（日時ピッカー）を1つのモーダルで入力する（#576）。
        Swal.fire({
            title: SES.i18n.t('cpp.finding.exception', '例外承認'),
            html:
                '<label class="form-label small d-block text-start" for="cpp-exception-note">'
                + SES.escapeHtml(SES.i18n.t('cpp.finding.notePrompt', '対応内容・根拠')) + '</label>'
                + '<textarea id="cpp-exception-note" class="form-control mb-3" rows="3"></textarea>'
                + '<label class="form-label small d-block text-start" for="cpp-exception-expires">'
                + SES.escapeHtml(SES.i18n.t('cpp.finding.expiresAt', '有効期限')) + '</label>'
                + '<input id="cpp-exception-expires" type="datetime-local" class="form-control">',
            focusConfirm: false,
            showCancelButton: true,
            confirmButtonText: SES.i18n.t('common.register', '登録'),
            cancelButtonText: SES.i18n.t('common.cancel', 'キャンセル'),
            preConfirm: function () {
                const note = document.getElementById('cpp-exception-note').value.trim();
                const expiresInput = document.getElementById('cpp-exception-expires');
                // #929 ピッカーで text 化された手入力を ISO へ正規化してから判定する
                const expiresAt = window.SesDatePicker
                    ? SesDatePicker.normalize('datetime-local', expiresInput.value)
                    : expiresInput.value;
                if (expiresAt) expiresInput.value = expiresAt;
                if (!note) {
                    Swal.showValidationMessage(SES.i18n.t('cpp.finding.noteRequired', '対応内容・根拠を入力してください'));
                    return false;
                }
                if (!expiresAt) {
                    Swal.showValidationMessage(expiresInput.value
                        ? SES.i18n.t('datePicker.invalid')
                        : SES.i18n.t('cpp.finding.expiresRequired', '有効期限を入力してください'));
                    return false;
                }
                return { note: note, expiresAt: expiresAt };
            }
        }).then(function (result) {
            if (!result.isConfirmed || !result.value) {
                return;
            }
            findingAction('/api/contracts/' + contractId + '/compliance-findings/' + findingId + '/exception',
                { note: result.value.note, expiresAt: result.value.expiresAt }, 'cpp.finding.exceptionDone');
        });
    }

    function formatMinutesToHhmm(raw) {
        if (raw === '' || raw === null || raw === undefined) return '';
        const n = Number(raw);
        if (!Number.isFinite(n) || n < 0 || n >= 1440) return '';
        const h = String(Math.floor(n / 60)).padStart(2, '0');
        const m = String(Math.floor(n % 60)).padStart(2, '0');
        return h + ':' + m;
    }

    function parseHhmmToMinutes(val) {
        if (!val || typeof val !== 'string' || !val.includes(':')) return '';
        const parts = val.split(':');
        const h = parseInt(parts[0], 10);
        const m = parseInt(parts[1], 10);
        if (!Number.isFinite(h) || !Number.isFinite(m) || h < 0 || h > 23 || m < 0 || m > 59) return '';
        return String(h * 60 + m);
    }

    function refreshMinuteHintFor(inputId, skipPickerSync) {
        const el = document.getElementById(inputId);
        const hint = document.querySelector('.cpp-time-hint[data-for="' + inputId + '"]');
        if (el && hint) {
            hint.textContent = (el.value !== '' && el.value != null) ? '(' + el.value + '分)' : '';
        }
        if (el && !skipPickerSync) {
            const picker = document.querySelector('.cpp-time-picker[data-minute-target="' + inputId + '"]');
            if (picker) {
                picker.value = formatMinutesToHhmm(el.value);
            }
        }
    }

    function refreshAllMinuteHints() {
        document.querySelectorAll('.cpp-minute-input').forEach(function (el) {
            refreshMinuteHintFor(el.id);
        });
    }

    // 派遣先待遇情報の追加（#1026。変更は新しい行の追加で、既存行は書き換えない）。
    function addClientTreatmentInfo() {
        const formData = new FormData();
        const scheme = $('#cd-cti-scheme').val();
        const receivedDate = $('#cd-cti-received-date').val();
        const summary = $('#cd-cti-summary').val();
        // 空のまま送ると理由の分からない400になるため、送る前に足りない項目を知らせる（#1739）
        if (!scheme || !receivedDate) {
            Toast.warning(!scheme ? SES.i18n.t('clientTreatmentInfo.error.invalidScheme', '待遇方式を選択してください')
                : SES.i18n.t('clientTreatmentInfo.error.receivedDateRequired', '受け取った日を入力してください'));
            $(!scheme ? '#cd-cti-scheme' : '#cd-cti-received-date').trigger('focus');
            return;
        }
        if (scheme) { formData.append('treatmentScheme', scheme); }
        if (receivedDate) { formData.append('receivedDate', receivedDate); }
        if (summary) { formData.append('summary', summary); }
        const fileInput = document.getElementById('cd-cti-file');
        if (fileInput && fileInput.files && fileInput.files.length > 0) {
            formData.append('file', fileInput.files[0]);
        }
        $.ajax({
            url: '/api/contracts/' + contractId + '/client-treatment-info',
            method: 'POST',
            data: formData,
            processData: false,
            contentType: false,
            success: function (res) {
                if (res.code === 200) {
                    Toast.success(SES.i18n.t('clientTreatmentInfo.msg.saved', '派遣先待遇情報を追加しました'));
                    $('#cd-client-treatment-form')[0].reset();
                    loadClientTreatmentInfo();
                    load();
                } else {
                    Toast.error(res.message || SES.i18n.t('js.common.error_network', '通信エラー'));
                }
            },
            error: function (err) {
                Toast.error((err.responseJSON && err.responseJSON.message)
                    || SES.i18n.t('js.common.error_network', '通信エラー'));
            }
        });
    }

    function downloadClientTreatmentFile(documentId) {
        // 文書台帳の版download経由。取得可否はサーバ側の権限確認で決まる（#1026）。
        window.open('/api/documents/' + documentId + '/versions/1/download', '_blank');
    }

return {
init: init, save: save, saveBpCompliance: saveBpCompliance,
addClientTreatmentInfo: addClientTreatmentInfo, downloadClientTreatmentFile: downloadClientTreatmentFile,
startFinding: startFinding,
generateDocument: generateDocument, previewDocument: previewDocument,
addBreak: addBreak, fillDefaultText: fillDefaultText,
confirmDelivery: confirmDelivery, submitConfirmDelivery: submitConfirmDelivery, downloadDelivery: downloadDelivery,
openBpOrderModal: openBpOrderModal, addBpOrderUndecidedRow: addBpOrderUndecidedRow,
issueBpOrder: issueBpOrder, downloadBpOrderPdf: downloadBpOrderPdf,
ackFinding: ackFinding, resolveFinding: resolveFinding, exceptionFinding: exceptionFinding
};
})();

$(function () {
    ContractCompliance.init();
});
