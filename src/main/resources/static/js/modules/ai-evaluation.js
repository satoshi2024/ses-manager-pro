$(document).ready(function() {
    loadDashboard();
});

const SAMPLE_YEN_FIELDS = {
    'project.unitPriceMin': true,
    'project.unitPriceMax': true,
    'engineer.expectedUnitPrice': true,
    'bp.unitPrice': true
};

// 内部コードは表示名で出し、コード自体は補助表示に回す（#937）。
// キーを字面で列挙し、未知コードはコードそのものへ倒す（キー名は出さない）。
const STATUS_LABEL_KEYS = {
    ACTIVE: 'ai.evaluation.status.ACTIVE',
    SHADOW: 'ai.evaluation.status.SHADOW',
    RETIRED: 'ai.evaluation.status.RETIRED'
};
const REASON_LABEL_KEYS = {
    TIMING: 'ai.evaluation.reason.TIMING',
    SKILL_MISMATCH: 'ai.evaluation.reason.SKILL_MISMATCH',
    PRICE_MISMATCH: 'ai.evaluation.reason.PRICE_MISMATCH',
    SKILL_MATCH: 'ai.evaluation.reason.SKILL_MATCH',
    OTHER: 'ai.evaluation.reason.OTHER',
    OTHER_REDACTED: 'ai.evaluation.reason.OTHER_REDACTED'
};
const SEGMENT_LABEL_KEYS = {
    skill: 'ai.evaluation.segment.skill',
    location: 'ai.evaluation.segment.location',
    price: 'ai.evaluation.segment.price'
};
// サンプル項目の表示順（AiPiiMasker.ALLOWED_SEND の全項目。未知項目は末尾）。
const SAMPLE_FIELD_ORDER = [
    'project.projectName', 'project.workLocation', 'project.remoteType',
    'project.startDate', 'project.endDate', 'project.requiredCount',
    'project.unitPriceMin', 'project.unitPriceMax',
    'projectSkill.skillName', 'projectSkill.isMust', 'projectSkill.skillId',
    'projectSkill.mustSkillNames', 'projectSkill.niceSkillNames',
    'proposal.proposedUnitPrice',
    'engineer.initialName', 'engineer.status', 'engineer.employmentType',
    'engineer.experienceYears', 'engineer.expectedUnitPrice', 'engineer.availableDate',
    'engineer.prefecture', 'engineer.nearestStation', 'engineer.railwayCompany',
    'engineer.japaneseLevel',
    'engineerSkill.skillName', 'engineerSkill.proficiency',
    'engineerSkill.experienceYears', 'engineerSkill.skillId',
    'career.techStack', 'career.role', 'career.clientIndustry', 'career.periodMonths',
    'bp.initialName', 'bp.bpCompany', 'bp.experienceYears', 'bp.unitPrice',
    'bp.availableFrom', 'bp.skillNames',
    'ruleScore.total', 'ruleScore.mustCoverage', 'ruleScore.priceScore',
    'ruleScore.dateScore', 'ruleScore.priceVerdict',
    'catalog.queryId', 'catalog.catalogVersion', 'summary.claimKeys'
];

function codeLabel(keys, code) {
    if (!code) {
        return '';
    }
    const key = keys[code];
    return key ? SES.i18n.t(key, code) : code;
}

// 表示名 + 補助の内部コード。未知コードはコードだけを出す。
function codeLabelHtml(keys, code) {
    const label = codeLabel(keys, code);
    if (!label || label === code) {
        return SES.escapeHtml(label);
    }
    return SES.escapeHtml(label)
        + ' <span class="text-muted small">(' + SES.escapeHtml(code) + ')</span>';
}

// セグメントは内部書式 skill:Java,SQL / location:東京 / price:700000 で来る。
function formatSegment(segment) {
    const raw = String(segment || '');
    const sep = raw.indexOf(':');
    if (sep < 0) {
        return SES.escapeHtml(raw);
    }
    const axis = raw.slice(0, sep);
    let value = raw.slice(sep + 1);
    if (axis === 'price') {
        const n = Number(value);
        if (!isNaN(n)) {
            value = '¥' + n.toLocaleString('ja-JP');
        }
    } else if (axis === 'skill') {
        value = value.split(',').map(function(v) { return v.trim(); })
            .filter(Boolean).join(', ');
    }
    return codeLabelHtml(SEGMENT_LABEL_KEYS, axis) + ': ' + SES.escapeHtml(value);
}

function loadDashboard() {
    $.ajax({
        url: '/api/ai/evaluations/dashboard',
        method: 'GET',
        success: function(res) {
            if (res.code !== 200 || !res.data) {
                Toast.error(res.message || SES.i18n.t('common.msg.networkError'));
                return;
            }
            renderDashboard(res.data);
        },
        error: function(err) {
            if (!err || !err.status) {
                Toast.error(SES.i18n.t('common.msg.networkError'));
            }
        }
    });
}

function renderDashboard(data) {
    const tbody = $('#aiEvalVersionTable tbody');
    tbody.empty();
    if (!data.costVisible) {
        $('.js-cost-col').hide();
    }
    (data.versions || []).forEach(function(row) {
        const runCount = Number(row.runCount || 0);
        const costCell = data.costVisible
            ? '<td class="text-end tabular-nums text-nowrap">' + formatCost(row.costJpy, runCount) + '</td>'
            : '';
        tbody.append(
            '<tr>'
            + '<td>' + SES.escapeHtml(formatUseCase(row.useCase) + ' / ' + (row.promptVersion || '')) + '</td>'
            + '<td class="text-nowrap">' + codeLabelHtml(STATUS_LABEL_KEYS, row.status || '') + '</td>'
            + '<td class="text-end tabular-nums text-nowrap">' + formatRate(row.adoptionRate, runCount) + '</td>'
            + '<td class="text-end tabular-nums text-nowrap">' + formatRate(row.interviewRate, runCount) + '</td>'
            + '<td class="text-end tabular-nums text-nowrap">' + formatRate(row.winRate, runCount) + '</td>'
            + '<td class="text-end tabular-nums text-nowrap">' + formatRate(row.precisionAt5, runCount) + '</td>'
            + '<td class="text-end tabular-nums text-nowrap">' + formatRate(row.precisionAt10, runCount) + '</td>'
            + '<td class="text-end tabular-nums text-nowrap">' + SES.escapeHtml(row.latencyP95 == null || runCount === 0 ? '—' : String(row.latencyP95)) + '</td>'
            + costCell
            + '</tr>'
        );
    });
    renderUsage(data);
    const reasons = $('#aiEvalReasons');
    reasons.empty();
    if (!data.reasonDistribution || data.reasonDistribution.length === 0) {
        reasons.text(SES.i18n.t('ai.evaluation.empty'));
    } else {
        data.reasonDistribution.forEach(function(r) {
            reasons.append('<div class="mb-1 d-flex justify-content-between gap-2"><span>'
                + codeLabelHtml(REASON_LABEL_KEYS, r.reasonCode || '')
                + '</span><span class="text-nowrap">' + SES.escapeHtml(String(r.count)) + '</span></div>');
        });
    }
    const segments = $('#aiEvalSegments');
    segments.empty();
    if (!data.segments || data.segments.length === 0) {
        segments.text(SES.i18n.t('ai.evaluation.empty'));
    } else {
        data.segments.forEach(function(s) {
            segments.append('<div class="mb-1 d-flex justify-content-between gap-2"><span class="text-break">'
                + formatSegment(s.segment)
                + '</span><span class="text-nowrap">' + SES.escapeHtml(String(s.count)) + '</span></div>');
        });
    }
    renderSamples(data.samples);
}

// 当月の用途ごとの利用量と費用の目安（#1280）。費用を見られる人だけに出す。
function renderUsage(data) {
    $('#aiUsageCard').toggleClass('d-none', !data.costVisible);
    if (!data.costVisible) return;
    const rows = data.usage || [];
    const tbody = $('#aiUsageTable tbody');
    tbody.empty();
    $('#aiUsagePriceMissing').toggleClass('d-none', !rows.some(row => row.costJpy == null));
    if (rows.length === 0) {
        tbody.append('<tr><td colspan="5" class="text-center text-muted">'
            + SES.escapeHtml(SES.i18n.t('ai.evaluation.empty')) + '</td></tr>');
        return;
    }
    const cell = value => '<td class="text-end tabular-nums text-nowrap">' + SES.escapeHtml(value) + '</td>';
    rows.forEach(function(row) {
        const unmeasured = Number(row.unmeasuredCount || 0);
        tbody.append('<tr><td>' + SES.escapeHtml(formatUseCase(row.useCase))
            + (unmeasured > 0 ? '<div class="small text-muted">'
                + SES.escapeHtml(SES.i18n.t('ai.evaluation.usage.unmeasured', [unmeasured])) + '</div>' : '')
            + '</td>'
            + cell(Number(row.requestCount).toLocaleString())
            + cell(Number(row.tokenInput).toLocaleString())
            + cell(Number(row.tokenOutput).toLocaleString())
            + cell(row.costJpy == null ? '—' : Number(row.costJpy).toLocaleString())
            + '</tr>');
    });
}

function renderSamples(list) {
    const samples = $('#aiEvalSamples');
    samples.empty();
    if (!list || list.length === 0) {
        samples.text(SES.i18n.t('ai.evaluation.empty'));
        return;
    }
    list.forEach(function(s) {
        const summary = s.summary || {};
        const keys = Object.keys(summary).sort(function(a, b) {
            const ia = SAMPLE_FIELD_ORDER.indexOf(a);
            const ib = SAMPLE_FIELD_ORDER.indexOf(b);
            return (ia < 0 ? SAMPLE_FIELD_ORDER.length : ia)
                - (ib < 0 ? SAMPLE_FIELD_ORDER.length : ib);
        });
        let rows = '';
        if (keys.length === 0) {
            rows = '<div class="text-muted small">' + SES.escapeHtml(SES.i18n.t('ai.evaluation.empty')) + '</div>';
        } else {
            keys.forEach(function(key) {
                rows += '<div class="d-flex justify-content-between align-items-start gap-2 py-1 border-bottom border-dark">'
                    + '<span class="text-muted small flex-shrink-0">' + SES.escapeHtml(sampleFieldLabel(key)) + '</span>'
                    + '<span class="small text-break text-end">' + SES.escapeHtml(formatSampleValue(key, summary[key])) + '</span>'
                    + '</div>';
            });
        }
        const useCase = s.useCase ? formatUseCase(s.useCase) : '';
        samples.append(
            '<div class="mb-3">'
            + (useCase ? '<div class="badge bg-secondary mb-2">' + SES.escapeHtml(useCase) + '</div>' : '')
            + rows
            + '</div>'
        );
    });
}

function formatUseCase(useCase) {
    if (!useCase) {
        return '';
    }
    return SES.i18n.t('ai.evaluation.useCase.' + useCase, useCase);
}

function formatRate(value, runCount) {
    if (runCount === 0 || value == null) {
        return '—';
    }
    return SES.escapeHtml(Number(value).toFixed(1) + '%');
}

function formatCost(value, runCount) {
    // 版ごとの実行記録は費用を測っていない（0のまま）。0円と誤解されないよう「—」にし、
    // 費用は用途ごとの表で見せる（#1280）。
    if (runCount === 0 || !Number(value)) {
        return '—';
    }
    return SES.escapeHtml(String(value));
}

function sampleFieldLabel(key) {
    return SES.i18n.t('ai.evaluation.field.' + key, key.split('.').pop());
}

function formatSampleValue(key, value) {
    if (value == null || value === '') {
        return '—';
    }
    if (typeof value === 'boolean') {
        return SES.i18n.t(value ? 'common.yes' : 'common.no');
    }
    if (key === 'ruleScore.mustCoverage') {
        const ratio = Number(value);
        if (!isNaN(ratio)) {
            return (ratio <= 1 ? Math.round(ratio * 100) : Math.round(ratio)) + '%';
        }
    }
    if (SAMPLE_YEN_FIELDS[key]) {
        const n = Number(value);
        if (!isNaN(n)) {
            return '¥' + n.toLocaleString('ja-JP');
        }
    }
    return String(value);
}
