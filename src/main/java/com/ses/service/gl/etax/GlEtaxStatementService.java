package com.ses.service.gl.etax;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.LikeEscape;
import com.ses.common.util.MessageUtils;
import com.ses.dto.gl.GlEtaxDtos.CodeSearchResult;
import com.ses.dto.gl.GlEtaxDtos.IssueView;
import com.ses.dto.gl.GlEtaxDtos.MappingRow;
import com.ses.dto.gl.GlEtaxDtos.MappingSaveRequest;
import com.ses.dto.gl.GlEtaxDtos.Overview;
import com.ses.dto.gl.GlEtaxDtos.PeriodView;
import com.ses.dto.gl.GlEtaxDtos.RowView;
import com.ses.dto.gl.GlEtaxDtos.StatementCheck;
import com.ses.dto.gl.GlEtaxDtos.StatementRows;
import com.ses.dto.gl.GlYearEndDtos.StatementsBundleView;
import com.ses.entity.IssuerProfile;
import com.ses.entity.gl.GlAccount;
import com.ses.entity.gl.GlEtaxCode;
import com.ses.entity.gl.GlEtaxExport;
import com.ses.entity.gl.GlPeriod;
import com.ses.entity.gl.GlStatement;
import com.ses.mapper.IssuerProfileMapper;
import com.ses.mapper.gl.GlAccountMapper;
import com.ses.mapper.gl.GlEtaxCodeMapper;
import com.ses.mapper.gl.GlEtaxExportMapper;
import com.ses.mapper.gl.GlPeriodMapper;
import com.ses.mapper.gl.GlStatementMapper;
import com.ses.service.gl.GlMasterHistoryService;
import com.ses.service.gl.GlScopeService;
import com.ses.service.gl.GlYearEndService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.BeanUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

/**
 * 財務諸表CSV（HOT010 Ver.3.0）の、科目の対応・検査・出力（AC-13 #1577）。
 *
 * <p>fileは、確定した期の最新の確定版だけから作る。会社名と科目の対応は決算書の版に入っていないため、最初に出した
 * ときの値を出した記録に写し、同じ版からは同じ値で作る。対応を直して作り直すときだけ、今の値を読む。</p>
 */
@Service
@RequiredArgsConstructor
public class GlEtaxStatementService {

    /** 使う勘定科目コード表の版。新しい版を足したら、ここを替える。 */
    public static final String CODE_TABLE_VERSION = "2019";
    /** 勘定科目内訳明細書の対象。HOI020〜HOI120 のうち作らない様式は、残高があるときに知らせるためだけに使う。 */
    public static final Set<String> DETAIL_TYPES = Set.of("HOI010", "HOI020", "HOI030", "HOI040-1", "HOI040-2",
            "HOI050", "HOI060", "HOI070", "HOI080", "HOI090-1", "HOI100-1", "HOI110", "HOI120", "HOI141-1",
            "HOI141-2", "HOI141-3", "HOI150-1", "HOI160-1", "HOI160-2");
    public static final String TARGET_ALL = "ALL";

    private static final int SEARCH_LIMIT = 50;
    private static final int EXPORT_LIMIT = 200;

    /** 出したfile。 */
    public record ExportFile(String fileName, byte[] content) {
    }

    /** 出した記録に写す、決算書の版に入っていない値。 */
    record FrozenInput(String companyName, String tableVersion, Map<String, String> mapping) {
    }

    private record Prepared(StatementsBundleView bundle, FrozenInput input, boolean frozen, boolean changed,
                            EtaxCodeTable table, Hot010Builder.Result result) {
    }

    private final GlScopeService scopeService;
    private final GlYearEndService yearEndService;
    private final GlMasterHistoryService historyService;
    private final GlAccountMapper accountMapper;
    private final GlPeriodMapper periodMapper;
    private final GlStatementMapper statementMapper;
    private final GlEtaxCodeMapper codeMapper;
    private final GlEtaxExportMapper exportMapper;
    private final IssuerProfileMapper issuerProfileMapper;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    public Overview overview(Long legalEntityId) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(legalEntityId);
        List<PeriodView> periods = periodMapper.selectList(new LambdaQueryWrapper<GlPeriod>()
                        .eq(GlPeriod::getTenantId, tenantId)
                        .eq(GlPeriod::getLegalEntityId, entityId)
                        .orderByDesc(GlPeriod::getStartDate))
                .stream().map(p -> {
                    GlStatement s = finalizedStatement(p);
                    return new PeriodView(p.getId(), p.getName(), p.getStartDate(), p.getEndDate(), p.getStatus(),
                            s == null ? null : s.getId(), s == null ? null : s.getVersionNo());
                }).toList();
        List<GlEtaxExport> exports = exportMapper.selectList(new LambdaQueryWrapper<GlEtaxExport>()
                .eq(GlEtaxExport::getTenantId, tenantId)
                .eq(GlEtaxExport::getLegalEntityId, entityId)
                .orderByDesc(GlEtaxExport::getId)
                .last("LIMIT " + EXPORT_LIMIT));
        exports.forEach(e -> e.setInputJson(null));
        return new Overview(periods, exports);
    }

    /** 科目名の一部かコードで探す。 */
    public CodeSearchResult searchCodes(String statementType, String keyword) {
        scopeService.requireTenantId();
        String q = keyword == null ? "" : keyword.trim();
        LambdaQueryWrapper<GlEtaxCode> query = new LambdaQueryWrapper<GlEtaxCode>()
                .eq(GlEtaxCode::getTableVersion, CODE_TABLE_VERSION)
                .in(GlEtaxCode::getStatementType, "PL".equals(statementType) ? List.of("PL")
                        : "BS".equals(statementType) ? List.of("BS") : List.of("BS", "PL"));
        if (!q.isEmpty()) {
            query.and(w -> w.like(GlEtaxCode::getLabel, LikeEscape.escape(q))
                    .or().likeRight(GlEtaxCode::getCode, LikeEscape.escape(q)));
        }
        return new CodeSearchResult(CODE_TABLE_VERSION, codeMapper.selectList(query
                .orderByAsc(GlEtaxCode::getStatementType).orderByAsc(GlEtaxCode::getSortNo)
                .last("LIMIT " + SEARCH_LIMIT)));
    }

    public List<MappingRow> mapping(Long legalEntityId) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(legalEntityId);
        EtaxCodeTable table = loadTable();
        return accounts(tenantId, entityId).stream().map(a -> toRow(a, table)).toList();
    }

    @Transactional(rollbackFor = Exception.class)
    public MappingRow saveMapping(Long accountId, MappingSaveRequest request) {
        String tenantId = scopeService.requireTenantId();
        GlAccount account = accountId == null ? null : accountMapper.selectById(accountId);
        if (account == null) {
            throw BusinessException.of(404, "error.gl.account.notFound");
        }
        scopeService.assertEntityAccess(account.getTenantId(), account.getLegalEntityId());
        // 古い画面の上書きで他人の対応変更を消さないよう、画面が持った version と照合する。
        if (request.getVersion() != null && !Objects.equals(account.getVersion(), request.getVersion())) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        EtaxCodeTable table = loadTable();
        String code = blankToNull(request.getEtaxAccountCode());
        if (code != null && label(table, code, account.getCategory()) == null) {
            throw BusinessException.of(400, "error.gl.etax.codeInvalid");
        }
        String detail = blankToNull(request.getDetailStatementType());
        if (detail != null && !DETAIL_TYPES.contains(detail)) {
            throw BusinessException.of(400, "error.gl.etax.detailTypeInvalid");
        }
        update(tenantId, account, code, detail);
        return toRow(account, table);
    }

    /** まだ値の無い初期科目にだけ、初期値を入れる。人が入れた値は変えない。 */
    @Transactional(rollbackFor = Exception.class)
    public int applyDefaults(Long legalEntityId) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(legalEntityId);
        int count = 0;
        for (GlAccount account : accounts(tenantId, entityId)) {
            boolean untouched = account.getEtaxAccountCode() == null && account.getDetailStatementType() == null;
            String code = GlEtaxDefaults.ACCOUNT_CODES.get(account.getCode());
            if (untouched && code != null) {
                update(tenantId, account, code, GlEtaxDefaults.DETAIL_TYPES.get(account.getCode()));
                count++;
            }
        }
        return count;
    }

    private void update(String tenantId, GlAccount account, String code, String detail) {
        if (Objects.equals(account.getEtaxAccountCode(), code)
                && Objects.equals(account.getDetailStatementType(), detail)) {
            return;
        }
        GlAccount before = new GlAccount();
        BeanUtils.copyProperties(account, before);
        account.setEtaxAccountCode(code);
        account.setDetailStatementType(detail);
        account.setUpdatedBy(scopeService.currentUserId());
        if (accountMapper.updateById(account) != 1) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        historyService.record(tenantId, account.getLegalEntityId(), "ACCOUNT", account.getId(), "UPDATE", before,
                account, scopeService.currentUserId(), scopeService.currentUserName(), "電子申告の科目の対応");
    }

    /** 作る前の検査。確定前の版でも、直す所を先に見られる。 */
    public StatementCheck check(Long statementId, boolean renew) {
        Prepared p = prepare(statementId, renew);
        List<EtaxIssue> issues = p.result().issues();
        if (issues.isEmpty()) {
            issues = verify(p, List.of(Hot010.Type.values()), write(p, List.of(Hot010.Type.values())));
        }
        StatementsBundleView b = p.bundle();
        return new StatementCheck(b.getStatementId(), b.getVersionNo(), b.getStatementStatus(),
                p.result().companyName(), p.frozen(), p.changed(), issues.isEmpty() && isLatestFinalized(b),
                views(issues), p.result().statements().stream().map(s -> new StatementRows(s.type().name(),
                        s.type().title, s.rows().stream().map(r -> new RowView(r.name(), r.value(), r.kind(),
                                r.level(), r.code())).toList())).toList());
    }

    /**
     * 出力する。直す所が1つでもあれば出さない。
     *
     * @param target BS / PL / SS / NT / ALL
     * @param renew 前に出したときの値ではなく、今の会社名と対応で作り直すか
     */
    @Transactional(rollbackFor = Exception.class)
    public ExportFile export(Long statementId, String target, boolean renew) {
        List<Hot010.Type> types = types(target);
        Prepared p = prepare(statementId, renew);
        StatementsBundleView b = p.bundle();
        if (!isLatestFinalized(b)) {
            throw BusinessException.of(409, "error.gl.etax.notFinalized");
        }
        if (!p.result().issues().isEmpty()) {
            throw BusinessException.of(409, "error.gl.etax.hasIssues", p.result().issues().size());
        }
        byte[] file = write(p, types);
        List<EtaxIssue> found = verify(p, types, file);
        if (!found.isEmpty()) {
            throw BusinessException.of(409, "error.gl.etax.hasIssues", found.size());
        }
        GlEtaxExport row = new GlEtaxExport();
        row.setTenantId(scopeService.requireTenantId());
        row.setLegalEntityId(b.getLegalEntityId());
        row.setPeriodId(b.getPeriodId());
        row.setStatementId(b.getStatementId());
        row.setExportKind(GlEtaxExport.KIND_STATEMENT);
        row.setTargetCode(types.size() == 1 ? types.get(0).name() : TARGET_ALL);
        row.setFormatVersion(Hot010.FORMAT);
        row.setFileName(Hot010.fileName(types));
        row.setFileSha256(sha256(file));
        row.setFileSize((long) file.length);
        row.setInputJson(toJson(p.input()));
        row.setExportedBy(scopeService.currentUserId());
        row.setExportedByName(scopeService.currentUserName());
        row.setExportedAt(LocalDateTime.now(clock));
        exportMapper.insert(row);
        return new ExportFile(row.getFileName(), file);
    }

    private static List<Hot010.Type> types(String target) {
        if (target == null || TARGET_ALL.equals(target)) {
            return List.of(Hot010.Type.values());
        }
        return Arrays.stream(Hot010.Type.values()).filter(t -> t.name().equals(target)).findFirst().map(List::of)
                .orElseThrow(() -> BusinessException.of(400, "error.gl.etax.targetInvalid"));
    }

    private static byte[] write(Prepared p, List<Hot010.Type> types) {
        return Hot010.write(p.result().companyName(), p.bundle().getStartDate().toString(),
                p.bundle().getEndDate().toString(),
                p.result().statements().stream().filter(s -> types.contains(s.type())).toList());
    }

    /** 出来たfileを読み直して、レイアウトの決まりと決算書の数字に合うかを確かめる。 */
    private static List<EtaxIssue> verify(Prepared p, List<Hot010.Type> types, byte[] file) {
        Hot010Reader.Parsed parsed = Hot010Reader.read(file, p.table());
        List<EtaxIssue> issues = new ArrayList<>(parsed.issues());
        if (parsed.statements().size() != types.size()) {
            issues.add(EtaxIssue.of(EtaxIssue.Code.FILE_HEADER, 1));
        }
        issues.addAll(Hot010Reader.compare(parsed, p.bundle()));
        return issues;
    }

    private Prepared prepare(Long statementId, boolean renew) {
        // 法人の範囲は getStatementVersion が確かめる
        StatementsBundleView bundle = yearEndService.getStatementVersion(statementId);
        String tenantId = scopeService.requireTenantId();
        FrozenInput current = new FrozenInput(companyName(bundle.getLegalEntityId()), CODE_TABLE_VERSION,
                currentMapping(tenantId, bundle.getLegalEntityId()));
        FrozenInput stored = storedInput(tenantId, statementId);
        boolean frozen = stored != null && !renew;
        FrozenInput input = frozen ? stored : current;
        EtaxCodeTable table = loadTable(input.tableVersion());
        return new Prepared(bundle, input, frozen, stored != null && !stored.equals(current), table,
                Hot010Builder.build(table, input.companyName(), input.mapping(), bundle));
    }

    private FrozenInput storedInput(String tenantId, Long statementId) {
        GlEtaxExport last = exportMapper.selectOne(new LambdaQueryWrapper<GlEtaxExport>()
                .eq(GlEtaxExport::getTenantId, tenantId)
                .eq(GlEtaxExport::getStatementId, statementId)
                .eq(GlEtaxExport::getExportKind, GlEtaxExport.KIND_STATEMENT)
                .orderByDesc(GlEtaxExport::getId)
                .last("LIMIT 1"));
        if (last == null) {
            return null;
        }
        try {
            return objectMapper.readValue(last.getInputJson(), FrozenInput.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("電子申告の出した記録を読めませんでした: id=" + last.getId(), e);
        }
    }

    private Map<String, String> currentMapping(String tenantId, Long entityId) {
        Map<String, String> result = new TreeMap<>();
        accounts(tenantId, entityId).forEach(a -> {
            if (a.getEtaxAccountCode() != null) {
                result.put(a.getCode(), a.getEtaxAccountCode());
            }
        });
        return result;
    }

    /** 請求書などと同じ、発行者情報の正式名称。 */
    private String companyName(Long legalEntityId) {
        IssuerProfile profile = issuerProfileMapper.selectOne(new LambdaQueryWrapper<IssuerProfile>()
                .eq(IssuerProfile::getLegalEntityId, legalEntityId).last("LIMIT 1"));
        return profile == null || profile.getLegalName() == null ? "" : profile.getLegalName().strip();
    }

    /** 期を確定したままの、最新の確定版か。 */
    boolean isLatestFinalized(StatementsBundleView b) {
        GlPeriod period = periodMapper.selectById(b.getPeriodId());
        GlStatement latest = period == null ? null : finalizedStatement(period);
        return latest != null && latest.getId().equals(b.getStatementId());
    }

    /** 確定している期の、最新の確定版。確定していなければ null。 */
    GlStatement finalizedStatement(GlPeriod period) {
        if (!"FINALIZED".equals(period.getStatus())) {
            return null;
        }
        return statementMapper.selectOne(new LambdaQueryWrapper<GlStatement>()
                .eq(GlStatement::getTenantId, period.getTenantId())
                .eq(GlStatement::getPeriodId, period.getId())
                .eq(GlStatement::getStatementStatus, "FINALIZED")
                .orderByDesc(GlStatement::getVersionNo)
                .last("LIMIT 1"));
    }

    static List<IssueView> views(List<EtaxIssue> issues) {
        return issues.stream().map(i -> new IssueView(i.code().name(),
                MessageUtils.getMessage(i.messageKey(), i.args().stream().map(String::valueOf).toArray()))).toList();
    }

    private List<GlAccount> accounts(String tenantId, Long entityId) {
        return accountMapper.selectList(new LambdaQueryWrapper<GlAccount>()
                .eq(GlAccount::getTenantId, tenantId)
                .eq(GlAccount::getLegalEntityId, entityId)
                .orderByAsc(GlAccount::getSortOrder)
                .orderByAsc(GlAccount::getCode));
    }

    private EtaxCodeTable loadTable() {
        return loadTable(CODE_TABLE_VERSION);
    }

    private EtaxCodeTable loadTable(String version) {
        EtaxCodeTable table = new EtaxCodeTable(version, codeMapper.selectList(new LambdaQueryWrapper<GlEtaxCode>()
                .eq(GlEtaxCode::getTableVersion, version)));
        if (table.isEmpty()) {
            throw new IllegalStateException("勘定科目コード表が入っていません: " + version);
        }
        return table;
    }

    private static MappingRow toRow(GlAccount a, EtaxCodeTable table) {
        String label = a.getEtaxAccountCode() == null ? null
                : label(table, a.getEtaxAccountCode(), a.getCategory());
        return new MappingRow(a.getId(), a.getCode(), a.getName(), a.getDisplaySection(), a.getEtaxAccountCode(),
                label, a.getDetailStatementType(), label != null, a.getVersion());
    }

    /** 科目の種類に合う表にあるコードの科目名。枝番は「（枝番）」を付ける。無ければ null。 */
    private static String label(EtaxCodeTable table, String code, String category) {
        EtaxCodeTable.Parsed parsed = EtaxCodeTable.parse(code);
        boolean pl = "REVENUE".equals(category) || "EXPENSE".equals(category);
        GlEtaxCode row = parsed == null ? null : table.find(pl ? "PL" : "BS", parsed.base());
        if (row == null || (row.title() && parsed.branch() == null)) {
            return null;
        }
        return parsed.branch() == null ? row.getLabel() : row.getLabel() + " -" + parsed.branch();
    }

    static String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
