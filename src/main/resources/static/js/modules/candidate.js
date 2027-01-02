// ==========================================
// 候補者管理(採用パイプライン) - 一覧・詳細共通JS
// SalesActivity/Proposalとは意図的にコード共有しない独立実装(design.md参照)
// ==========================================

let candidateId = null;
let candidateVersion = null;
let candidateCurrentStage = null;
let candidateNextActionBefore = '';
let candidateSaving = false;

$(document).ready(function() {
    // 一覧画面
    if ($('#candidate-table-body').length) {
        loadCandidates(1);
    }

    // 詳細画面
    if ($('#timeline-container').length) {
        const urlParams = new URLSearchParams(window.location.search);
        candidateId = urlParams.get('id');
        if (candidateId) {
            // 履歴は詳細取得成功後にだけ読む。存在しないIDで詳細・履歴の両方が
            // エラートーストを重ねないため（#455）。
            loadCandidateDetail();
        } else {
            Toast.error(SES.i18n.t('error.candidate.notFound'));
        }
    }

    // 候補者モーダルは新規/編集で見出しと保存ボタンを切り替える（#220）
    const candidateModal = document.getElementById('candidateModal');
    if (candidateModal) {
        candidateModal.addEventListener('show.bs.modal', function() {
            const isEdit = !!$('#cand-id').val();
            $('#candidateModalTitle').text(SES.i18n.t(isEdit ? 'candidate.edit' : 'candidate.new'));
            $('#candidateSaveLabel').text(SES.i18n.t(isEdit ? 'common.update' : 'common.create'));
        });
    }

    // ステージ変更モーダル表示時に理由必須表示を初期化
    const stageModal = document.getElementById('stageModal');
    if (stageModal) {
        stageModal.addEventListener('show.bs.modal', function() {
            document.getElementById('stage-form').reset();
            restrictStageOptions();
            toggleReasonRequired();
        });
    }
});

// ==========================================
// 一覧画面
// ==========================================

function loadCandidates(page = 1) {
    const data = {
        current: page,
        size: 10,
        name: $('#searchName').val(),
        stage: $('#searchStage').val(),
        skillKeyword: $('#searchSkill').val()
    };

    $.ajax({
        url: '/api/candidates',
        method: 'GET',
        data: data,
        success: function(res) {
            if (res.code === 200 && res.data) {
                renderCandidates(res.data.records || res.data);
                if (res.data.total !== undefined) {
                    renderCandidatePagination(res.data);
                }
            } else {
                Toast.error(SES.i18n.t('error.getDataFailed'));
            }
        },
        error: function(err) {
            console.error(err);
            if (!err || !err.status) {
                Toast.error(SES.i18n.t('error.networkError'));
            }
        }
    });
}

function stageBadgeClass(stage) {
    switch (stage) {
        case '入社': return 'status-success';
        case '内定': return 'status-success';
        case '不採用':
        case '内定辞退': return 'status-danger';
        case '応募受付': return 'status-secondary';
        default: return 'status-warning';
    }
}

function stageLabel(stage) {
    const map = {
        '応募受付': 'candidate.stage.applied',
        '書類選考': 'candidate.stage.documentScreening',
        '一次面談': 'candidate.stage.firstInterview',
        '最終面談': 'candidate.stage.finalInterview',
        '内定': 'candidate.stage.offer',
        '内定辞退': 'candidate.stage.offerDeclined',
        '入社': 'candidate.stage.hired',
        '不採用': 'candidate.stage.rejected'
    };
    return map[stage] ? SES.i18n.t(map[stage]) : (stage || '-');
}

function renderCandidates(records) {
    const tbody = $('#candidate-table-body');
    tbody.empty();

    if (!records || records.length === 0) {
        tbody.append('<tr><td colspan="8" class="text-center text-muted py-4">' + SES.i18n.t('common.noData') + '</td></tr>');
        return;
    }

    const todayStr = SES.util.getLocalDateString();

    records.forEach(c => {
        const isOverdue = c.nextActionDate && c.nextActionDate <= todayStr
            && c.currentStage !== '入社' && c.currentStage !== '不採用' && c.currentStage !== '内定辞退';
        const nextActionHtml = c.nextActionDate
            ? `<span class="${isOverdue ? 'text-danger fw-bold' : 'text-light'}">${SES.escapeHtml(c.nextActionDate)}${isOverdue ? ' <i class="bi bi-exclamation-circle ms-1" title="' + SES.i18n.t('candidate.overdue') + '"></i>' : ''}</span>`
            : '-';

        const tr = `
            <tr>
                <td class="ps-4 candidate-name-cell">
                    <a href="/candidate/detail?id=${c.id}" class="text-light text-decoration-none fw-bold">${SES.escapeHtml(c.name || '-')}</a>
                </td>
                <td><span class="status-badge ${stageBadgeClass(c.currentStage)}">${SES.escapeHtml(stageLabel(c.currentStage))}</span></td>
                <td class="text-truncate" style="max-width: 220px;">${SES.escapeHtml(c.contactEmail || '-')}</td>
                <td class="text-truncate" style="max-width: 260px;">${SES.escapeHtml(c.skillSummary || '-')}</td>
                <td class="text-end tabular-nums text-nowrap">${c.desiredRate != null ? Number(c.desiredRate).toLocaleString() : '-'}</td>
                <td>${SES.escapeHtml(c.source || '-')}</td>
                <td>${nextActionHtml}</td>
                <td class="text-end pe-4">
<div class="d-flex flex-wrap justify-content-end align-items-center gap-1"><div class="btn-group btn-group-sm" role="group">
                        <a href="/candidate/detail?id=${c.id}" class="btn btn-outline-secondary text-light border-secondary"><i class="bi bi-eye"></i></a>
                        <button type="button" class="btn btn-outline-primary text-primary border-primary ms-1" onclick="editCandidate(${c.id})"><i class="bi bi-pencil"></i></button>
                        <button type="button" class="btn btn-outline-danger text-danger border-danger ms-1" onclick="deleteCandidate(${c.id}, ${Number.isInteger(c.version) ? c.version : 0})"><i class="bi bi-trash"></i></button>
                    </div>
                </div>
</td>
            </tr>
        `;
        tbody.append(tr);
    });
}

function renderCandidatePagination(pageData) {
    const container = $('#candidate-pagination');
    if (pageData.total === 0) {
        container.html('<div class="text-muted small ps-2">' + SES.i18n.t('common.page.totalZero') + '</div>');
        return;
    }

    let html = `<div class="text-muted small ps-2">` + SES.i18n.t('common.page.totalCount', [pageData.total]) + `</div>
        <nav aria-label="Page navigation"><ul class="pagination pagination-sm mb-0 pe-2">`;

    if (pageData.current > 1) {
        html += `<li class="page-item"><a class="page-link bg-dark border-secondary text-light" href="javascript:void(0)" onclick="loadCandidates(${pageData.current - 1})"><i class="bi bi-chevron-left"></i></a></li>`;
    } else {
        html += `<li class="page-item disabled"><a class="page-link bg-dark border-secondary text-muted" href="javascript:void(0)" tabindex="-1"><i class="bi bi-chevron-left"></i></a></li>`;
    }

    const pageItems = (SES.pagination && typeof SES.pagination.pageRange === 'function')
        ? SES.pagination.pageRange(pageData.current, pageData.pages)
        : Array.from({ length: pageData.pages }, (_, idx) => idx + 1);
    pageItems.forEach(item => {
        if (item === '...') {
            html += `<li class="page-item disabled"><span class="page-link bg-dark border-secondary text-muted">...</span></li>`;
        } else if (item === pageData.current) {
            html += `<li class="page-item active" aria-current="page"><a class="page-link bg-primary border-primary" href="javascript:void(0)">${item}</a></li>`;
        } else {
            html += `<li class="page-item"><a class="page-link bg-dark border-secondary text-light" href="javascript:void(0)" onclick="loadCandidates(${item})">${item}</a></li>`;
        }
    });

    if (pageData.current < pageData.pages) {
        html += `<li class="page-item"><a class="page-link bg-dark border-secondary text-light" href="javascript:void(0)" onclick="loadCandidates(${pageData.current + 1})"><i class="bi bi-chevron-right"></i></a></li>`;
    } else {
        html += `<li class="page-item disabled"><a class="page-link bg-dark border-secondary text-light" href="javascript:void(0)"><i class="bi bi-chevron-right"></i></a></li>`;
    }

    html += `</ul></nav>`;
    container.html(html);
}

function editCandidate(id) {
    $.ajax({
        url: '/api/candidates/' + id,
        method: 'GET',
        success: function(res) {
            if (res.code === 200 && res.data) {
                const c = res.data;
                candidateVersion = c.version;
    candidateCurrentStage = c.currentStage;
    $('#btn-change-stage').prop('disabled', false);
                $('#cand-id').val(c.id);
                $('#cand-name').val(c.name || '');
                $('#cand-contactEmail').val(c.contactEmail || '');
                $('#cand-contactPhone').val(c.contactPhone || '');
                $('#cand-skillSummary').val(c.skillSummary || '');
                $('#cand-desiredRate').val(c.desiredRate ?? '');
                $('#cand-source').val(c.source || '');
                $('#cand-nextActionDate').val(c.nextActionDate || '');
                candidateNextActionBefore = c.nextActionDate || '';
                $('#cand-remarks').val(c.remarks || '');
                bootstrap.Modal.getOrCreateInstance(document.getElementById('candidateModal')).show();
            } else {
                Toast.error(SES.i18n.t('error.getDataFailed'));
            }
        },
        error: function(err) {
            console.error(err);
            if (!err || !err.status) {
                Toast.error(SES.i18n.t('error.networkError'));
            }
        }
    });
}

function saveCandidate() {
    // type=email / min=0 等の入力制約を送信前に確認する（#217。サーバー側でも検証する）
    const form = document.getElementById('candidate-form');
    if (form && !form.checkValidity()) {
        form.reportValidity();
        return;
    }
    // ダブルクリック等による二重登録を防ぐ（#222）
    if (candidateSaving) return;
    const name = $('#cand-name').val();
    if (!name) {
        Toast.error(SES.i18n.t('validation.required', SES.i18n.t('candidate.name')));
        return;
    }
    candidateSaving = true;
    $('#candidateSaveBtn').prop('disabled', true);

    const id = $('#cand-id').val();
    const isUpdate = !!id;
    const url = isUpdate ? '/api/candidates/' + id : '/api/candidates';
    const method = isUpdate ? 'PUT' : 'POST';

    const data = {
        name: name,
        contactEmail: $('#cand-contactEmail').val() || null,
        contactPhone: $('#cand-contactPhone').val() || null,
        skillSummary: $('#cand-skillSummary').val() || null,
        desiredRate: $('#cand-desiredRate').val() ? parseInt($('#cand-desiredRate').val()) : null,
        source: $('#cand-source').val() || null,
        nextActionDate: $('#cand-nextActionDate').val() || null,
        remarks: $('#cand-remarks').val() || null
    };
    if (isUpdate) {
        data.expectedVersion = candidateVersion;
    }

    SES.pastDate.confirm([{
        label: SES.i18n.t('candidate.nextActionDate'), value: data.nextActionDate,
        before: isUpdate ? candidateNextActionBefore : ''
    }], () => checkCandidateDuplicateThenSave(data, isUpdate, id, url, method), () => {
        candidateSaving = false;
        $('#candidateSaveBtn').prop('disabled', false);
    });
}

/**
 * 同じ連絡先メール・電話番号の候補者がいれば警告して確認を取る（#1149、BP会社の#317と同じ形）。
 * 自動統合も登録拒否もせず、確認後にそのまま登録できる。
 * 確認APIが失敗した場合は登録を止めない（警告は補助機能のため）。
 */
function checkCandidateDuplicateThenSave(data, isUpdate, id, url, method) {
    if (!data.contactEmail && !data.contactPhone) {
        submitCandidate(data, isUpdate, url, method);
        return;
    }
    $.ajax({
        url: '/api/candidates/duplicate-candidates',
        method: 'GET',
        data: {
            contactEmail: data.contactEmail || undefined,
            contactPhone: data.contactPhone || undefined,
            excludeId: id || undefined
        },
        success: function(res) {
            const duplicates = (res.code === 200 && Array.isArray(res.data)) ? res.data : [];
            if (duplicates.length === 0) {
                submitCandidate(data, isUpdate, url, method);
                return;
            }
            const names = duplicates.map(d => SES.escapeHtml(d.name || '-')).join('、');
            Swal.fire({
                title: SES.i18n.t('candidate.duplicate.title'),
                html: SES.i18n.t('candidate.duplicate.warning', [names]),
                icon: 'warning',
                showCancelButton: true,
                confirmButtonText: SES.i18n.t('candidate.duplicate.confirm'),
                cancelButtonText: SES.i18n.t('common.cancel')
            }).then((result) => {
                if (result.isConfirmed) {
                    submitCandidate(data, isUpdate, url, method);
                } else {
                    candidateSaving = false;
                    $('#candidateSaveBtn').prop('disabled', false);
                }
            });
        },
        error: function() {
            submitCandidate(data, isUpdate, url, method);
        }
    });
}

function submitCandidate(data, isUpdate, url, method) {
    $.ajax({
        url: url,
        method: method,
        contentType: 'application/json',
        data: JSON.stringify(data),
        success: function(res) {
            if (res.code === 200) {
                Toast.success(isUpdate ? SES.i18n.t('success.update') : SES.i18n.t('success.create'));
                bootstrap.Modal.getOrCreateInstance(document.getElementById('candidateModal')).hide();
                $('#candidate-form')[0].reset();
                $('#cand-id').val('');
                loadCandidates(1);
            } else {
                Toast.error(res.message || SES.i18n.t('error.saveFailed'));
            }
        },
        error: function(err) {
            console.error(err);
            if (!err || !err.status) {
                Toast.error(SES.i18n.t('error.networkError'));
            }
        }
    }).always(function() {
        // complete: を渡すと共通の ajaxSetup complete（サーバー文言・401案内）が
        // 置き換わって動かなくなるため、後処理は .always で行う（#1559レビュー中1）。
        candidateSaving = false;
        $('#candidateSaveBtn').prop('disabled', false);
    });
}

function deleteCandidate(id, version) {
    Swal.fire({
        title: SES.i18n.t('common.deleteConfirmTitle'),
        text: SES.i18n.t('confirm.deleteCandidate'),
        icon: 'warning',
        showCancelButton: true,
        confirmButtonColor: '#dc3545',
        cancelButtonColor: '#6c757d',
        confirmButtonText: SES.i18n.t('common.delete'),
        cancelButtonText: SES.i18n.t('common.cancel')
    }).then((result) => {
        if (result.isConfirmed) {
            $.ajax({
                url: '/api/candidates/' + id,
                method: 'DELETE',
                data: { expectedVersion: version },
                success: function(res) {
                    if (res.code === 200) {
                        Toast.success(SES.i18n.t('success.delete'));
                        loadCandidates(1);
                    } else {
                        Toast.error(res.message || SES.i18n.t('error.deleteFailed'));
                    }
                },
                error: function(err) {
                    console.error(err);
                    if (!err || !err.status) {
                        Toast.error(SES.i18n.t('error.networkError'));
                    }
                }
            });
        }
    });
}

// ==========================================
// 詳細画面
// ==========================================

function loadCandidateDetail() {
    $.ajax({
        url: '/api/candidates/' + candidateId,
        method: 'GET',
        success: function(res) {
            if (res.code === 200 && res.data) {
                renderCandidateDetail(res.data);
                loadCandidateActivities();
            } else {
                Toast.error(res.message || SES.i18n.t('error.candidate.notFound'));
            }
        },
        error: function(err) {
            // サーバーのエラーメッセージは common.js のグローバル ajaxError が
            // 1件だけ表示する。ここで「通信エラー」を重ねない（#455）。
            // ただし通信自体が失敗し応答が無い場合はグローバル側も出さないため、ここで出す。
            console.error(err);
            if (!err || !err.status) {
                Toast.error(SES.i18n.t('error.networkError'));
            }
        }
    });
}

function renderCandidateDetail(c) {
    candidateVersion = c.version;
    candidateCurrentStage = c.currentStage;
    $('#btn-change-stage').prop('disabled', false);
    $('#header-candidate-name').text(c.name || '-');
    $('#info-name').text(c.name || '-');
    $('#info-currentStage').text(stageLabel(c.currentStage));
    $('#info-contactEmail').text(c.contactEmail || '-');
    $('#info-contactPhone').text(c.contactPhone || '-');
    $('#info-desiredRate').text(c.desiredRate != null ? Number(c.desiredRate).toLocaleString() : '-');
    $('#info-source').text(c.source || '-');
    $('#info-nextActionDate').text(c.nextActionDate || '-');
    $('#link-register-interview').attr('href', '/interview/list?subjectType=CANDIDATE&subjectId=' + candidateId);
    $.get('/api/interviews/next', { subjectType: 'CANDIDATE', subjectId: candidateId }, function (res) {
        if (res.code === 200 && res.data) {
            $('#info-nextInterview').text(String(res.data.startAt).replace('T', ' ').substring(0, 16));
        }
    });
    // 変換済みの場合は変換先要員のIDと要員詳細への導線を表示する（#839）。
    // IDは数値として検証してからリンクに使い、未変換時は行自体を隠す。
    const convertedEngineerId = Number(c.convertedEngineerId);
    if (Number.isSafeInteger(convertedEngineerId) && convertedEngineerId > 0) {
        const link = SES.menu.can('engineer')
            ? $('<a>').attr('href', '/engineer/detail?id=' + encodeURIComponent(convertedEngineerId)).text(convertedEngineerId)
            : $('<span>').text(convertedEngineerId);
        $('#info-convertedEngineerId').empty().append(link);
        $('#row-convertedEngineer').removeClass('d-none');
    } else {
        $('#info-convertedEngineerId').text('-');
        $('#row-convertedEngineer').addClass('d-none');
    }
    $('#info-skillSummary').text(c.skillSummary || '-');
    $('#info-remarks').text(c.remarks || '-');

    // 「エンジニアとして登録」はサーバー条件どおり「入社」のみ表示する（#221。
    // 「内定」で出すと押下時に notHiredStage エラーになる）。
    // 「スキルシートから要員化」はステージ条件が無いため従来どおり「内定」「入社」で表示する。
    // (design.md 2.2/3章: converted済みなら再度の変換は行わない)
    // 登録は要員の新規作成画面で行うため、その画面を開けない人には出さない（#1508）。
    $('#btn-convert-engineer').toggleClass('d-none', !(c.currentStage === '入社'
        && !c.convertedEngineerId && SES.menu.can('engineer')));
    $('#btn-ingest-resume').toggleClass('d-none',
        !((c.currentStage === '入社' || c.currentStage === '内定') && !c.convertedEngineerId
            && SES.menu.can('resume-ingestion')));
    // 内定になったら「労働条件を作る」への導線を出す（#1257。カードがある管理者・HRだけ）。
    // 労働条件の一覧を読み終わる前に判定すると、確定済みでも「無い」になって
    // 案内が出てしまうため、読み込み完了を待ってから判定する（#1333）。
    const laborCard = document.getElementById('labor-condition-card');
    if (laborCard && c.currentStage === '内定' && window.LaborConditionCard) {
        LaborConditionCard.whenLoaded(function () {
            if (!LaborConditionCard.hasConditions()) {
                laborCard.scrollIntoView({ behavior: 'smooth', block: 'center' });
                Toast.info(SES.i18n.t('laborCondition.createForOffer', '労働条件を作る'));
            }
        });
    }
}

function loadCandidateActivities() {
    $.ajax({
        url: '/api/candidates/' + candidateId + '/activities',
        method: 'GET',
        success: function(res) {
            if (res.code === 200) {
                renderActivities(res.data || []);
            }
        },
        error: function(err) {
            console.error(err);
        }
    });
}

function renderActivities(records) {
    const container = $('#timeline-container');
    container.empty();

    if (!records || records.length === 0) {
        container.append('<div class="text-center text-muted py-4">' + SES.i18n.t('candidate.emptyActivity') + '</div>');
        return;
    }

    let html = '<div class="timeline position-relative ps-4 py-2" style="border-left: 2px solid #343a40;">';

    records.forEach(act => {
        const isReasonStage = act.stage === '不採用' || act.stage === '内定辞退';
        const borderClass = isReasonStage ? 'border-danger' : 'border-secondary';
        const bgClass = isReasonStage ? 'bg-danger bg-opacity-10' : 'bg-dark';

        html += `
            <div class="timeline-item position-relative mb-4">
                <div class="position-absolute bg-dark border border-secondary rounded-circle d-flex align-items-center justify-content-center text-primary" style="width: 32px; height: 32px; left: -41px; top: 0;">
                    <i class="bi bi-arrow-repeat"></i>
                </div>
                <div class="card ${bgClass} ${borderClass} shadow-sm">
                    <div class="card-body p-3">
                        <div class="d-flex justify-content-between align-items-start mb-2">
                            <h6 class="mb-1 text-light">${SES.escapeHtml(stageLabel(act.stage))}</h6>
                            <span class="text-muted small"><i class="bi bi-calendar3 me-1"></i>${SES.escapeHtml((act.changedAt || '').replace('T', ' '))}</span>
                        </div>
                        ${act.changedByName ? `<div class="text-light small mb-1"><strong>${SES.escapeHtml(SES.i18n.t('candidate.activity.changedBy'))}:</strong> ${SES.escapeHtml(act.changedByName)}</div>` : ''}
                        ${act.reason ? `<div class="text-light small mb-1"><strong>${SES.i18n.t('candidate.activity.reason')}:</strong> ${SES.escapeHtml(act.reason)}</div>` : ''}
                        ${act.remarks ? `<div class="text-muted small">${SES.escapeHtml(act.remarks)}</div>` : ''}
                    </div>
                </div>
            </div>
        `;
    });

    html += '</div>';
    container.html(html);
}

// サーバーの遷移規則（CandidateServiceImpl: 隣接ステージのみ＋不採用・内定辞退は常時可）と
// 一致させ、遷移できない選択肢は選べないようにする（#454）。初期値は現在ステージ。
const CANDIDATE_STAGE_SEQUENCE = ['応募受付', '書類選考', '一次面談', '最終面談', '内定', '入社'];
function allowedCandidateStages(current) {
    if (!current) return CANDIDATE_STAGE_SEQUENCE.concat(['内定辞退', '不採用']);
    const allowed = new Set([current, '不採用', '内定辞退']);
    const idx = CANDIDATE_STAGE_SEQUENCE.indexOf(current);
    if (idx >= 0) {
        if (idx > 0) allowed.add(CANDIDATE_STAGE_SEQUENCE[idx - 1]);
        if (idx < CANDIDATE_STAGE_SEQUENCE.length - 1) allowed.add(CANDIDATE_STAGE_SEQUENCE[idx + 1]);
    }
    return Array.from(allowed);
}
function restrictStageOptions() {
    const select = document.getElementById('stage-newStage');
    if (!select) return;
    const allowed = allowedCandidateStages(candidateCurrentStage);
    Array.from(select.options).forEach(option => {
        option.disabled = !allowed.includes(option.value);
    });
    if (candidateCurrentStage && allowed.includes(candidateCurrentStage)) {
        select.value = candidateCurrentStage;
    }
}

function toggleReasonRequired() {
    const stage = $('#stage-newStage').val();
    const requiresReason = stage === '不採用' || stage === '内定辞退';
    $('#stage-reason-required').toggleClass('d-none', !requiresReason);
}

function saveStageChange(hiredWithoutConditionConfirmed) {
    const newStage = $('#stage-newStage').val();
    const reason = $('#stage-reason').val();
    const requiresReason = newStage === '不採用' || newStage === '内定辞退';

    if (requiresReason && !reason) {
        Toast.error(SES.i18n.t('error.candidate.reasonRequired'));
        return;
    }

    // 労働条件が無いまま「入社」にするときは注意を出す（止めない。#1257）。
    // 一覧の読み込み前は「無い」と決め付けない（#1333と同じ競合）。
    if (hiredWithoutConditionConfirmed !== true && newStage === '入社' && window.LaborConditionCard
            && LaborConditionCard.isLoaded()
            && !LaborConditionCard.hasConditions()) {
        // ブラウザ標準の窓ではなくアプリの確認の窓で出す（#1457）。
        Swal.fire({
            icon: 'warning',
            text: SES.i18n.t('laborCondition.hiredWithoutConditionWarning',
                '労働条件が無いまま入社にします。労働条件通知書の交付漏れに注意してください。'),
            showCancelButton: true,
            confirmButtonText: SES.i18n.t('common.ok', 'OK'),
            cancelButtonText: SES.i18n.t('common.cancel', 'キャンセル')
        }).then(result => { if (result.isConfirmed) saveStageChange(true); });
        return;
    }

    const data = {
        stage: newStage,
        reason: reason || null,
        remarks: $('#stage-remarks').val() || null,
        expectedVersion: candidateVersion
    };

    $.ajax({
        url: '/api/candidates/' + candidateId + '/activities',
        method: 'POST',
        contentType: 'application/json',
        data: JSON.stringify(data),
        success: function(res) {
            if (res.code === 200) {
                Toast.success(SES.i18n.t('success.candidate.stageChanged'));
                bootstrap.Modal.getOrCreateInstance(document.getElementById('stageModal')).hide();
                loadCandidateDetail();
                if (newStage === '不採用' || newStage === '内定辞退') {
                    SES.interview.confirmCancelFuture('CANDIDATE', candidateId);
                }
            } else {
                Toast.error(res.message || SES.i18n.t('error.saveFailed'));
            }
        },
        error: function(xhr) {
            const msg = (xhr.responseJSON && xhr.responseJSON.message) || SES.i18n.t('error.networkError');
            Toast.error(msg);
        }
    });
}

// ==========================================
// 入社→エンジニア変換連携
// ==========================================

function convertToEngineer() {
    Swal.fire({
        title: SES.i18n.t('candidate.convertToEngineer'),
        text: SES.i18n.t('candidate.convertToEngineer.confirm'),
        icon: 'question',
        showCancelButton: true,
        confirmButtonText: SES.i18n.t('common.confirm'),
        cancelButtonText: SES.i18n.t('common.cancel')
    }).then((result) => {
        if (!result.isConfirmed) return;

        $.ajax({
            url: '/api/candidates/' + candidateId + '/convert-to-engineer',
            method: 'POST',
            success: function(res) {
                if (res.code === 200 && res.data) {
                    const dto = res.data;
                    // 氏名・スキル概要（個人情報）をURLクエリに載せない（#223）。
                    // 遷移先が候補者IDから初期値を再取得する。
                    const params = new URLSearchParams({ prefillCandidateId: dto.candidateId });
                    window.location.href = '/engineer/list?' + params.toString();
                } else {
                    Toast.error(res.message || SES.i18n.t('error.saveFailed'));
                }
            },
            error: function(xhr) {
                const msg = (xhr.responseJSON && xhr.responseJSON.message) || SES.i18n.t('error.networkError');
                Toast.error(msg);
            }
        });
    });
}

function startResumeIngestion() {
    // スキルシート取込画面へ candidateId を渡して遷移する
    window.location.href = '/resume-ingestion?candidateId=' + candidateId;
}
