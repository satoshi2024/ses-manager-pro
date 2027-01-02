package com.ses.service.impl;

import com.ses.common.exception.BusinessException;
import com.ses.entity.ApprovalRequest;
import com.ses.entity.Engineer;
import com.ses.entity.EngineerCareer;
import com.ses.entity.EngineerChangeRequest;
import com.ses.entity.EngineerSkill;
import com.ses.entity.SysUser;
import com.ses.mapper.EngineerCareerMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.EngineerSkillMapper;
import com.ses.mapper.EngineerChangeRequestMapper;
import com.ses.service.EngineerService;
import com.ses.service.EngineerSkillService;
import com.ses.service.NotificationService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.approval.ApprovalSnapshot;
import com.ses.service.approval.ApprovalTargetAdapter;
import com.ses.service.changerequest.EngineerChangeRequestService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 変更申請を既存approval engineへ接続するadapter（T089 / design §6.3）。
 * requestType=profile.change / skill.change / career.change、targetType=CHANGE_REQUEST。
 * 最終承認時だけ反映transactionを実行する。承認前はEngineer masterを一切変更しない（R5）。
 * targetVersionには申請対象項目だけのmaster fingerprint（対象項目が外部更新されると不一致になる）を
 * 使用し、競合時はengineがconflictへ遷移して再申請を要求する（自動マージしない）。
 * 対象外項目の更新（別種別の申請の反映で進む要員行のupdated_at等）では不一致にしないため、
 * 同じ要員の非重複な同時申請（スキルと職務経歴等）は両方とも反映できる（#1152追加コメント）。
 * 反映は1回だけ（状態CAS+version CAS。既に反映済ならno-opでなくエラー）。
 */
@Component
@RequiredArgsConstructor
public class EngineerChangeRequestApprovalAdapter implements ApprovalTargetAdapter {

    public static final String TYPE_PROFILE = EngineerChangeRequestService.TYPE_PROFILE;
    public static final String TYPE_SKILL = EngineerChangeRequestService.TYPE_SKILL;
    public static final String TYPE_CAREER = EngineerChangeRequestService.TYPE_CAREER;

    private static final Set<String> PROFILE_ALLOWED = Set.of(
            "fullName", "fullNameKana", "initialName", "gender", "birthDate", "nationality",
            "nearestStation", "prefecture", "railwayCompany", "expectedUnitPrice",
            "availableDate", "experienceYears", "japaneseLevel", "resumeSummary",
            "email", "phone");

    private final EngineerChangeRequestMapper changeRequestMapper;
    private final EngineerMapper engineerMapper;
    private final EngineerSkillMapper engineerSkillMapper;
    private final EngineerCareerMapper engineerCareerMapper;
    private final EngineerService engineerService;
    private final EngineerSkillService engineerSkillService;
    private final com.ses.service.EngineerAccountLinkService engineerAccountLinkService;
    private final NotificationService notificationService;
    private final com.ses.mapper.SysUserMapper sysUserMapper;
    private final com.fasterxml.jackson.databind.ObjectMapper objectMapper;
    private final java.time.Clock clock;
    /** スキル名の解決（#736）。手動構築テスト互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.SkillTagMapper skillTagMapper;

    @Override
    public String requestType() {
        return TYPE_PROFILE;
    }

    @Override
    public Set<String> supportedRequestTypes() {
        return Set.of(TYPE_PROFILE, TYPE_SKILL, TYPE_CAREER);
    }

    @Override
    public ApprovalSnapshot snapshot(Long targetId, Map<String, Object> command) {
        EngineerChangeRequest request = require(targetId);
        if (!EngineerChangeRequestService.STATUS_DRAFT.equals(request.getStatus())
                && !EngineerChangeRequestService.STATUS_APPLIED.equals(request.getStatus())) {
            throw BusinessException.of(400, "error.changeRequest.invalidTransition",
                    request.getStatus(), EngineerChangeRequestService.STATUS_APPLIED);
        }
        Map<String, Object> payload = readJson(request.getPayloadJson());
        Map<String, Object> diff = readJson(request.getDiffJson());
        Engineer engineer = engineerOf(request);
        if (TYPE_SKILL.equals(request.getRequestType())) {
            // #736: 修正前に作られた下書きの差分（skillId入りの生JSON・変更前なし）も、
            // 申請時点の現在スキルとスキル名で組み直して承認者へ出す。
            diff = new LinkedHashMap<>(diff);
            diff.put("skills", com.ses.service.changerequest.SkillChangeDiff.diffItem(
                    currentSkillsText(request.getEngineerId()), payloadSkillsText(payload)));
        }
        return new ApprovalSnapshot(fingerprint(request, engineer), null,
                engineer == null ? null : engineer.getOrganizationId(), payload, diff);
    }

    @Override
    public long currentVersion(Long targetId) {
        EngineerChangeRequest request = require(targetId);
        return fingerprint(request, engineerOf(request));
    }

    @Override
    public void validateBeforeRequest(ApprovalSnapshot snapshot) {
        if (snapshot == null || snapshot.targetVersion() == null) {
            throw BusinessException.of(409, "error.attendance.concurrent");
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void applyApproved(ApprovalRequest request) {
        if (request == null || request.getTargetId() == null || request.getTargetVersion() == null) {
            throw BusinessException.of(409, "error.attendance.concurrent");
        }
        EngineerChangeRequest change = require(request.getTargetId());
        if (TYPE_CAREER.equals(change.getRequestType())) {
            // #1692: 競合確認と全件差し替えの間にHRの経歴保存が割り込まないよう、
            // 確認の前に要員行をロックする（HR側の経歴保存も同じ行を取る）。
            if (change.getEngineerId() == null
                    || engineerMapper.selectByIdForUpdate(change.getEngineerId()) == null) {
                throw BusinessException.of(404, "error.engineer.notFound");
            }
        }
        requireVersion(request, change);

        // 反映は承認済み（申請中）からのみ。既に反映済/取下げはfail-closed。
        if (!EngineerChangeRequestService.STATUS_APPLIED.equals(change.getStatus())) {
            throw BusinessException.of(400, "error.changeRequest.invalidTransition",
                    change.getStatus(), EngineerChangeRequestService.STATUS_REFLECTED);
        }

        // master更新（承認前は一切変更しない R5）。承認済→反映は1回だけのtransaction。
        switch (change.getRequestType()) {
            case TYPE_PROFILE -> applyProfile(change);
            case TYPE_SKILL -> applySkills(change);
            case TYPE_CAREER -> applyCareers(change);
            default -> throw BusinessException.of(400, "error.changeRequest.invalidType");
        }

        // 反映済へ状態CAS（version CASで二重反映を防ぐ。design §6.3「反映済 終端」）。
        int version = value(change.getVersion());
        int updated = changeRequestMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<EngineerChangeRequest>()
                .eq("id", change.getId())
                .eq("status", EngineerChangeRequestService.STATUS_APPLIED)
                .eq("version", version)
                .set("status", EngineerChangeRequestService.STATUS_REFLECTED)
                .set("applied_at", java.time.LocalDateTime.now(clock))
                .set("version", version + 1)
                .set("updated_at", java.time.LocalDateTime.now(clock)));
        if (updated != 1) {
            throw BusinessException.of(409, "error.attendance.concurrent");
        }

        notifyApplied(change);
    }

    /** 本人へ反映通知（approval engineのAPPROVAL_*はmenuKey=approvalで要員不可視のため別途発行）。 */
    private String currentSkillsText(Long engineerId) {
        if (engineerId == null) {
            return "";
        }
        List<EngineerSkill> rows = engineerSkillMapper.selectList(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<EngineerSkill>()
                        .eq(EngineerSkill::getEngineerId, engineerId)
                        .orderByAsc(EngineerSkill::getSkillId));
        if (rows == null) {
            rows = List.of();
        }
        Map<Long, String> names = skillNamesOf(rows.stream().map(EngineerSkill::getSkillId).toList());
        return com.ses.service.changerequest.SkillChangeDiff.join(rows.stream()
                .map(skill -> com.ses.service.changerequest.SkillChangeDiff.formatOne(
                        names.getOrDefault(skill.getSkillId(), "スキルID " + skill.getSkillId()),
                        skill.getProficiency(), skill.getExperienceYears()))
                .toList());
    }

    private String payloadSkillsText(Map<String, Object> payload) {
        if (!(payload.get("skills") instanceof List<?> list)) {
            return "";
        }
        List<Long> ids = list.stream()
                .filter(item -> item instanceof Map<?, ?>)
                .map(item -> parseSkillId(((Map<?, ?>) item).get("skillId")))
                .filter(Objects::nonNull)
                .toList();
        Map<Long, String> names = skillNamesOf(ids);
        List<String> rows = new java.util.ArrayList<>();
        for (Object item : list) {
            if (item instanceof Map<?, ?> m) {
                Long skillId = parseSkillId(m.get("skillId"));
                rows.add(com.ses.service.changerequest.SkillChangeDiff.formatOne(
                        skillId == null ? null : names.getOrDefault(skillId, "スキルID " + skillId),
                        m.get("proficiency"), m.get("experienceYears")));
            }
        }
        return com.ses.service.changerequest.SkillChangeDiff.join(rows);
    }

    private Map<Long, String> skillNamesOf(List<Long> skillIds) {
        List<Long> ids = skillIds.stream().filter(Objects::nonNull).distinct().toList();
        if (skillTagMapper == null || ids.isEmpty()) {
            return Map.of();
        }
        List<com.ses.entity.SkillTag> tags = skillTagMapper.selectBatchIds(ids);
        return (tags == null ? List.<com.ses.entity.SkillTag>of() : tags).stream()
                .collect(Collectors.toMap(com.ses.entity.SkillTag::getId,
                        com.ses.entity.SkillTag::getSkillName, (a, b) -> a));
    }

    private Long parseSkillId(Object value) {
        try {
            return value == null ? null : Long.valueOf(String.valueOf(value));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private void notifyApplied(EngineerChangeRequest change) {
        Long sysUserId = linkedUserId(change.getEngineerId());
        if (sysUserId == null) {
            return;
        }
        // 対象の名前はコードで保存し、読む人の言語で表示する（NotificationMessageText。#1880）。
        String target = switch (change.getRequestType()) {
            case TYPE_SKILL -> "skill";
            case TYPE_CAREER -> "career";
            default -> "profile";
        };
        String message = "[\"notification.msg.CHANGE_REQUEST_APPLIED\", \"" + target + "\"]";
        notificationService.publishToUser(sysUserId, "CHANGE_REQUEST_APPLIED", "変更申請が反映されました",
                message, com.ses.common.constant.NotificationLinks.MY_PROFILE, "change-request-applied:" + change.getId(), "myProfile");
    }

    private void applyProfile(EngineerChangeRequest change) {
        Engineer engineer = engineerOf(change);
        Map<String, Object> payload = readJson(change.getPayloadJson());
        for (Map.Entry<String, Object> e : payload.entrySet()) {
            if (!PROFILE_ALLOWED.contains(e.getKey())) {
                continue; // validatePayloadで拒否済み。防御的にスキップ（fail-safe）。
            }
            if ("email".equals(e.getKey())) {
                String email = str(e.getValue());
                if (email != null && !email.isBlank()) {
                    Long userId = linkedUserId(change.getEngineerId());
                    if (userId != null) {
                        updateLinkedUserEmail(userId, email);
                    }
                }
            } else {
                applyField(engineer, e.getKey(), e.getValue());
            }
        }
        engineerService.updateWithStatusGuard(engineer);
    }

    /**
     * NF01 F-7（計画 §4.1、§11）: 連携ユーザー行（lock rank 3）をX lockしてから email 列と版だけを更新する。
     *
     * <p>非lockで読んだ全列を {@code updateById} で書き戻すと、読取と書込みの間に管理者が確定した無効化・role変更を
     * 古い値で黙って元に戻す。版も進めるのは、管理者の編集画面が承認前の版で保存して email を戻さないため
     * （#1696）。emailは認可列ではないためactor epochは
     * 進めない。承認確定の申請行（rank 2）の後、要員行（rank 7、{@code updateWithStatusGuard}）の前に取る。</p>
     */
    private void updateLinkedUserEmail(Long userId, String email) {
        SysUser locked = sysUserMapper.selectByIdForUpdate(userId);
        if (locked == null) {
            return; // 従来どおり、連携ユーザーが無ければ（削除済みを含む）email反映を行わない。
        }
        int updated = sysUserMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<SysUser>()
                .eq("id", userId)
                .set("email", email)
                .setSql("version = version + 1"));
        if (updated != 1) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
    }

    private void applyField(Engineer engineer, String field, Object value) {
        try {
            String setter = "set" + Character.toUpperCase(field.charAt(0)) + field.substring(1);
            for (java.lang.reflect.Method m : Engineer.class.getMethods()) {
                if (m.getName().equals(setter) && m.getParameterCount() == 1) {
                    Object converted = convert(m.getParameterTypes()[0], value);
                    m.invoke(engineer, converted);
                    return;
                }
            }
        } catch (Exception ignored) {
            // 未対応fieldは無視（validatePayloadで拒否済み）
        }
    }

    private Object convert(Class<?> type, Object value) {
        if (value == null) {
            return null;
        }
        if (type == String.class) {
            return String.valueOf(value);
        }
        if (type == java.math.BigDecimal.class) {
            return new java.math.BigDecimal(String.valueOf(value));
        }
        if (type == Integer.class || type == int.class) {
            return ((Number) value).intValue();
        }
        if (type == java.time.LocalDate.class) {
            return java.time.LocalDate.parse(String.valueOf(value));
        }
        return value;
    }

    private void applySkills(EngineerChangeRequest change) {
        Map<String, Object> payload = readJson(change.getPayloadJson());
        Object raw = payload.get("skills");
        if (!(raw instanceof List<?> list)) {
            throw BusinessException.of(400, "error.changeRequest.skillsRequired");
        }
        List<EngineerSkill> skills = list.stream().map(item -> {
            @SuppressWarnings("unchecked") Map<String, Object> m = (Map<String, Object>) item;
            EngineerSkill skill = new EngineerSkill();
            skill.setEngineerId(change.getEngineerId());
            skill.setSkillId(Long.valueOf(String.valueOf(m.get("skillId"))));
            skill.setProficiency(m.get("proficiency") == null ? null : String.valueOf(m.get("proficiency")));
            skill.setExperienceYears(m.get("experienceYears") == null ? null
                    : Integer.valueOf(String.valueOf(m.get("experienceYears"))));
            return skill;
        }).toList();
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        Engineer current = engineerMapper.selectByIdForTenant(change.getEngineerId(), tenantId);
        if (current == null || current.getVersion() == null) {
            throw BusinessException.of(404, "error.engineer.notFound");
        }
        com.ses.dto.skill.SkillReplaceRequest request = new com.ses.dto.skill.SkillReplaceRequest();
        request.setExpectedVersion(current.getVersion());
        request.setReason("承認済み変更申請を反映");
        request.setSkills(skills.stream().map(skill -> {
            com.ses.dto.skill.SkillReplaceRequest.SkillItem item =
                    new com.ses.dto.skill.SkillReplaceRequest.SkillItem();
            item.setSkillId(skill.getSkillId());
            item.setProficiency(skill.getProficiency());
            item.setExperienceYears(skill.getExperienceYears());
            return item;
        }).toList());
        engineerSkillService.replaceSkills(change.getEngineerId(), request);
    }

    private void applyCareers(EngineerChangeRequest change) {
        Map<String, Object> payload = readJson(change.getPayloadJson());
        Object raw = payload.get("careers");
        if (!(raw instanceof List<?> list)) {
            throw BusinessException.of(400, "error.changeRequest.careersRequired");
        }
        // #1692: 4項目（担当工程・OS・DB・フレームワーク）が無い旧形式の申請では、
        // 対応する現在の経歴の値を引き継いで消さない。対応付けは
        // (periodFrom, periodTo, projectName) の完全一致だけを使う。並び順では
        // 対応付けない: 並びが変わると別の案件のOSやDBが入ってしまうため、
        // 一意に決まらない時は引き継がず、4項目を含めた再申請を求めて止める
        // （PR #1702 review 低1）。新しい画面は4項目を必ず送るため、影響するのは
        // 項目を省いた旧形式・API直接呼び出しだけである。
        List<EngineerCareer> existing = engineerCareerMapper.selectList(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<EngineerCareer>()
                        .eq(EngineerCareer::getEngineerId, change.getEngineerId())
                        .orderByDesc(EngineerCareer::getPeriodFrom)
                        .orderByAsc(EngineerCareer::getId));
        if (existing == null) {
            existing = List.of();
        }
        List<Map<String, Object>> items = new java.util.ArrayList<>();
        List<EngineerCareer> careers = new java.util.ArrayList<>();
        for (Object item : list) {
            @SuppressWarnings("unchecked") Map<String, Object> m = (Map<String, Object>) item;
            items.add(m);
            EngineerCareer career = new EngineerCareer();
            career.setEngineerId(change.getEngineerId());
            career.setPeriodFrom(asDate(m.get("periodFrom")));
            career.setPeriodTo(asDate(m.get("periodTo")));
            career.setProjectName(str(m.get("projectName")));
            career.setClientIndustry(str(m.get("clientIndustry")));
            career.setRole(str(m.get("role")));
            career.setDescription(str(m.get("description")));
            career.setTechStack(str(m.get("techStack")));
            career.setTeamSize(m.get("teamSize") == null ? null : Integer.valueOf(String.valueOf(m.get("teamSize"))));
            careers.add(career);
        }
        // 完全一致の候補を先に全件割り当てる（4項目が揃った行も対応先を消費する。
        // そうしないと、対応済みの行を「改名された行かもしれない」と誤って数える）。
        List<List<EngineerCareer>> exactCandidates = new java.util.ArrayList<>();
        List<EngineerCareer> assigned = new java.util.ArrayList<>();
        java.util.Set<Long> matchedIds = new java.util.HashSet<>();
        for (EngineerCareer career : careers) {
            List<EngineerCareer> candidates = existing.stream()
                    .filter(candidate -> Objects.equals(candidate.getPeriodFrom(), career.getPeriodFrom())
                            && Objects.equals(candidate.getPeriodTo(), career.getPeriodTo())
                            && Objects.equals(candidate.getProjectName(), career.getProjectName()))
                    .toList();
            exactCandidates.add(candidates);
            EngineerCareer match = candidates.stream()
                    .filter(candidate -> !matchedIds.contains(candidate.getId()))
                    .findFirst().orElse(null);
            if (match != null) {
                matchedIds.add(match.getId());
            }
            assigned.add(match);
        }
        // 完全一致で対応付かなかった現在の行。旧形式の行が改名・期間変更された
        // ものかもしれないため、ここに引き継ぐべき値が残っていれば一意に決まらない。
        List<EngineerCareer> unmatchedExisting = existing.stream()
                .filter(candidate -> !matchedIds.contains(candidate.getId()))
                .toList();
        for (int i = 0; i < careers.size(); i++) {
            Map<String, Object> m = items.get(i);
            EngineerCareer career = careers.get(i);
            List<String> missing = List.of("phases", "os", "db", "framework").stream()
                    .filter(field -> !m.containsKey(field))
                    .toList();
            EngineerCareer inherit = assigned.get(i);
            if (!missing.isEmpty()) {
                if (inherit != null) {
                    // 同じキー（期間・案件名）の現在の行が複数あり、引き継ぐ値が
                    // 食い違う場合は、どちらが対応先か一意に決まらない。
                    long distinctValues = exactCandidates.get(i).stream()
                            .map(candidate -> inheritValues(candidate, missing))
                            .distinct().count();
                    if (distinctValues > 1) {
                        throw ambiguousCareerInherit();
                    }
                } else if (hasInheritableValue(exactCandidates.get(i), missing)
                        || hasInheritableValue(unmatchedExisting, missing)) {
                    // 完全一致が無い（案件名・期間が変わった、または重複申請で
                    // 対応先が尽きた）のに、引き継ぐべき現在値が残っている。
                    // 並び順で別案件の値を入れるより、止めて再申請を求める。
                    // 対応先が無く、残っている現在値も空なら新規経歴として通す。
                    throw ambiguousCareerInherit();
                }
            }
            // キーがある項目は申請値（空文字は明示クリア）、無い項目だけ現在値を引き継ぐ。
            if (m.containsKey("phases")) {
                String normalized = com.ses.dto.skillsheet.CareerPhases.normalize(str(m.get("phases")));
                career.setPhases(normalized != null ? normalized : "");
            } else if (inherit != null) {
                career.setPhases(inherit.getPhases());
            }
            career.setOs(m.containsKey("os") ? blankToNull(str(m.get("os")))
                    : inherit == null ? null : inherit.getOs());
            career.setDb(m.containsKey("db") ? blankToNull(str(m.get("db")))
                    : inherit == null ? null : inherit.getDb());
            career.setFramework(m.containsKey("framework") ? blankToNull(str(m.get("framework")))
                    : inherit == null ? null : inherit.getFramework());
        }
        engineerCareerMapper.delete(new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<EngineerCareer>()
                .eq(EngineerCareer::getEngineerId, change.getEngineerId()));
        for (EngineerCareer career : careers) {
            engineerCareerMapper.insert(career);
        }
    }

    /** 旧形式の経歴申請で引き継ぎ先が一意に決まらない時の停止理由（再申請を案内する）。 */
    private BusinessException ambiguousCareerInherit() {
        return BusinessException.of(400, "error.changeRequest.careerInheritAmbiguous");
    }

    /** 引き継ぎ対象項目の現在値（空白は未設定として同じに扱う）。 */
    private List<String> inheritValues(EngineerCareer candidate, List<String> missing) {
        return missing.stream().map(field -> switch (field) {
            case "phases" -> blankToNull(candidate.getPhases());
            case "os" -> blankToNull(candidate.getOs());
            case "db" -> blankToNull(candidate.getDb());
            default -> blankToNull(candidate.getFramework());
        }).toList();
    }

    private boolean hasInheritableValue(List<EngineerCareer> candidates, List<String> missing) {
        return candidates.stream()
                .anyMatch(candidate -> inheritValues(candidate, missing).stream()
                        .anyMatch(Objects::nonNull));
    }

    private String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private String str(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private java.time.LocalDate asDate(Object value) {
        return value == null ? null : java.time.LocalDate.parse(String.valueOf(value));
    }

    private Long linkedUserId(Long engineerId) {
        com.ses.entity.EngineerAccountLink link = engineerAccountLinkService.findByEngineerId(engineerId);
        return link == null ? null : link.getSysUserId();
    }

    /**
     * 承認対象masterのfingerprint。申請対象項目だけを含める: profileはpayloadに含まれる項目、
     * skill/careerは一覧全体（全件置換のため一覧のどの変更も重複になる）。対象項目が外部
     * （HR等）から同時更新されると値が変わるため、approval engineのtargetVersion照合で
     * 「master側の同時更新」を検出する（design §6.3「承認済→反映済: 状態CAS＋対象entityの
     * version再検証」）。
     *
     * <p>要員行のupdated_atは含めない。スキル反映（version bump）やプロフィール反映でも進むため、
     * 含めると同じ要員の非重複な同時申請が片方の承認後にもう片方まで必ずconflictになる
     * （#1152追加コメント）。代わりに、どの申請の反映でも変わらない所属・状態
     * （status/resignedAt/organizationId/legalEntityId）だけを共通部に残し、退社・所属変更等の
     * 本当の対象変更は従来どおりconflictでfail-closedにする。</p>
     */
    private static String lenPrefixed(String value) {
        return value == null ? "-1:" : value.length() + ":" + value;
    }

    private long fingerprint(EngineerChangeRequest change, Engineer engineer) {
        if (engineer == null) {
            return 0L;
        }
        StringBuilder sb = new StringBuilder();
        sb.append(engineer.getId()).append('|').append(change.getRequestType())
                .append('|').append(engineer.getStatus())
                .append('|').append(engineer.getResignedAt())
                .append('|').append(engineer.getOrganizationId())
                .append('|').append(engineer.getLegalEntityId());
        switch (change.getRequestType()) {
            case TYPE_PROFILE -> {
                // payloadの項目だけが申請対象。payloadが読めない/対象項目が無い場合は
                // 全項目に広げてfail-closedにする（従来の判定より緩めない）。
                Set<String> targetFields = readJson(change.getPayloadJson()).keySet().stream()
                        .filter(PROFILE_ALLOWED::contains)
                        .collect(Collectors.toSet());
                if (targetFields.isEmpty()) {
                    targetFields = PROFILE_ALLOWED;
                }
                Long linkedUserId = targetFields.contains("email") ? linkedUserId(engineer.getId()) : null;
                SysUser linkedUser = linkedUserId == null ? null : sysUserMapper.selectById(linkedUserId);
                for (String field : targetFields.stream().sorted().toList()) {
                    if ("email".equals(field)) {
                        String emailVal = (linkedUser == null || linkedUser.getEmail() == null) ? "" : linkedUser.getEmail();
                        sb.append('|').append(field).append('=').append(linkedUserId).append(':')
                                .append(emailVal.length()).append(':').append(emailVal);
                    } else {
                        sb.append('|').append(field).append('=').append(fieldValue(engineer, field));
                    }
                }
            }
            case TYPE_SKILL -> {
                List<EngineerSkill> rows = engineerSkillMapper.selectList(
                        new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<EngineerSkill>()
                                .eq(EngineerSkill::getEngineerId, engineer.getId())
                                .orderByAsc(EngineerSkill::getSkillId));
                for (EngineerSkill s : rows) {
                    sb.append("|s").append(s.getSkillId()).append(':')
                            .append(s.getProficiency() == null ? "" : s.getProficiency()).append(':')
                            .append(s.getExperienceYears());
                }
            }
            case TYPE_CAREER -> {
                List<EngineerCareer> rows = engineerCareerMapper.selectList(
                        new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<EngineerCareer>()
                                .eq(EngineerCareer::getEngineerId, engineer.getId())
                                .orderByAsc(EngineerCareer::getId));
                for (EngineerCareer c : rows) {
                    // 行idは含めない。職務経歴の反映は全件delete+insertのため、同内容の
                    // 再登録でもidが変わり、内容が同じなのにconflictになってしまう。
                    // 文字列項目は長さ前置で境界を固定する（区切り文字を含む値で
                    // 別内容が同一fingerprintにならないように）。
                    sb.append("|c:")
                            .append(c.getPeriodFrom()).append(':')
                            .append(c.getPeriodTo()).append(':')
                            .append(lenPrefixed(c.getProjectName())).append(':')
                            .append(lenPrefixed(c.getClientIndustry())).append(':')
                            .append(lenPrefixed(c.getRole())).append(':')
                            .append(lenPrefixed(c.getDescription())).append(':')
                            .append(lenPrefixed(c.getTechStack())).append(':')
                            .append(c.getTeamSize() == null ? "" : c.getTeamSize()).append(':')
                            // #1692: 担当工程・OS・DB・フレームワークの変更も競合として検知する。
                            // この変更前に申請済みの承認待ちはfingerprintが変わり競合（再申請）になる。
                            .append(lenPrefixed(c.getPhases())).append(':')
                            .append(lenPrefixed(c.getOs())).append(':')
                            .append(lenPrefixed(c.getDb())).append(':')
                            .append(lenPrefixed(c.getFramework()));
                }
            }
            // 未知の種別は反映自体が拒否される。判定を緩めないよう従来どおりupdated_atで見る。
            default -> sb.append('|').append(engineer.getUpdatedAt());
        }
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(sb.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            // SHA-256先頭8byteをlongへ（32bitハッシュの衝突回避のため）。
            long result = 0L;
            for (int i = 0; i < 8; i++) {
                result = (result << 8) | (digest[i] & 0xFFL);
            }
            return result;
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256が利用できません", e);
        }
    }

    private Object fieldValue(Engineer engineer, String field) {
        try {
            var method = Engineer.class.getMethod("get" + Character.toUpperCase(field.charAt(0)) + field.substring(1));
            return method.invoke(engineer);
        } catch (Exception e) {
            return null;
        }
    }

    private EngineerChangeRequest require(Long targetId) {
        EngineerChangeRequest change = targetId == null ? null : changeRequestMapper.selectById(targetId);
        if (change == null) {
            throw BusinessException.of(404, "error.changeRequest.notFound");
        }
        return change;
    }

    private void requireVersion(ApprovalRequest request, EngineerChangeRequest change) {
        long current = fingerprint(change, engineerOf(change));
        if (!Objects.equals(request.getTargetVersion(), current)) {
            throw BusinessException.of(409, "error.attendance.concurrent");
        }
    }

    private Engineer engineerOf(EngineerChangeRequest change) {
        return change.getEngineerId() == null ? null : engineerMapper.selectById(change.getEngineerId());
    }

    private int value(Integer version) {
        return version == null ? 0 : version;
    }

    private Map<String, Object> readJson(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(json, new com.fasterxml.jackson.core.type.TypeReference<>() {
            });
        } catch (Exception e) {
            throw BusinessException.of(400, "error.changeRequest.payloadRequired");
        }
    }
}
