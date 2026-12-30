package com.ses.service.gl.eltax;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.MessageUtils;
import com.ses.dto.gl.GlEltaxAssetDtos.AssetUpdateRequest;
import com.ses.dto.gl.GlEltaxAssetDtos.AssetView;
import com.ses.dto.gl.GlEltaxAssetDtos.AssetsView;
import com.ses.dto.gl.GlEltaxAssetDtos.ExportRequest;
import com.ses.dto.gl.GlEltaxAssetDtos.Group;
import com.ses.dto.gl.GlEltaxAssetDtos.Issue;
import com.ses.dto.gl.GlEltaxAssetDtos.Row;
import com.ses.entity.gl.EltaxAssetExport;
import com.ses.entity.gl.EltaxAssetExportLine;
import com.ses.entity.gl.GlFixedAsset;
import com.ses.mapper.gl.EltaxAssetExportLineMapper;
import com.ses.mapper.gl.EltaxAssetExportMapper;
import com.ses.mapper.gl.GlFixedAssetMapper;
import com.ses.service.gl.GlBusinessMasterHistoryRecorder;
import com.ses.service.gl.GlScopeService;
import com.ses.service.gl.etax.EtaxText;
import com.ses.service.gl.etax.GlEtaxStatementService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.BeanUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * eLTAX 償却資産の種類別明細書CSV（AC-16 #1580）。
 *
 * <p>1月1日に持っている資産を提出先ごとに分け、前回出した記録（増減の写しを年度順に積み上げて
 * 復元した保有）と比べて増加・減少だけを出す。初めての年は全資産が増加。
 * 名称・種類・数量・取得日・取得価額・耐用年数・資産コードのどれかが前回と違う資産は、
 * 減少（事由4=その他）と増加の2行で出す。提出先を移った資産は、移る前の提出先で減少
 * （事由3=移動）、移った先で増加になる。</p>
 *
 * <p>CSVは51列・見出し無し・Shift_JIS（windows-31j）・引用符は必要なときだけ・改行CRLF。
 * 段6の電子申告CSV（{@link EtaxText}）に合わせた。機構の作成支援ツールとのバイト単位の
 * 照合は未実施（残留）。金額は整数円のみで、円未満の端数があれば直す所として file を出さない
 * （黙って切り捨てない）。</p>
 *
 * <p>機能スイッチ {@code GENERAL_LEDGER_ENABLED} が OFF の間は、既存の
 * {@code GeneralLedgerSwitchFilter} が {@code /api/general-ledger/**} 全体を404にする。</p>
 */
@Service
@RequiredArgsConstructor
public class GlEltaxAssetService {

    public static final int COLUMNS = 51;
    static final BigDecimal SME_MIN = new BigDecimal("100000");
    static final BigDecimal SME_MAX_EXCLUSIVE = new BigDecimal("400000");

    /** 申告に出すかどうかの判定。reasonCode は gl.eltax.asset.reason.&lt;code&gt; に対応する。 */
    public record Decision(boolean report, String reasonCode, boolean vehicleConfirm) {
    }

    /** 前回までの保有の写し（出した記録から復元する）。 */
    record Snapshot(Long assetId, String assetCode, String name, Integer depreciableType, Integer quantity,
                    LocalDate acquisitionDate, BigDecimal acquisitionCost, Integer usefulLifeYears,
                    String groupCode, String officeCode) {

        boolean sameContent(Snapshot other) {
            return Objects.equals(assetCode, other.assetCode)
                    && Objects.equals(EtaxText.fullWidth(name), EtaxText.fullWidth(other.name))
                    && Objects.equals(depreciableType, other.depreciableType)
                    && Objects.equals(quantity, other.quantity)
                    && Objects.equals(acquisitionDate, other.acquisitionDate)
                    && costEquals(acquisitionCost, other.acquisitionCost)
                    && Objects.equals(usefulLifeYears, other.usefulLifeYears);
        }

        private static boolean costEquals(BigDecimal a, BigDecimal b) {
            return a == null || b == null ? a == b : a.compareTo(b) == 0;
        }
    }

    private record GroupKey(String groupCode, String officeCode) {
    }

    /**
     * 保有の単位（資産×提出先）。提出先を移った資産は、移る前の提出先の減少を出すまで
     * 両方の提出先で保有として残る。資産だけで持つと、移った先の増加だけを出した年に
     * 移る前の保有が上書きされ、減少が永久に出なくなる。
     */
    private record HoldingKey(Long assetId, String groupCode, String officeCode) {
    }

    private final GlScopeService scopeService;
    private final GlFixedAssetMapper assetMapper;
    private final EltaxAssetExportMapper exportMapper;
    private final EltaxAssetExportLineMapper lineMapper;
    private final GlBusinessMasterHistoryRecorder historyRecorder;
    private final Clock clock;

    // ---------------------------------------------------------------- 判定

    /**
     * 申告に出すかどうかの初期値（上書きがあれば上書き優先）。
     *
     * <ul>
     *   <li>無形固定資産・ソフトウェア、繰延資産・創立費・開業費、一括償却資産（3年）、
     *       10万円未満で費用にした物は出さない。</li>
     *   <li>少額減価償却資産の特例（10万円以上40万円未満）で全額費用にした物は出す。</li>
     *   <li>耐用年数で償却している有形資産は、償却が終わった物も出す。</li>
     *   <li>車両（種類5）は自動車税の対象かどうか台帳では分からない。自動車税がかかる車は
     *       償却資産の対象外のため初期値は「出さない」とし、要確認として知らせる。
     *       対象になる車（軽自動車など）は上書きで出す。</li>
     * </ul>
     */
    public static Decision decision(GlFixedAsset a) {
        if (a.getEltReportFlag() != null) {
            return new Decision(a.getEltReportFlag() == 1, "OVERRIDE", false);
        }
        String kind = a.getAssetKind();
        String category = a.getAssetCategory();
        String treatment = a.getDepreciationTreatment();
        if ("INTANGIBLE".equals(kind) || "SOFTWARE".equals(category)) {
            return new Decision(false, "INTANGIBLE", false);
        }
        if ("DEFERRED".equals(kind) || "FOUNDING_COST".equals(category) || "OPENING_COST".equals(category)
                || "DEFERRED_ARBITRARY".equals(treatment)) {
            return new Decision(false, "DEFERRED", false);
        }
        if ("LUMP_SUM_3Y".equals(treatment)) {
            return new Decision(false, "LUMP_SUM_3Y", false);
        }
        if ("EXPENSE".equals(treatment)) {
            return new Decision(false, "EXPENSE", false);
        }
        if (Objects.equals(a.getEltDepreciableType(), 5)) {
            return new Decision(false, "VEHICLE", true);
        }
        if ("SME_IMMEDIATE".equals(treatment)) {
            BigDecimal cost = a.getAcquisitionCost() == null ? BigDecimal.ZERO : a.getAcquisitionCost();
            return cost.compareTo(SME_MIN) < 0
                    ? new Decision(false, "EXPENSE", false)
                    : new Decision(true, "SME_IMMEDIATE", false);
        }
        return new Decision(true, "NORMAL", false);
    }

    /** 種類の初期値。工具・器具・備品だけは台帳の区分から決め、それ以外は人が入れる。 */
    public static Integer depreciableType(GlFixedAsset a) {
        if (a.getEltDepreciableType() != null) {
            return a.getEltDepreciableType();
        }
        return "TOOLS_EQUIPMENT".equals(a.getAssetCategory()) ? 6 : null;
    }

    /** 1月1日に持っているか。供用開始日（無ければ取得日）が1月1日以前で、処分日が無いか1月1日より後。 */
    public static boolean heldOn(GlFixedAsset a, LocalDate jan1) {
        LocalDate start = a.getInServiceDate() != null ? a.getInServiceDate() : a.getAcquisitionDate();
        if (start == null || start.isAfter(jan1)) {
            return false;
        }
        return a.getDisposalDate() == null || a.getDisposalDate().isAfter(jan1);
    }

    /** 取得日の元号（1=明治 2=大正 3=昭和 4=平成 5=令和）・年・月。 */
    public static int[] era(LocalDate date) {
        if (!date.isBefore(LocalDate.of(2019, 5, 1))) {
            return new int[]{5, date.getYear() - 2018, date.getMonthValue()};
        }
        if (!date.isBefore(LocalDate.of(1989, 1, 8))) {
            return new int[]{4, date.getYear() - 1988, date.getMonthValue()};
        }
        if (!date.isBefore(LocalDate.of(1926, 12, 25))) {
            return new int[]{3, date.getYear() - 1925, date.getMonthValue()};
        }
        if (!date.isBefore(LocalDate.of(1912, 7, 30))) {
            return new int[]{2, date.getYear() - 1911, date.getMonthValue()};
        }
        return new int[]{1, date.getYear() - 1867, date.getMonthValue()};
    }

    // ---------------------------------------------------------------- 一覧・プレビュー

    public AssetsView assets(Long legalEntityId, Integer year) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(legalEntityId);
        int reportYear = requireYear(year);
        LocalDate jan1 = LocalDate.of(reportYear, 1, 1);

        List<GlFixedAsset> all = assetMapper.selectList(new LambdaQueryWrapper<GlFixedAsset>()
                .eq(GlFixedAsset::getTenantId, tenantId)
                .eq(GlFixedAsset::getLegalEntityId, entityId)
                .orderByAsc(GlFixedAsset::getAssetCode));
        Map<Long, GlFixedAsset> byId = new LinkedHashMap<>();
        all.forEach(a -> byId.put(a.getId(), a));

        List<Issue> topIssues = new ArrayList<>();
        // 除売却済みなのに処分日が無い資産は、1月1日に持っているか決められない。
        // そのまま出すと処分済み資産が増加で申告されるため、提出先の直す所にして止める。
        Map<Long, Issue> blockingByAsset = new LinkedHashMap<>();
        Map<GroupKey, List<GlFixedAsset>> heldByGroup = new LinkedHashMap<>();
        List<AssetView> excluded = new ArrayList<>();
        Map<Long, Snapshot> current = new LinkedHashMap<>();
        for (GlFixedAsset a : all) {
            if (!heldOn(a, jan1)) {
                continue;
            }
            Decision d = decision(a);
            if (d.vehicleConfirm()) {
                topIssues.add(issue("VEHICLE_CONFIRM", a));
            }
            if (("RETIRED".equals(a.getStatus()) || "SOLD".equals(a.getStatus())) && a.getDisposalDate() == null) {
                // 申告に出す資産は提出先の直す所にして止め、出さない資産は全体の知らせに留める。
                if (d.report()) {
                    blockingByAsset.put(a.getId(), issue("DISPOSAL_DATE_MISSING", a));
                } else {
                    topIssues.add(issue("DISPOSAL_DATE_MISSING", a));
                }
            }
            if ("SME_IMMEDIATE".equals(a.getDepreciationTreatment()) && a.getAcquisitionCost() != null
                    && a.getAcquisitionCost().compareTo(SME_MAX_EXCLUSIVE) >= 0) {
                topIssues.add(issue("SME_RANGE", a));
            }
            if (("EXPENSE".equals(a.getDepreciationTreatment()) && a.getAcquisitionCost() != null
                    && a.getAcquisitionCost().compareTo(SME_MIN) >= 0)
                    || ("LUMP_SUM_3Y".equals(a.getDepreciationTreatment()) && a.getAcquisitionCost() != null
                    && a.getAcquisitionCost().compareTo(new BigDecimal("200000")) >= 0)) {
                topIssues.add(issue("TREATMENT_RANGE", a));
            }
            if (!d.report()) {
                excluded.add(view(a, d));
                continue;
            }
            GroupKey key = new GroupKey(blankToNull(a.getEltSubmissionGroupCode()),
                    blankToNull(a.getEltSubmissionOfficeCode()));
            heldByGroup.computeIfAbsent(key, k -> new ArrayList<>()).add(a);
            current.put(a.getId(), snapshot(a, key));
        }

        Map<HoldingKey, Snapshot> previous = previousHoldings(tenantId, entityId, reportYear);
        boolean firstYear = previous.isEmpty()
                && exportMapper.selectCount(new LambdaQueryWrapper<EltaxAssetExport>()
                        .eq(EltaxAssetExport::getTenantId, tenantId)
                        .eq(EltaxAssetExport::getLegalEntityId, entityId)
                        .lt(EltaxAssetExport::getReportYear, reportYear)) == 0;
        Map<Long, List<Snapshot>> previousByAsset = new LinkedHashMap<>();
        previous.values().forEach(p -> previousByAsset
                .computeIfAbsent(p.assetId(), k -> new ArrayList<>()).add(p));

        Map<GroupKey, List<Row>> rowsByGroup = new LinkedHashMap<>();
        for (Snapshot cur : current.values()) {
            List<Snapshot> prevs = previousByAsset.getOrDefault(cur.assetId(), List.of());
            GroupKey key = new GroupKey(cur.groupCode(), cur.officeCode());
            Snapshot sameGroup = null;
            for (Snapshot prev : prevs) {
                if (Objects.equals(prev.groupCode(), cur.groupCode())
                        && Objects.equals(prev.officeCode(), cur.officeCode())) {
                    sameGroup = prev;
                } else {
                    // 別の提出先でまだ減少を出していない保有は、その提出先の減少として残す。
                    // 移った先の増加だけを先に出しても、翌年にこの減少が出続ける。
                    rowsByGroup.computeIfAbsent(new GroupKey(prev.groupCode(), prev.officeCode()),
                                    k -> new ArrayList<>())
                            .add(row(prev, EltaxAssetExportLine.CHANGE_DECREASE, 3, "MOVED_OUT", jan1));
                }
            }
            if (sameGroup == null) {
                rowsByGroup.computeIfAbsent(key, k -> new ArrayList<>())
                        .add(row(cur, EltaxAssetExportLine.CHANGE_INCREASE, null,
                                prevs.isEmpty() ? (firstYear ? "FIRST_YEAR" : "NEW") : "MOVED_IN", jan1));
            } else if (!sameGroup.sameContent(cur)) {
                List<Row> rows = rowsByGroup.computeIfAbsent(key, k -> new ArrayList<>());
                rows.add(row(sameGroup, EltaxAssetExportLine.CHANGE_DECREASE, 4, "CHANGED", jan1));
                rows.add(row(cur, EltaxAssetExportLine.CHANGE_INCREASE, null, "CHANGED", jan1));
            }
        }
        for (Snapshot prev : previous.values()) {
            if (current.containsKey(prev.assetId())) {
                continue;
            }
            GlFixedAsset a = byId.get(prev.assetId());
            int reason = 4;
            String reasonCode = "REMOVED_OTHER";
            if (a != null && "SALE".equals(a.getDisposalType())) {
                reason = 1;
                reasonCode = "DISPOSED_SALE";
            } else if (a != null && "RETIREMENT".equals(a.getDisposalType())) {
                reason = 2;
                reasonCode = "DISPOSED_RETIREMENT";
            }
            rowsByGroup.computeIfAbsent(new GroupKey(prev.groupCode(), prev.officeCode()),
                            k -> new ArrayList<>())
                    .add(row(prev, EltaxAssetExportLine.CHANGE_DECREASE, reason, reasonCode, jan1));
        }

        Map<GroupKey, Boolean> keys = new TreeMap<>(Comparator
                .comparing((GroupKey k) -> k.groupCode() == null)
                .thenComparing(k -> k.groupCode() == null ? "" : k.groupCode())
                .thenComparing(k -> k.officeCode() == null ? "" : k.officeCode()));
        heldByGroup.keySet().forEach(k -> keys.put(k, Boolean.TRUE));
        rowsByGroup.keySet().forEach(k -> keys.put(k, Boolean.TRUE));
        // 当年に一度出した提出先は、資産を「出さない」に変えた・別の提出先へ移した・処分した後も
        // 組として残す。残さないと元の提出先が画面から消え、0件（または減少）の修正版を出せず、
        // 先に出した増加が翌年の保有として生き続けてしまう。修正版を出せば当年の最新記録が
        // 置き換わり、翌年の復元にも反映される。
        exportMapper.selectList(new LambdaQueryWrapper<EltaxAssetExport>()
                        .eq(EltaxAssetExport::getTenantId, tenantId)
                        .eq(EltaxAssetExport::getLegalEntityId, entityId)
                        .eq(EltaxAssetExport::getReportYear, reportYear))
                .forEach(e -> keys.put(new GroupKey(e.getSubmissionGroupCode(),
                        e.getSubmissionOfficeCode()), Boolean.TRUE));

        List<Group> groups = new ArrayList<>();
        for (GroupKey key : keys.keySet()) {
            List<GlFixedAsset> held = heldByGroup.getOrDefault(key, List.of());
            List<Row> rows = new ArrayList<>(rowsByGroup.getOrDefault(key, List.of()));
            rows.sort(Comparator.comparing((Row r) -> r.assetCode() == null ? "" : r.assetCode())
                    .thenComparing(Comparator.comparingInt(Row::changeType).reversed()));
            List<Issue> issues = new ArrayList<>();
            rows.forEach(r -> issues.addAll(r.issues()));
            held.forEach(a -> {
                Issue blocking = blockingByAsset.get(a.getId());
                if (blocking != null) {
                    issues.add(blocking);
                }
            });
            String owner = ownerCode(held, tenantId, entityId, reportYear, key, issues);
            if (!isDigits(key.groupCode(), 5) || !isDigits(key.officeCode(), 3)) {
                issues.add(new Issue("SUBMISSION_MISSING",
                        MessageUtils.getMessage("gl.eltax.asset.issue.SUBMISSION_MISSING"), null, null));
            }
            if (owner != null && !isHalfWidth(owner, 20)) {
                issues.add(new Issue("OWNER_INVALID",
                        MessageUtils.getMessage("gl.eltax.asset.issue.OWNER_INVALID", owner), null, null));
            }
            EltaxAssetExport last = lastExport(tenantId, entityId, reportYear, key);
            Integer previousYear = previousYear(tenantId, entityId, reportYear, key);
            String submissionName = held.stream().map(GlFixedAsset::getEltSubmissionName)
                    .filter(s -> s != null && !s.isBlank()).findFirst()
                    .orElse(last == null ? null : last.getSubmissionName());
            groups.add(new Group(key.groupCode(), key.officeCode(), submissionName, owner,
                    issues.isEmpty(), previousYear,
                    last == null ? null : last.getId(), last == null ? null : last.getExportedAt(),
                    held.stream().map(a -> view(a, decision(a))).toList(), rows, issues));
        }
        excluded.sort(Comparator.comparing(v -> v.assetCode() == null ? "" : v.assetCode()));
        return new AssetsView(entityId, reportYear, jan1, groups, excluded, topIssues);
    }

    // ---------------------------------------------------------------- 出力

    @Transactional(rollbackFor = Exception.class)
    public GlEtaxStatementService.ExportFile export(ExportRequest request) {
        if (!isDigits(request.getGroupCode(), 5) || !isDigits(request.getOfficeCode(), 3)) {
            throw BusinessException.of(400, "error.gl.eltax.assetSubmissionInvalid");
        }
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(request.getLegalEntityId());
        int year = requireYear(request.getYear());
        // 同じ提出先・年度の並行出力で、古い写しが後から最新記録にならないよう、
        // 写しを読む前にその組の出した記録を FOR UPDATE で押さえる（tenant×法人×年度×提出先の粒度。
        // scope索引があるためMySQLでは範囲のgap lockも付き、H2でも同じ文が通る）。
        // 初回は押さえる行が無くgap lockだけのため、並行insertは片方がdeadlockで失敗し再試行になるが、
        // 古い写しが最新になることはない。待ちの間に相手がcommitした場合は、こちらの通常読取りが
        // 待ち前のsnapshotのままのことがある（MySQL REPEATABLE READ）ため、insert直前に
        // 最新記録IDを現在読取りで確かめ直し、変わっていれば409で止めて出し直してもらう。
        exportMapper.selectList(new LambdaQueryWrapper<EltaxAssetExport>()
                .eq(EltaxAssetExport::getTenantId, tenantId)
                .eq(EltaxAssetExport::getLegalEntityId, entityId)
                .eq(EltaxAssetExport::getReportYear, year)
                .eq(EltaxAssetExport::getSubmissionGroupCode, request.getGroupCode())
                .eq(EltaxAssetExport::getSubmissionOfficeCode, request.getOfficeCode())
                .orderByAsc(EltaxAssetExport::getId)
                .last("FOR UPDATE"));
        AssetsView view = assets(entityId, year);
        Group group = view.groups().stream()
                .filter(g -> request.getGroupCode().equals(g.groupCode())
                        && request.getOfficeCode().equals(g.officeCode()))
                .findFirst()
                .orElseThrow(() -> BusinessException.of(404, "error.gl.eltax.assetGroupNotFound"));
        if (!group.issues().isEmpty()) {
            throw BusinessException.of(409, "error.gl.etax.hasIssues", group.issues().size());
        }
        byte[] content = writeCsv(group, view.year());
        verifyCsv(content, group.rows().size());

        // 写しを読んだ時点の最新記録と、現在読取り（FOR UPDATE）の最新記録が違うなら、
        // 並行して新しい版が出ている。古い写しを最新にしないよう止める（出し直せば新しい写しになる）。
        EltaxAssetExport latest = exportMapper.selectOne(new LambdaQueryWrapper<EltaxAssetExport>()
                .eq(EltaxAssetExport::getTenantId, tenantId)
                .eq(EltaxAssetExport::getLegalEntityId, entityId)
                .eq(EltaxAssetExport::getReportYear, year)
                .eq(EltaxAssetExport::getSubmissionGroupCode, request.getGroupCode())
                .eq(EltaxAssetExport::getSubmissionOfficeCode, request.getOfficeCode())
                .orderByDesc(EltaxAssetExport::getId)
                .last("LIMIT 1 FOR UPDATE"));
        if (!Objects.equals(latest == null ? null : latest.getId(), group.lastExportId())) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        LocalDateTime now = LocalDateTime.now(clock);
        EltaxAssetExport record = new EltaxAssetExport();
        record.setTenantId(tenantId);
        record.setLegalEntityId(view.legalEntityId());
        record.setReportYear(view.year());
        record.setSubmissionGroupCode(group.groupCode());
        record.setSubmissionOfficeCode(group.officeCode());
        record.setSubmissionName(group.submissionName());
        record.setOwnerCode(group.ownerCode());
        record.setFileName("eltax-assets-" + view.year() + "-" + group.groupCode() + "-"
                + group.officeCode() + ".csv");
        record.setSha256(sha256(content));
        record.setFileSize((long) content.length);
        record.setLineCount(group.rows().size());
        record.setExportedBy(scopeService.currentUserId());
        record.setExportedByName(scopeService.currentUserName());
        record.setExportedAt(now);
        record.setCreatedAt(now);
        exportMapper.insert(record);
        for (Row r : group.rows()) {
            EltaxAssetExportLine line = new EltaxAssetExportLine();
            line.setExportId(record.getId());
            line.setTenantId(tenantId);
            line.setLegalEntityId(view.legalEntityId());
            line.setAssetId(r.assetId());
            line.setAssetCode(r.assetCode());
            line.setChangeType(r.changeType());
            line.setChangeReason(r.changeReason());
            line.setAssetName(r.name());
            line.setDepreciableType(r.depreciableType());
            line.setQuantity(r.quantity());
            line.setAcquisitionDate(r.acquisitionDate());
            line.setAcquisitionCost(r.acquisitionCost());
            line.setUsefulLifeYears(r.usefulLifeYears());
            line.setReason(r.reason());
            line.setCreatedAt(now);
            lineMapper.insert(line);
        }
        return new GlEtaxStatementService.ExportFile(record.getFileName(), content);
    }

    /** 51列CSV。列28〜35（申告年度・残存率・価額・特例・課税標準額など）は任意項目のため空にする。 */
    static byte[] writeCsv(Group group, int year) {
        StringBuilder sb = new StringBuilder();
        int rowNo = 1;
        for (Row r : group.rows()) {
            String[] cells = new String[COLUMNS];
            java.util.Arrays.fill(cells, "");
            cells[0] = String.valueOf(r.changeType());
            cells[1] = String.valueOf(rowNo++);
            // 列3〜4（異動区分・異動事由）は空。減少の事由は列36に書く。
            cells[18] = r.depreciableType() == null ? "" : String.valueOf(r.depreciableType());
            cells[19] = r.assetCode() == null ? "" : r.assetCode();
            cells[20] = EtaxText.fullWidth(r.name());
            cells[21] = r.quantity() == null ? "" : String.valueOf(r.quantity());
            if (r.acquisitionDate() != null) {
                int[] e = era(r.acquisitionDate());
                cells[22] = String.valueOf(e[0]);
                cells[23] = String.format("%02d", e[1]);
                cells[24] = String.format("%02d", e[2]);
            }
            cells[25] = r.acquisitionCost() == null ? ""
                    : r.acquisitionCost().setScale(0, java.math.RoundingMode.DOWN).toPlainString();
            cells[26] = r.usefulLifeYears() == null ? "" : String.valueOf(r.usefulLifeYears());
            cells[35] = r.changeReason() == null ? "" : String.valueOf(r.changeReason());
            cells[48] = group.groupCode();
            cells[49] = group.officeCode();
            cells[50] = group.ownerCode() == null ? "" : group.ownerCode();
            sb.append(joinCells(cells)).append("\r\n");
        }
        return sb.toString().getBytes(EtaxText.CSV_CHARSET);
    }

    private static String joinCells(String[] cells) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < cells.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            String c = cells[i] == null ? "" : cells[i];
            if (c.contains(",") || c.contains("\"") || c.contains("\n") || c.contains("\r")) {
                sb.append('"').append(c.replace("\"", "\"\"")).append('"');
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /** 出来たfileを読み直し、全行51列であることを確かめる。 */
    static void verifyCsv(byte[] content, int expectedRows) {
        String text = new String(content, EtaxText.CSV_CHARSET);
        List<String> lines = text.isEmpty() ? List.of()
                : List.of(text.replace("\r\n", "\n").split("\n"));
        if (lines.size() != expectedRows
                || lines.stream().anyMatch(l -> l.split(",", -1).length != COLUMNS)) {
            throw new IllegalStateException("償却資産CSVの列数が51列ではありません");
        }
    }

    // ---------------------------------------------------------------- 台帳の拡張項目

    @Transactional(rollbackFor = Exception.class)
    public AssetView updateAsset(Long assetId, AssetUpdateRequest request) {
        String tenantId = scopeService.requireTenantId();
        GlFixedAsset asset = assetId == null ? null : assetMapper.selectById(assetId);
        if (asset == null) {
            throw BusinessException.of(404, "error.gl.fixedAsset.notFound");
        }
        scopeService.assertEntityAccess(asset.getTenantId(), asset.getLegalEntityId());
        // 画面が持った version と照合する（サーバーで読み直した値同士では、古い画面の
        // 全項目上書きで他人の変更を消せてしまう）。台帳と同じく未送信は互換で通す。
        if (request.getVersion() != null && !Objects.equals(asset.getVersion(), request.getVersion())) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        String group = blankToNull(request.getEltSubmissionGroupCode());
        String office = blankToNull(request.getEltSubmissionOfficeCode());
        String owner = blankToNull(request.getEltOwnerCode());
        validateSubmission(group, office, owner);
        validateReportOverride(request.getEltReportFlag(), request.getEltReportReason());
        GlFixedAsset before = new GlFixedAsset();
        BeanUtils.copyProperties(asset, before);
        int updated = assetMapper.update(null, new UpdateWrapper<GlFixedAsset>()
                .eq("id", asset.getId())
                .eq("tenant_id", tenantId)
                .eq("legal_entity_id", asset.getLegalEntityId())
                .eq("version", asset.getVersion())
                .set("elt_depreciable_type", request.getEltDepreciableType())
                .set("elt_submission_group_code", group)
                .set("elt_submission_office_code", office)
                .set("elt_submission_name", blankToNull(request.getEltSubmissionName()))
                .set("elt_report_flag", request.getEltReportFlag())
                .set("elt_report_reason", blankToNull(request.getEltReportReason()))
                .set("elt_quantity", request.getEltQuantity())
                .set("elt_owner_code", owner)
                .set("updated_by", scopeService.currentUserId())
                .set("updated_at", LocalDateTime.now(clock))
                .set("version", asset.getVersion() + 1));
        if (updated != 1) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        GlFixedAsset after = assetMapper.selectById(asset.getId());
        if (historyRecorder != null && historyRecorder.isActive()) {
            historyRecorder.fixedAsset(before, after);
        }
        return view(after, decision(after));
    }

    // ---------------------------------------------------------------- 内部

    /**
     * 前回までの保有（資産×提出先）。申告年度が当年より前の記録を、提出先・年度ごとに最新のものだけ使い、
     * 年度の古い順に増減を積み上げる（同じ提出先で減少を先に、増加を後に適用する）。
     * 減少はその提出先の保有だけを消し、増加はその提出先の保有だけを置く。提出先を移って
     * 移った先の増加だけを出した資産は、移る前の提出先の保有が残り、翌年も減少が出る。
     */
    private Map<HoldingKey, Snapshot> previousHoldings(String tenantId, Long entityId, int reportYear) {
        List<EltaxAssetExport> exports = exportMapper.selectList(new LambdaQueryWrapper<EltaxAssetExport>()
                .eq(EltaxAssetExport::getTenantId, tenantId)
                .eq(EltaxAssetExport::getLegalEntityId, entityId)
                .lt(EltaxAssetExport::getReportYear, reportYear)
                .orderByAsc(EltaxAssetExport::getReportYear)
                .orderByAsc(EltaxAssetExport::getId));
        Map<String, EltaxAssetExport> latest = new LinkedHashMap<>();
        for (EltaxAssetExport e : exports) {
            latest.put(e.getReportYear() + ":" + e.getSubmissionGroupCode() + ":" + e.getSubmissionOfficeCode(), e);
        }
        List<EltaxAssetExport> ordered = new ArrayList<>(latest.values());
        ordered.sort(Comparator.comparing(EltaxAssetExport::getReportYear)
                .thenComparing(EltaxAssetExport::getSubmissionGroupCode)
                .thenComparing(EltaxAssetExport::getSubmissionOfficeCode));
        Map<HoldingKey, Snapshot> holdings = new LinkedHashMap<>();
        for (EltaxAssetExport e : ordered) {
            List<EltaxAssetExportLine> lines = lineMapper.selectList(
                    new LambdaQueryWrapper<EltaxAssetExportLine>()
                            .eq(EltaxAssetExportLine::getExportId, e.getId())
                            .eq(EltaxAssetExportLine::getTenantId, tenantId)
                            .eq(EltaxAssetExportLine::getLegalEntityId, entityId)
                            .orderByAsc(EltaxAssetExportLine::getId));
            for (EltaxAssetExportLine line : lines) {
                if (line.getChangeType() == EltaxAssetExportLine.CHANGE_DECREASE) {
                    // その提出先の保有だけを外す。別の提出先の保有（移った先の増加など）は残す。
                    holdings.remove(new HoldingKey(line.getAssetId(),
                            e.getSubmissionGroupCode(), e.getSubmissionOfficeCode()));
                }
            }
            for (EltaxAssetExportLine line : lines) {
                if (line.getChangeType() == EltaxAssetExportLine.CHANGE_INCREASE) {
                    holdings.put(new HoldingKey(line.getAssetId(),
                                    e.getSubmissionGroupCode(), e.getSubmissionOfficeCode()),
                            new Snapshot(line.getAssetId(), line.getAssetCode(),
                                    line.getAssetName(), line.getDepreciableType(), line.getQuantity(),
                                    line.getAcquisitionDate(), line.getAcquisitionCost(),
                                    line.getUsefulLifeYears(),
                                    e.getSubmissionGroupCode(), e.getSubmissionOfficeCode()));
                }
            }
        }
        return holdings;
    }

    private EltaxAssetExport lastExport(String tenantId, Long entityId, int year, GroupKey key) {
        if (key.groupCode() == null || key.officeCode() == null) {
            return null;
        }
        return exportMapper.selectOne(new LambdaQueryWrapper<EltaxAssetExport>()
                .eq(EltaxAssetExport::getTenantId, tenantId)
                .eq(EltaxAssetExport::getLegalEntityId, entityId)
                .eq(EltaxAssetExport::getReportYear, year)
                .eq(EltaxAssetExport::getSubmissionGroupCode, key.groupCode())
                .eq(EltaxAssetExport::getSubmissionOfficeCode, key.officeCode())
                .orderByDesc(EltaxAssetExport::getId)
                .last("LIMIT 1"));
    }

    private Integer previousYear(String tenantId, Long entityId, int year, GroupKey key) {
        if (key.groupCode() == null || key.officeCode() == null) {
            return null;
        }
        EltaxAssetExport e = exportMapper.selectOne(new LambdaQueryWrapper<EltaxAssetExport>()
                .eq(EltaxAssetExport::getTenantId, tenantId)
                .eq(EltaxAssetExport::getLegalEntityId, entityId)
                .lt(EltaxAssetExport::getReportYear, year)
                .eq(EltaxAssetExport::getSubmissionGroupCode, key.groupCode())
                .eq(EltaxAssetExport::getSubmissionOfficeCode, key.officeCode())
                .orderByDesc(EltaxAssetExport::getReportYear)
                .orderByDesc(EltaxAssetExport::getId)
                .last("LIMIT 1"));
        return e == null ? null : e.getReportYear();
    }

    private String ownerCode(List<GlFixedAsset> held, String tenantId, Long entityId, int year,
                             GroupKey key, List<Issue> issues) {
        List<String> owners = held.stream().map(a -> blankToNull(a.getEltOwnerCode()))
                .filter(Objects::nonNull).distinct().toList();
        if (owners.size() > 1) {
            issues.add(new Issue("OWNER_MISMATCH",
                    MessageUtils.getMessage("gl.eltax.asset.issue.OWNER_MISMATCH"), null, null));
            return owners.get(0);
        }
        if (owners.size() == 1) {
            return owners.get(0);
        }
        EltaxAssetExport last = lastExport(tenantId, entityId, year, key);
        if (last != null && last.getOwnerCode() != null) {
            return last.getOwnerCode();
        }
        Integer prev = previousYear(tenantId, entityId, year, key);
        if (prev != null) {
            EltaxAssetExport e = lastExport(tenantId, entityId, prev, key);
            if (e != null) {
                return e.getOwnerCode();
            }
        }
        return null;
    }

    private Row row(Snapshot s, int changeType, Integer changeReason, String reasonCode, LocalDate jan1) {
        List<Issue> issues = new ArrayList<>();
        boolean increase = changeType == EltaxAssetExportLine.CHANGE_INCREASE;
        if (s.assetCode() == null || !isHalfWidth(s.assetCode(), 20)) {
            issues.add(issue("ASSET_CODE_INVALID", s));
        }
        String fullName = EtaxText.fullWidth(s.name());
        if (fullName.isBlank()) {
            issues.add(issue("NAME_MISSING", s));
        } else if (EtaxText.length(fullName) > 30) {
            issues.add(new Issue("NAME_TOO_LONG",
                    MessageUtils.getMessage("gl.eltax.asset.issue.NAME_TOO_LONG",
                            s.assetCode(), EtaxText.length(fullName)), s.assetId(), s.assetCode()));
        }
        List<String> unusable = EtaxText.unusable(fullName);
        if (!unusable.isEmpty()) {
            issues.add(new Issue("NAME_CHAR",
                    MessageUtils.getMessage("gl.eltax.asset.issue.NAME_CHAR",
                            s.assetCode(), String.join("", unusable)), s.assetId(), s.assetCode()));
        }
        if (s.quantity() == null || s.quantity() < 1 || s.quantity() > 999) {
            issues.add(issue("QUANTITY_INVALID", s));
        }
        // 種類（列19）は増減どちらも必須。取得年月・取得価額・耐用年数は増加で必須で、
        // 減少でも写しを書くため、入っている値は同じ形で確かめる
        // （円未満の端数を黙って切り捨てたり、元号の年が負のまま出したりしない）。
        if (s.depreciableType() == null || s.depreciableType() < 1 || s.depreciableType() > 6) {
            issues.add(issue("TYPE_MISSING", s));
        }
        if (s.acquisitionDate() == null) {
            if (increase) {
                issues.add(issue("ACQUISITION_DATE_MISSING", s));
            }
        } else {
            if (increase && s.acquisitionDate().isAfter(jan1)) {
                issues.add(issue("ACQUISITION_AFTER_JAN1", s));
            }
            int eraYear = era(s.acquisitionDate())[1];
            if (eraYear < 1 || eraYear > 99) {
                issues.add(issue("ACQUISITION_DATE_INVALID", s));
            }
        }
        if (s.acquisitionCost() == null || s.acquisitionCost().signum() <= 0) {
            if (increase || s.acquisitionCost() != null) {
                issues.add(issue("COST_INVALID", s));
            }
        } else {
            if (s.acquisitionCost().stripTrailingZeros().scale() > 0) {
                issues.add(issue("COST_NOT_INTEGER", s));
            }
            if (s.acquisitionCost().setScale(0, java.math.RoundingMode.DOWN)
                    .toPlainString().length() > 14) {
                issues.add(issue("COST_TOO_LONG", s));
            }
        }
        if (s.usefulLifeYears() == null || s.usefulLifeYears() < 2 || s.usefulLifeYears() > 99) {
            if (increase || s.usefulLifeYears() != null) {
                issues.add(issue("USEFUL_LIFE_INVALID", s));
            }
        }
        if (!increase && (changeReason == null || changeReason < 1 || changeReason > 4)) {
            issues.add(issue("CHANGE_REASON_INVALID", s));
        }
        return new Row(s.assetId(), s.assetCode(), s.name(), changeType, changeReason, reasonCode,
                MessageUtils.getMessage("gl.eltax.asset.change." + reasonCode),
                s.depreciableType(), s.quantity(), s.acquisitionDate(), s.acquisitionCost(),
                s.usefulLifeYears(), issues);
    }

    private static Snapshot snapshot(GlFixedAsset a, GroupKey key) {
        return new Snapshot(a.getId(), a.getAssetCode(), a.getName(), depreciableType(a),
                a.getEltQuantity() == null ? 1 : a.getEltQuantity(),
                a.getAcquisitionDate(), a.getAcquisitionCost(), a.getUsefulLifeYears(),
                key.groupCode(), key.officeCode());
    }

    private AssetView view(GlFixedAsset a, Decision d) {
        String reason = "OVERRIDE".equals(d.reasonCode()) && a.getEltReportReason() != null
                && !a.getEltReportReason().isBlank()
                ? a.getEltReportReason()
                : MessageUtils.getMessage("gl.eltax.asset.reason." + d.reasonCode());
        return new AssetView(a.getId(), a.getAssetCode(), a.getName(), a.getAssetKind(), a.getAssetCategory(),
                a.getDepreciationTreatment(), a.getStatus(), d.report(), d.reasonCode(), reason,
                depreciableType(a), blankToNull(a.getEltSubmissionGroupCode()),
                blankToNull(a.getEltSubmissionOfficeCode()), a.getEltSubmissionName(),
                a.getEltReportFlag(), a.getEltReportReason(),
                a.getEltQuantity() == null ? 1 : a.getEltQuantity(), blankToNull(a.getEltOwnerCode()),
                a.getAcquisitionDate(), a.getInServiceDate(), a.getDisposalDate(),
                a.getAcquisitionCost(), a.getUsefulLifeYears(), a.getVersion());
    }

    private Issue issue(String code, GlFixedAsset a) {
        return new Issue(code, MessageUtils.getMessage("gl.eltax.asset.issue." + code, a.getAssetCode()),
                a.getId(), a.getAssetCode());
    }

    private Issue issue(String code, Snapshot s) {
        return new Issue(code, MessageUtils.getMessage("gl.eltax.asset.issue." + code, s.assetCode()),
                s.assetId(), s.assetCode());
    }

    private static String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private int requireYear(Integer year) {
        int y = year == null ? LocalDate.now(clock).getYear() : year;
        if (y < 2000 || y > 2100) {
            throw BusinessException.of(400, "error.gl.eltax.assetYearInvalid");
        }
        return y;
    }

    /**
     * 提出先・所有者コードの検証（償却資産一覧の編集と固定資産台帳の保存で共通）。
     * 団体コード（5桁）と区・事務所コード（3桁）は両方そろえるか、両方空にする。
     */
    public static void validateSubmission(String groupCode, String officeCode, String ownerCode) {
        String group = blankToNull(groupCode);
        String office = blankToNull(officeCode);
        String owner = blankToNull(ownerCode);
        if ((group != null && !isDigits(group, 5)) || (office != null && !isDigits(office, 3))
                || (group == null) != (office == null)) {
            throw BusinessException.of(400, "error.gl.eltax.assetSubmissionInvalid");
        }
        if (owner != null && !isHalfWidth(owner, 20)) {
            throw BusinessException.of(400, "error.gl.eltax.assetOwnerInvalid");
        }
    }

    /**
     * 申告に出すかどうかの上書き（eltReportFlag）には理由を必ず付ける。
     * 初期値と違う申告は、後から見て理由が分かる形で台帳に残す（#1580）。
     */
    public static void validateReportOverride(Integer reportFlag, String reportReason) {
        if (reportFlag != null && (reportReason == null || reportReason.isBlank())) {
            throw BusinessException.of(400, "error.gl.eltax.assetReportReasonRequired");
        }
    }

    static boolean isDigits(String s, int length) {
        // Character.isDigit は全角数字も通すため、CSVに書く半角数字だけに限る。
        return s != null && s.length() == length && s.chars().allMatch(c -> c >= '0' && c <= '9');
    }

    /** 半角の印字可能文字（カンマ・引用符を除く）で上限以内か。 */
    static boolean isHalfWidth(String s, int max) {
        return s != null && !s.isBlank() && s.length() <= max
                && s.chars().allMatch(c -> c > 0x20 && c <= 0x7E && c != ',' && c != '"');
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
