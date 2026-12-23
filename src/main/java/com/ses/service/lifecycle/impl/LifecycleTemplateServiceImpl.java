package com.ses.service.lifecycle.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.ses.common.exception.BusinessException;
import com.ses.config.feature.Feature;
import com.ses.config.feature.FeatureSwitches;
import com.ses.dto.lifecycle.LifecycleTemplateDto;
import com.ses.dto.lifecycle.LifecycleTemplateTaskDto;
import com.ses.entity.LifecycleTemplate;
import com.ses.entity.LifecycleTemplateTask;
import com.ses.entity.LifecycleTemplateTaskDep;
import com.ses.entity.SysUser;
import com.ses.mapper.LifecycleTemplateMapper;
import com.ses.mapper.LifecycleTemplateTaskDepMapper;
import com.ses.mapper.LifecycleTemplateTaskMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.lifecycle.LifecycleDagValidator;
import com.ses.service.lifecycle.LifecycleTemplateService;
import com.ses.service.lifecycle.LifecycleType;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.*;
import java.util.stream.Collectors;

/**
 * ライフサイクルテンプレート管理サービス実装
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LifecycleTemplateServiceImpl extends ServiceImpl<LifecycleTemplateMapper, LifecycleTemplate>
        implements LifecycleTemplateService {

    /** 子スイッチ {@code nf01-dual-confirmation} がONの間だけ新規作成・改定・有効化を受け付ける証跡種別。 */
    private static final String DUAL_CONFIRMATION = "DUAL_CONFIRMATION";

    /**
     * 証跡種別の許可値一覧（W3-21b review P2-1）。DDLの列注釈（NONE, SELF_DECLARATION, DUAL_CONFIRMATION,
     * DOCUMENT_LINK, SYSTEM_CHECK）、開発seed（NONE・SYSTEM_CHECK）、テンプレート画面の選択肢（NONE・COMMENT・
     * DOCUMENT_LINK、ONならDUAL_CONFIRMATION）で実際に使っている値の和集合。NF01 二者確認の公開前の手動確認
     * （{@code LifecycleTemplateTaskMapper.EVIDENCE_TYPE_OUTSIDE_ALLOWED}）も同じ一覧で検査する。
     */
    public static final Set<String> EVIDENCE_TYPES = Set.of("NONE", "COMMENT", "SELF_DECLARATION", "DOCUMENT_LINK",
            "SYSTEM_CHECK", DUAL_CONFIRMATION);

    /**
     * 担当ルールの許可値一覧（#343）。DDLの列注釈・{@code LifecycleAssigneeResolver} の解決分岐・
     * テンプレート画面の選択肢で使う値。未知の値を保存すると起票時に起票者へ黙って割り当てられるため、
     * 保存の時点で400にする。
     */
    public static final Set<String> ASSIGNEE_RULES = Set.of("APPLICANT", "ROLE", "SPECIFIC_USER",
            "ORGANIZATION_MANAGER", "PRIMARY_SALES", "ENGINEER_SELF");

    /**
     * 対象雇用形態の許可値一覧（#352）。要員の雇用形態（正社員・契約社員・BP）と完全一致で絞り込むため、
     * 一覧外の値を保存するとそのタスクがどの要員にも展開されなくなる。保存の時点で400にする。
     * 並び順は保存時の正規化（カンマ区切り）にも使う。
     */
    public static final List<String> TARGET_EMPLOYMENT_TYPES = List.of("正社員", "契約社員", "BP");

    /**
     * 退社テンプレートに必須のタスクコード（#1072）。退社ゲート（ResignationGateChecker）は
     * この2件が案件に無いと必ず止まるため、有効な退社テンプレートの保存時点で必須にする。
     * RESIGN_EXPENSE_SETTLE は未精算経費の免除経路に使う推奨コードで、必須にはしない
     * （経費を支払・取消すれば無くても進めるため）。画面では3件とも最初から入れる。
     */
    public static final List<String> RESIGNATION_REQUIRED_TASK_CODES =
            List.of("RESIGN_ASSET_RETURN", "RESIGN_DOC_RETENTION");

    /** 期限（相対日数）の妥当な範囲。負は基準日前（#342）。範囲外は起票時の期日が大きくずれるため400にする。 */
    static final int RELATIVE_DUE_DAYS_MIN = -365;
    static final int RELATIVE_DUE_DAYS_MAX = 365;
    /** 説明（テンプレート・タスク）の上限文字数。TEXT列でも際限ない長文を保存しない。 */
    static final int DESCRIPTION_MAX_LENGTH = 2000;

    private final LifecycleTemplateMapper templateMapper;
    private final LifecycleTemplateTaskMapper templateTaskMapper;
    private final LifecycleTemplateTaskDepMapper templateTaskDepMapper;
    private final LifecycleDagValidator dagValidator;
    private final SysUserMapper sysUserMapper;
    /** 二者確認の子スイッチの判定に使う。取得できなければOFFとして扱う（fail-closed）。 */
    private final ObjectProvider<FeatureSwitches> featureSwitches;

    @Override
    public LifecycleTemplate findActiveByTypeAndDate(String templateType, LocalDate asOf) {
        if (templateType == null || asOf == null) {
            return null;
        }
        return templateMapper.findActiveByTypeAndDate(templateType, asOf);
    }

    @Override
    public LifecycleTemplateDto getTemplateDetail(Long id) {
        LifecycleTemplate template = templateMapper.selectById(id);
        if (template == null) {
            throw BusinessException.of(404, "error.lifecycle.templateNotFound", "テンプレートが見つかりません");
        }

        List<LifecycleTemplateTask> tasks = templateTaskMapper.selectByTemplateId(id);
        List<LifecycleTemplateTaskDep> deps = templateTaskDepMapper.selectByTemplateId(id);

        Map<String, List<String>> depMap = new HashMap<>();
        for (LifecycleTemplateTaskDep dep : deps) {
            depMap.computeIfAbsent(dep.getSuccessorTaskCode(), k -> new ArrayList<>()).add(dep.getPredecessorTaskCode());
        }

        List<LifecycleTemplateTaskDto> taskDtos = tasks.stream().map(t -> LifecycleTemplateTaskDto.builder()
                .id(t.getId())
                .templateId(t.getTemplateId())
                .taskCode(t.getTaskCode())
                .taskName(t.getTaskName())
                .description(t.getDescription())
                .relativeDueDays(t.getRelativeDueDays())
                .assigneeRule(t.getAssigneeRule())
                .assigneeRuleValue(t.getAssigneeRuleValue())
                .isMandatory(t.getIsMandatory())
                .isBlocking(t.getIsBlocking())
                .evidenceType(t.getEvidenceType())
                .isEngineerVisible(t.getIsEngineerVisible())
                .targetEmploymentTypes(t.getTargetEmploymentTypes())
                .sortOrder(t.getSortOrder())
                .predecessorTaskCodes(depMap.getOrDefault(t.getTaskCode(), List.of()))
                .build()).collect(Collectors.toList());

        return LifecycleTemplateDto.builder()
                .id(template.getId())
                .templateType(template.getTemplateType())
                .name(template.getName())
                .description(template.getDescription())
                .versionNo(template.getVersionNo())
                .status(template.getStatus())
                .validFrom(template.getValidFrom())
                .validTo(template.getValidTo())
                .tasks(taskDtos)
                .build();
    }

    @Override
    public List<LifecycleTemplateDto> listTemplates(String templateType, String status) {
        LambdaQueryWrapper<LifecycleTemplate> wrapper = new LambdaQueryWrapper<LifecycleTemplate>()
                .orderByAsc(LifecycleTemplate::getTemplateType)
                .orderByDesc(LifecycleTemplate::getVersionNo);

        if (templateType != null && !templateType.isBlank()) {
            wrapper.eq(LifecycleTemplate::getTemplateType, templateType);
        }
        if (status != null && !status.isBlank()) {
            wrapper.eq(LifecycleTemplate::getStatus, status);
        }

        List<LifecycleTemplate> list = templateMapper.selectList(wrapper);
        if (list.isEmpty()) {
            return Collections.emptyList();
        }

        List<Long> templateIds = list.stream().map(LifecycleTemplate::getId).collect(Collectors.toList());
        QueryWrapper<LifecycleTemplateTask> taskQw = new QueryWrapper<>();
        taskQw.select("template_id", "count(id) as taskCount")
              .in("template_id", templateIds)
              .groupBy("template_id");
        List<Map<String, Object>> countMaps = templateTaskMapper.selectMaps(taskQw);

        Map<Long, Integer> countMap = new HashMap<>();
        for (Map<String, Object> map : countMaps) {
            Number tId = null;
            Number tCount = null;
            for (Map.Entry<String, Object> e : map.entrySet()) {
                if ("template_id".equalsIgnoreCase(e.getKey()) || "TEMPLATE_ID".equalsIgnoreCase(e.getKey())) tId = (Number) e.getValue();
                if ("taskCount".equalsIgnoreCase(e.getKey()) || "TASKCOUNT".equalsIgnoreCase(e.getKey())) tCount = (Number) e.getValue();
            }
            if (tId != null && tCount != null) {
                countMap.put(tId.longValue(), tCount.intValue());
            }
        }

        return list.stream().map(t -> LifecycleTemplateDto.builder()
                .id(t.getId())
                .templateType(t.getTemplateType())
                .name(t.getName())
                .description(t.getDescription())
                .versionNo(t.getVersionNo())
                .status(t.getStatus())
                .validFrom(t.getValidFrom())
                .validTo(t.getValidTo())
                .taskCount(countMap.getOrDefault(t.getId(), 0))
                .build()).collect(Collectors.toList());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public LifecycleTemplateDto createTemplate(LifecycleTemplateDto dto, Long userId) {
        requireTemplateManager(userId);
        // テンプレートの種別も案件と同じ正規の表記だけを受け付ける（W3-02 review P3-3）。揺れた種別のテンプレートは
        // 案件の起票で種別の不一致として拒否され、使えないまま残るため、作成の時点で拒否する。
        if (LifecycleType.parseStrict(dto.getTemplateType()).isEmpty()) {
            throw BusinessException.of(400, "error.lifecycle.invalidLifecycleType", "ライフサイクル種別が不正です");
        }
        String createStatus = canonicalTemplateStatus(dto.getStatus());
        if ("ACTIVE".equals(createStatus)) {
            rejectMissingResignationTasks(dto.getTemplateType(), dto.getTasks());
        }
        rejectUnavailableEvidenceTypes(dto.getTasks());
        rejectInvalidAssigneeRules(dto.getTasks());
        rejectInvalidTargetEmploymentTypes(dto.getTasks());
        rejectInvalidTaskValues(dto);
        dagValidator.validateDtoDag(dto.getTasks());

        Integer maxVer = templateMapper.selectMaxVersionNo(dto.getTemplateType());
        int nextVer = (maxVer != null) ? maxVer + 1 : 1;

        LocalDate createValidFrom = dto.getValidFrom() != null ? dto.getValidFrom() : LocalDate.now();
        if (dto.getValidTo() != null && createValidFrom.isAfter(dto.getValidTo())) {
            throw BusinessException.of(400, "error.lifecycle.invalidDateOrder", "開始日は終了日以前である必要があります");
        }

        LifecycleTemplate entity = LifecycleTemplate.builder()
                .templateType(dto.getTemplateType())
                .name(dto.getName())
                .description(dto.getDescription())
                .versionNo(nextVer)
                .status(createStatus)
                .validFrom(createValidFrom)
                .validTo(dto.getValidTo())
                .createdBy(userId)
                .updatedBy(userId)
                .build();
        templateMapper.insert(entity);

        saveTasksAndDeps(entity.getId(), dto.getTasks());

        return getTemplateDetail(entity.getId());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public LifecycleTemplateDto updateTemplate(Long id, LifecycleTemplateDto dto, Long userId) {
        requireTemplateManager(userId);
        LifecycleTemplate existing = templateMapper.selectById(id);
        if (existing == null) {
            throw BusinessException.of(404, "error.lifecycle.templateNotFound", "テンプレートが見つかりません");
        }

        Integer maxVer = templateMapper.selectMaxVersionNo(existing.getTemplateType());
        if (maxVer != null && maxVer > existing.getVersionNo()) {
            throw BusinessException.of(400, "error.lifecycle.notLatestVersion", "最新版のテンプレートのみ改定可能です");
        }

        // 改定は常にACTIVEの新バージョンになるため、退社の必須タスクもここで確かめる（#1072）。
        rejectMissingResignationTasks(existing.getTemplateType(), dto.getTasks());
        rejectUnavailableEvidenceTypes(dto.getTasks());
        rejectInvalidAssigneeRules(dto.getTasks());
        rejectInvalidTargetEmploymentTypes(dto.getTasks());
        rejectInvalidTaskValues(dto);
        dagValidator.validateDtoDag(dto.getTasks());

        // 改定時は過去の進行中案件の定義を保護するため、旧バージョンを変更せず新バージョンとして保存
        int nextVer = existing.getVersionNo() + 1;

        LocalDate existingValidFrom = existing.getValidFrom();
        LocalDate newValidFrom = dto.getValidFrom() != null ? dto.getValidFrom() : LocalDate.now();

        if (!newValidFrom.isAfter(existingValidFrom)) {
            newValidFrom = LocalDate.now();
            if (!newValidFrom.isAfter(existingValidFrom)) {
                newValidFrom = existingValidFrom.plusDays(1);
            }
        }

        if (dto.getValidTo() != null && newValidFrom.isAfter(dto.getValidTo())) {
            throw BusinessException.of(400, "error.lifecycle.invalidDateOrder", "開始日は終了日以前である必要があります");
        }

        // 旧バージョンの有効終了日をクローズ
        existing.setValidTo(newValidFrom.minusDays(1));
        existing.setUpdatedBy(userId);
        templateMapper.updateById(existing);

        LifecycleTemplate newVersion = LifecycleTemplate.builder()
                .templateType(existing.getTemplateType())
                .name(dto.getName() != null ? dto.getName() : existing.getName())
                .description(dto.getDescription() != null ? dto.getDescription() : existing.getDescription())
                .versionNo(nextVer)
                .status("ACTIVE")
                .validFrom(newValidFrom)
                .validTo(dto.getValidTo())
                .createdBy(userId)
                .updatedBy(userId)
                .build();
        templateMapper.insert(newVersion);

        saveTasksAndDeps(newVersion.getId(), dto.getTasks());

        return getTemplateDetail(newVersion.getId());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void toggleStatus(Long id, String status, Long userId) {
        requireTemplateManager(userId);
        if (!"ACTIVE".equals(status) && !"INACTIVE".equals(status)) {
            throw BusinessException.of(400, "error.lifecycle.invalidTemplateStatus");
        }
        LifecycleTemplate entity = templateMapper.selectById(id);
        if (entity == null) {
            throw BusinessException.of(404, "error.lifecycle.templateNotFound", "テンプレートが見つかりません");
        }
        // 子スイッチOFFの間はDUAL_CONFIRMATIONを含むテンプレートを有効に戻させない（W3-21b review P3-1。
        // ON→OFF後に無効化したテンプレートが再び新しい案件へDUALタスクを展開しないようにする。無効化はいつでも可）
        if ("ACTIVE".equals(status)) {
            List<LifecycleTemplateTask> tasks = templateTaskMapper.selectByTemplateId(id);
            if (tasks != null && tasks.stream().anyMatch(t -> t != null && storedAsDualConfirmation(t.getEvidenceType()))) {
                requireDualConfirmationEnabled();
            }
            // 無効のまま作った退社テンプレートも、有効化の時点で必須タスクを確かめる（#1072）。
            rejectMissingResignationTaskCodes(entity.getTemplateType(),
                    tasks == null ? List.of() : tasks.stream()
                            .filter(t -> t != null && canonicalTargetEmploymentTypes(t.getTargetEmploymentTypes()) == null)
                            .map(LifecycleTemplateTask::getTaskCode).toList());
        }
        entity.setStatus(status);
        entity.setUpdatedBy(userId);
        templateMapper.updateById(entity);
    }

    /**
     * タスク定義の証跡種別を許可値一覧で検査し（{@link #canonicalEvidenceType(String)}）、二者確認（DUAL_CONFIRMATION）
     * タスクを持つテンプレートの新規作成・改定は、子スイッチ {@code app.features.nf01-dual-confirmation.enabled} の
     * 実効値（親NF-01との論理積）がONのときだけ受け付ける（NF01細粒度epoch計画 §5.11、W3-21b。W3-02（決定 B-NF01-3）の
     * 無条件拒否をスイッチ連動に変更）。OFFでは400 {@code error.lifecycle.dualConfirmationDisabled}。
     * DUAL_CONFIRMATIONは通常完了経路で完了できず（LifecycleTaskServiceImpl.completeTask は409）、二者確認のAPIも
     * OFFでは400のため、展開されると免除以外に進めない。スイッチの判定は正規化の後に行う。拒否は1件も書き込む前に行う。
     */
    private void rejectUnavailableEvidenceTypes(List<LifecycleTemplateTaskDto> tasks) {
        if (tasks == null) {
            return;
        }
        boolean hasDual = false;
        for (LifecycleTemplateTaskDto task : tasks) {
            if (task != null && DUAL_CONFIRMATION.equals(canonicalEvidenceType(task.getEvidenceType()))) {
                hasDual = true;
            }
        }
        if (hasDual) {
            requireDualConfirmationEnabled();
        }
    }

    private void requireDualConfirmationEnabled() {
        if (!dualConfirmationEnabled()) {
            throw BusinessException.of(400, "error.lifecycle.dualConfirmationDisabled",
                    "二者確認の機能が無効のため、二者確認タスクを作成・改定・有効化できません");
        }
    }

    private boolean dualConfirmationEnabled() {
        FeatureSwitches switches = featureSwitches == null ? null : featureSwitches.getIfAvailable();
        return switches != null && switches.isEnabled(Feature.NF01_DUAL_CONFIRMATION);
    }

    /**
     * 保存済みのタスク定義がDUAL_CONFIRMATIONか（有効化の判定用）。本serviceを通った行は正規の表記だが、
     * 許可値一覧より前の行も拾うよう、前後のUnicode空白と大文字小文字を畳んで比べる。
     */
    private static boolean storedAsDualConfirmation(String evidenceType) {
        return evidenceType != null && DUAL_CONFIRMATION.equalsIgnoreCase(evidenceType.strip());
    }

    /**
     * 保存する証跡種別の正規の表記（W3-21b review P2-1）。テンプレートのタスク定義は本serviceが唯一の書込み口で、
     * 案件のタスクはここで保存した値を複写するため、検査はここだけで足りる。
     * <ul>
     *   <li>未指定（null）は {@code NONE}。</li>
     *   <li>前後のUnicode空白を {@link String#strip()} で除き、{@code toUpperCase(Locale.ROOT)} で大文字にそろえる。</li>
     *   <li>ASCIIの印字可能文字以外（NBSP・ゼロ幅文字・全角文字・制御文字等）を含む値、空文字、許可値一覧
     *       {@link #EVIDENCE_TYPES} に無い値は400 {@code error.lifecycle.invalidEvidenceType}。</li>
     * </ul>
     * 完了経路（DUAL_CONFIRMATIONの409・DOCUMENT_LINKの証跡必須）・二者確認のAPI・画面はいずれも完全一致で判定するため、
     * 揺れた表記を保存すると見た目は同じ種別のまま判定をすり抜ける。
     */
    static String canonicalEvidenceType(String evidenceType) {
        if (evidenceType == null) {
            return "NONE";
        }
        String value = evidenceType.strip();
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < 0x21 || c > 0x7E) {
                throw invalidEvidenceType();
            }
        }
        String canonical = value.toUpperCase(Locale.ROOT);
        if (!EVIDENCE_TYPES.contains(canonical)) {
            throw invalidEvidenceType();
        }
        return canonical;
    }

    private static BusinessException invalidEvidenceType() {
        return BusinessException.of(400, "error.lifecycle.invalidEvidenceType", "証跡種別が不正です");
    }

    /** 担当ルールを許可値一覧で検査する（書込み前に呼ぶ。保存直前にも {@link #canonicalAssigneeRule} で再確認する）。 */
    private void rejectInvalidAssigneeRules(List<LifecycleTemplateTaskDto> tasks) {
        if (tasks == null) {
            return;
        }
        for (LifecycleTemplateTaskDto task : tasks) {
            if (task != null) {
                canonicalAssigneeRule(task.getAssigneeRule());
            }
        }
    }

    /**
     * 保存する担当ルールの正規の表記（#343）。未指定（null）は {@code APPLICANT}、前後の空白と
     * 大文字小文字の揺れは正規化し、空文字・ASCII印字可能文字以外を含む値・許可値一覧に無い値は
     * 400 {@code error.lifecycle.invalidAssigneeRule}。既存の未知ルール（例: FOO）を持つテンプレートは
     * 改定時に正しいルールへ直すまで保存できない（黙って起票者担当にしないため）。
     */
    static String canonicalAssigneeRule(String assigneeRule) {
        if (assigneeRule == null) {
            return "APPLICANT";
        }
        String value = assigneeRule.strip();
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < 0x21 || c > 0x7E) {
                throw invalidAssigneeRule();
            }
        }
        String canonical = value.toUpperCase(Locale.ROOT);
        if (!ASSIGNEE_RULES.contains(canonical)) {
            throw invalidAssigneeRule();
        }
        return canonical;
    }

    private static BusinessException invalidAssigneeRule() {
        return BusinessException.of(400, "error.lifecycle.invalidAssigneeRule", "担当ルールが不正です");
    }

    /** 対象雇用形態を許可値一覧で検査する（書込み前に呼ぶ。保存直前にも再確認する）。 */
    private void rejectInvalidTargetEmploymentTypes(List<LifecycleTemplateTaskDto> tasks) {
        if (tasks == null) {
            return;
        }
        for (LifecycleTemplateTaskDto task : tasks) {
            if (task != null) {
                canonicalTargetEmploymentTypes(task.getTargetEmploymentTypes());
            }
        }
    }

    /**
     * 保存する対象雇用形態の正規の表記（#352）。未指定・空白だけは全形態として {@code null}、
     * カンマ区切りの各値は前後の空白を除いて許可値一覧 {@link #TARGET_EMPLOYMENT_TYPES} で検査し、
     * 重複を除いて一覧の並び順でつなぎ直す。一覧外の値・空の要素は
     * 400 {@code error.lifecycle.invalidTargetEmploymentType}。
     */
    static String canonicalTargetEmploymentTypes(String targetEmploymentTypes) {
        if (targetEmploymentTypes == null || targetEmploymentTypes.isBlank()) {
            return null;
        }
        Set<String> selected = new HashSet<>();
        for (String part : targetEmploymentTypes.split(",", -1)) {
            String value = part.strip();
            if (!TARGET_EMPLOYMENT_TYPES.contains(value)) {
                throw BusinessException.of(400, "error.lifecycle.invalidTargetEmploymentType",
                        "対象雇用形態が不正です");
            }
            selected.add(value);
        }
        return TARGET_EMPLOYMENT_TYPES.stream()
                .filter(selected::contains)
                .collect(Collectors.joining(","));
    }

    /**
     * 作成時のステータス正規化。未指定・空白だけは {@code ACTIVE}、前後空白と大小文字の揺れは
     * 正規化し、既知値（ACTIVE・INACTIVE）以外は400 {@code error.lifecycle.invalidTemplateStatus}
     * （未知ステータスのテンプレートは起票で拾われず使えないまま残るため）。
     */
    static String canonicalTemplateStatus(String status) {
        if (status == null || status.isBlank()) {
            return "ACTIVE";
        }
        String canonical = status.strip().toUpperCase(Locale.ROOT);
        if (!"ACTIVE".equals(canonical) && !"INACTIVE".equals(canonical)) {
            throw BusinessException.of(400, "error.lifecycle.invalidTemplateStatus",
                    "テンプレートのステータスが不正です");
        }
        return canonical;
    }

    /**
     * 期限（相対日数）の上下限と説明の長さ検査（DTO検証を通らない呼出しでも保存しない）。
     */
    private void rejectInvalidTaskValues(LifecycleTemplateDto dto) {
        if (dto.getDescription() != null && dto.getDescription().length() > DESCRIPTION_MAX_LENGTH) {
            throw BusinessException.of(400, "error.lifecycle.validation.descriptionTooLong", "説明は2000文字以内で入力してください");
        }
        if (dto.getTasks() == null) {
            return;
        }
        for (LifecycleTemplateTaskDto task : dto.getTasks()) {
            if (task == null) {
                continue;
            }
            if (task.getRelativeDueDays() != null
                    && (task.getRelativeDueDays() < RELATIVE_DUE_DAYS_MIN
                    || task.getRelativeDueDays() > RELATIVE_DUE_DAYS_MAX)) {
                throw BusinessException.of(400, "error.lifecycle.validation.relativeDueDaysOutOfRange",
                        "期限（日）は-365〜365の範囲で入力してください");
            }
            if (task.getDescription() != null && task.getDescription().length() > DESCRIPTION_MAX_LENGTH) {
                throw BusinessException.of(400, "error.lifecycle.validation.descriptionTooLong", "説明は2000文字以内で入力してください");
            }
        }
    }

    /**
     * 有効な退社テンプレートに必須タスク（{@link #RESIGNATION_REQUIRED_TASK_CODES}）が
     * 全雇用形態向けに定義されているか確かめる（#1072）。対象雇用形態を絞った定義は、
     * 絞られた形態の要員の案件へ展開されずゲートで止まるため、必須の充足には数えない。
     * 無効（INACTIVE）の下書きは対象外で、有効化の時点で改めて確かめる。
     */
    private void rejectMissingResignationTasks(String templateType, List<LifecycleTemplateTaskDto> tasks) {
        List<String> codes = tasks == null ? List.of() : tasks.stream()
                .filter(t -> t != null && canonicalTargetEmploymentTypes(t.getTargetEmploymentTypes()) == null)
                .map(LifecycleTemplateTaskDto::getTaskCode).toList();
        rejectMissingResignationTaskCodes(templateType, codes);
    }

    private void rejectMissingResignationTaskCodes(String templateType, List<String> taskCodes) {
        if (!"RESIGNATION".equals(templateType)) {
            return;
        }
        List<String> missing = RESIGNATION_REQUIRED_TASK_CODES.stream()
                .filter(code -> !taskCodes.contains(code)).toList();
        if (!missing.isEmpty()) {
            throw BusinessException.of(400, "error.lifecycle.resignationRequiredTasks",
                    String.join(", ", missing));
        }
    }

    private void requireTemplateManager(Long userId) {
        SysUser user = userId == null ? null : sysUserMapper.selectById(userId);
        if (user == null || user.getStatus() == null || user.getStatus() != 1
                || !("管理者".equals(user.getRole()) || "HR".equals(user.getRole()))) {
            throw BusinessException.of(403, "error.lifecycle.templateMutationDenied");
        }
    }

    private void saveTasksAndDeps(Long templateId, List<LifecycleTemplateTaskDto> taskDtos) {
        if (taskDtos == null || taskDtos.isEmpty()) {
            return;
        }
        // 呼出元（作成・改定）は書込み前に検査済み。将来の呼出元が検査を省いても保存しないよう、保存直前にも確認する。
        rejectUnavailableEvidenceTypes(taskDtos);

        int order = 10;
        for (LifecycleTemplateTaskDto tDto : taskDtos) {
            LifecycleTemplateTask tEntity = LifecycleTemplateTask.builder()
                    .templateId(templateId)
                    .taskCode(tDto.getTaskCode())
                    .taskName(tDto.getTaskName())
                    .description(tDto.getDescription())
                    .relativeDueDays(tDto.getRelativeDueDays() != null ? tDto.getRelativeDueDays() : 0)
                    .assigneeRule(canonicalAssigneeRule(tDto.getAssigneeRule()))
                    .assigneeRuleValue(tDto.getAssigneeRuleValue())
                    .isMandatory(tDto.getIsMandatory() != null ? tDto.getIsMandatory() : 1)
                    .isBlocking(tDto.getIsBlocking() != null ? tDto.getIsBlocking() : 1)
                    .evidenceType(canonicalEvidenceType(tDto.getEvidenceType()))
                    .isEngineerVisible(tDto.getIsEngineerVisible() != null ? tDto.getIsEngineerVisible() : 1)
                    .targetEmploymentTypes(canonicalTargetEmploymentTypes(tDto.getTargetEmploymentTypes()))
                    .sortOrder(tDto.getSortOrder() != null ? tDto.getSortOrder() : order)
                    .build();
            templateTaskMapper.insert(tEntity);
            order += 10;

            if (tDto.getPredecessorTaskCodes() != null) {
                // 同じ前提タスクの重複指定は1件に寄せる（依存表の一意制約で500にしない）
                for (String pred : new LinkedHashSet<>(tDto.getPredecessorTaskCodes())) {
                    LifecycleTemplateTaskDep dep = LifecycleTemplateTaskDep.builder()
                            .templateId(templateId)
                            .predecessorTaskCode(pred)
                            .successorTaskCode(tDto.getTaskCode())
                            .build();
                    templateTaskDepMapper.insert(dep);
                }
            }
        }
    }
}
