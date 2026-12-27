package com.ses.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.ses.common.constant.NotificationLinks;
import com.ses.common.constant.StatusConstants;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.SecurityUtils;
import com.ses.dto.dispatch.DispatchMarginDtos;
import com.ses.entity.Contract;
import com.ses.entity.DispatchMarginPublication;
import com.ses.entity.DispatchMarginSnapshot;
import com.ses.entity.DispatchOffice;
import com.ses.entity.DispatchWageMonthly;
import com.ses.entity.Engineer;
import com.ses.entity.LaborAgreement;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.DispatchAnnualReportQueryMapper;
import com.ses.mapper.DispatchMarginPublicationMapper;
import com.ses.mapper.DispatchMarginQueryMapper;
import com.ses.mapper.DispatchMarginSnapshotMapper;
import com.ses.mapper.DispatchOfficeMapper;
import com.ses.mapper.DispatchWageMonthlyMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.entity.SysUser;
import com.ses.mapper.LaborAgreementMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.AuditLogService;
import com.ses.service.DispatchMarginService;
import com.ses.service.NotificationService;
import com.ses.service.SystemConfigService;
import com.ses.service.compliance.ComplianceTenantResolver;
import com.ses.service.dispatch.DispatchFiscalYear;
import com.ses.service.dispatch.DispatchMarginCalculator;
import com.ses.service.dispatch.DispatchWorkMonthCoverage;
import com.ses.service.security.DataScopeService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * マージン率等の情報提供の実装（#1027）。
 *
 * <p>権限: 管理者とHRだけ。menu・action権限の層と重ねてserviceでもroleを確かめる。
 * 賃金の一覧と取込は監査ログに残すが、金額はログに書かない。</p>
 *
 * <p>料金の平均額は初期値を税込みとし、税抜き前提の {@code billing_amount} を
 * 設定の税率で換算する（事業報告書は税込み。税込・税抜の扱いは確認点のため
 * {@code dispatch.margin.fee-tax-included} / {@code fee-tax-rate-percent} で変えられる）。
 * 画面と出力には税込・税抜の別を明記する。</p>
 *
 * <p>賃金の母集団: 契約を指定した行はその契約が対象事業所の派遣契約のときだけ、
 * 契約を指定しない行は同じ月にその事業所で確定済みの派遣実績がある人だけ。
 * 賞与など実績の無い月に払った分は契約を指定して入れる。自動で按分しない。</p>
 */
@Service
@RequiredArgsConstructor
public class DispatchMarginServiceImpl implements DispatchMarginService {

    static final String CONFIG_FEE_TAX_INCLUDED = "dispatch.margin.fee-tax-included";
    static final String CONFIG_FEE_TAX_RATE = "dispatch.margin.fee-tax-rate-percent";
    static final String CONFIG_DEADLINE_MONTHS = "dispatch.margin.deadline-months";

    private static final String CONTRACT_TYPE_DISPATCH = "派遣";
    /** 賃金CSVの上限（画面の案内と合わせる。超えたら理由を出して止め、500にしない #1108）。 */
    static final int WAGE_CSV_MAX_BYTES = 2 * 1024 * 1024;
    /** 備考の上限。手入力（DTOの@Size・画面のmaxlength）と同じ2000文字。 */
    static final int WAGE_NOTE_MAX_CHARS = 2000;
    /** 日本語版Excelの「CSV（コンマ区切り）」はMS932（Shift_JIS系）で保存される（#1107）。 */
    private static final Charset WAGE_CSV_SHIFT_JIS = Charset.forName("MS932");
    /** 実績行が無い月の状態の表示。 */
    private static final String RECORD_NOT_CREATED = "未作成";
    private static final DateTimeFormatter CONFIRMED_AT_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final DispatchWageMonthlyMapper wageMapper;
    private final DispatchMarginSnapshotMapper snapshotMapper;
    private final DispatchMarginPublicationMapper publicationMapper;
    private final DispatchMarginQueryMapper queryMapper;
    private final DispatchAnnualReportQueryMapper contractQueryMapper;
    private final DispatchOfficeMapper officeMapper;
    private final EngineerMapper engineerMapper;
    private final ContractMapper contractMapper;
    private final LaborAgreementMapper laborAgreementMapper;
    private final SysUserMapper sysUserMapper;
    private final ComplianceTenantResolver tenantResolver;
    private final SystemConfigService systemConfigService;
    private final AuditLogService auditLogService;
    private final NotificationService notificationService;
    private final DataScopeService dataScopeService;
    private final Clock clock;

    /** 月次締めガード（#1143）。未配線の単体テストでは判定を省く（本番では配線される）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.MonthlyClosingService monthlyClosingService;

    /** 締め済み月の賃金月次変更を標準文言で止める（#1143。マージン率の元数字を守る）。 */
    private void assertMonthOpenForUpdate(String targetMonth) {
        if (monthlyClosingService != null && StringUtils.hasText(targetMonth)) {
            monthlyClosingService.assertOpenForUpdate(targetMonth.trim());
        }
    }

    // ---------------------------------------------------------------- 賃金月次

    @Override
    public List<DispatchMarginDtos.WageDto> listWages(String targetMonth, Long engineerId) {
        assertAdminOrHr();
        List<DispatchMarginDtos.WageDto> wages = wageMapper.selectWages(
                tenantId(), StringUtils.hasText(targetMonth) ? targetMonth.trim() : null, engineerId);
        // 賃金の一覧は監査ログに残す。金額は書かない（件数だけ）。
        auditLogService.record(SecurityUtils.currentUsername(), "GET",
                "/api/dispatch-management/margin/wages?rows=" + wages.size(), 200);
        return wages;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public DispatchMarginDtos.WageDto createWage(DispatchMarginDtos.WageSaveRequest request) {
        assertAdminOrHr();
        // 同じ要員の登録を直列にする。後の重複確認が先に終わった登録を見落とさないよう、
        // 他の読取りより先に要員行をlockする（#1120）。
        engineerMapper.selectByIdForUpdate(request.getEngineerId());
        assertMonthOpenForUpdate(request.getTargetMonth());
        validateWageTarget(request.getEngineerId(), request.getContractId());
        assertNoDuplicateWage(null, request);
        DispatchWageMonthly wage = new DispatchWageMonthly();
        wage.setTenantId(tenantId());
        applyWageRequest(wage, request);
        wage.setSource(DispatchWageMonthly.SOURCE_MANUAL);
        wage.setImportKey(null);
        wage.setVersion(0);
        wageMapper.insert(wage);
        return toWageDto(wage);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public DispatchMarginDtos.WageDto updateWage(Long id, DispatchMarginDtos.WageSaveRequest request) {
        assertAdminOrHr();
        engineerMapper.selectByIdForUpdate(request.getEngineerId());
        DispatchWageMonthly wage = requireWage(id);
        // 変更前・変更後のどちらの月が締め済みでも止める（月を移す編集で逃げられない）。
        assertMonthOpenForUpdate(wage.getTargetMonth());
        assertMonthOpenForUpdate(request.getTargetMonth());
        if (request.getVersion() == null || !request.getVersion().equals(wage.getVersion())) {
            throw BusinessException.of(409, "dispatchMargin.error.versionConflict");
        }
        validateWageTarget(request.getEngineerId(), request.getContractId());
        assertNoDuplicateWage(wage.getId(), request);
        applyWageRequest(wage, request);
        // 手で直した行はCSVの自然キーから外す（再取込で上書きされないようにする）。
        wage.setImportKey(null);
        if (wageMapper.updateById(wage) == 0) {
            throw BusinessException.of(409, "dispatchMargin.error.versionConflict");
        }
        return toWageDto(wageMapper.selectById(wage.getId()));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteWage(Long id) {
        assertAdminOrHr();
        DispatchWageMonthly wage = requireWage(id);
        assertMonthOpenForUpdate(wage.getTargetMonth());
        // 論理削除した行が自然キーを持ち続けると、同じ行をCSVで入れ直せない。
        wageMapper.update(null, new LambdaUpdateWrapper<DispatchWageMonthly>()
                .eq(DispatchWageMonthly::getTenantId, tenantId())
                .eq(DispatchWageMonthly::getId, wage.getId())
                .set(DispatchWageMonthly::getImportKey, null));
        wageMapper.deleteById(wage.getId());
    }

    @Override
    public String wageCsvTemplate() {
        assertAdminOrHr();
        // 見本（#1109）。見出しは日本語で、先頭に要員の名前の列を置く（確認用。空欄でもよい）。
        // 2行目は書き方の例で、要員・要員ID・契約IDは実際の値に置き換える。
        // 賞与は支払った月に入れ、派遣の分だけを入れる（自動で按分しない）。
        // 有給休暇は賃金と時間の両方を入れる。通勤手当の扱いは確認中（#1522）。見出しは変えない。
        // BOM付きUTF-8にして、Excelで開いても日本語の見出しが化けないようにする。
        return "\uFEFF要員,要員ID,契約ID（任意）,対象月,賃金の総額（円）,対象の労働時間（時間）,備考\n"
                + "見本 太郎,1,,2026-04,300000,160,見本（この行は消して入力してください。賞与は支払月・派遣の分だけ。"
                + "有給休暇は賃金と時間の両方を入れる。通勤手当を含めるかは社労士か労働局に確認）\n";
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public DispatchMarginDtos.CsvImportResult importWagesCsv(byte[] content) {
        assertAdminOrHr();
        DispatchMarginDtos.CsvImportResult result = new DispatchMarginDtos.CsvImportResult();
        List<ParsedWageRow> rows = parseWageCsv(content, result);
        if (!result.getErrors().isEmpty()) {
            // 1行でも誤りがあれば全部入れない。
            result.setSuccess(false);
            auditImport(0, result.getErrors().size());
            return result;
        }
        // 締め済み月を含む取込は、1行も入れずに標準文言で止める（#1143）。
        rows.stream().map(ParsedWageRow::targetMonth).distinct().sorted()
                .forEach(this::assertMonthOpenForUpdate);
        int inserted = 0;
        int updated = 0;
        int unchanged = 0;
        for (ParsedWageRow row : rows) {
            String importKey = importKey(row.engineerId(), row.contractId(), row.targetMonth());
            DispatchWageMonthly existing = wageMapper.selectOne(
                    new LambdaQueryWrapper<DispatchWageMonthly>()
                            .eq(DispatchWageMonthly::getTenantId, tenantId())
                            .eq(DispatchWageMonthly::getImportKey, importKey));
            if (existing == null) {
                DispatchWageMonthly wage = new DispatchWageMonthly();
                wage.setTenantId(tenantId());
                wage.setEngineerId(row.engineerId());
                wage.setContractId(row.contractId());
                wage.setTargetMonth(row.targetMonth());
                wage.setWageAmount(row.wageAmount());
                wage.setLaborHours(row.laborHours());
                wage.setSource(DispatchWageMonthly.SOURCE_CSV);
                wage.setNote(row.note());
                wage.setImportKey(importKey);
                wage.setVersion(0);
                wageMapper.insert(wage);
                inserted++;
            } else if (sameWage(existing, row)) {
                // 同じファイルの再取込。2倍にしない。
                unchanged++;
            } else {
                existing.setWageAmount(row.wageAmount());
                existing.setLaborHours(row.laborHours());
                existing.setNote(row.note());
                wageMapper.updateById(existing);
                updated++;
            }
        }
        result.setSuccess(true);
        result.setInserted(inserted);
        result.setUpdated(updated);
        result.setUnchanged(unchanged);
        auditImport(rows.size(), 0);
        return result;
    }

    private void auditImport(int rows, int errors) {
        // 取込は監査ログに残す。金額は書かない（件数と誤り数だけ）。
        auditLogService.record(SecurityUtils.currentUsername(), "POST",
                "/api/dispatch-management/margin/wages/import?rows=" + rows + "&errors=" + errors, 200);
    }

    private record ParsedWageRow(int line, Long engineerId, Long contractId, String targetMonth,
                                 BigDecimal wageAmount, BigDecimal laborHours, String note) {
    }

    /** CSVを読み、行ごとの誤りを集める。誤りがあれば呼び出し側で全部入れない。 */
    private List<ParsedWageRow> parseWageCsv(byte[] content, DispatchMarginDtos.CsvImportResult result) {
        List<DispatchMarginDtos.CsvRowError> errors = new ArrayList<>();
        List<ParsedWageRow> rows = new ArrayList<>();
        if (content == null || content.length == 0) {
            errors.add(new DispatchMarginDtos.CsvRowError(0, "ファイルが空です"));
            result.setErrors(errors);
            return rows;
        }
        // #1108: 大きすぎるファイルは、読む前に理由を出して止める（DBの切り捨てで500にしない）。
        if (content.length > WAGE_CSV_MAX_BYTES) {
            errors.add(new DispatchMarginDtos.CsvRowError(0,
                    "ファイルが大きすぎます（2MB以内のCSVを使ってください）"));
            result.setErrors(errors);
            return rows;
        }
        String text = decodeWageCsv(content);
        if (text == null) {
            // #1107: 化けたまま保存しない。読めない文字コードは理由を出して止める。
            errors.add(new DispatchMarginDtos.CsvRowError(0,
                    "文字コードを読み取れませんでした（UTF-8またはShift_JISのCSVを使ってください）"));
            result.setErrors(errors);
            return rows;
        }
        String[] lines = text.split("\\r?\\n", -1);
        Set<String> seenKeys = new HashSet<>();
        Map<String, Integer> columns = null;
        for (int i = 0; i < lines.length; i++) {
            int lineNo = i + 1;
            String line = lines[i].trim();
            if (line.isEmpty()) {
                continue;
            }
            List<String> cols = splitCsvLine(line);
            if (columns == null) {
                columns = wageCsvColumns(cols);
                if (columns == null) {
                    errors.add(new DispatchMarginDtos.CsvRowError(lineNo,
                            "見出し行が正しくありません（見本CSVの見出しを使ってください）"));
                    result.setErrors(errors);
                    return rows;
                }
                continue;
            }
            if (cols.size() > columns.size()) {
                errors.add(new DispatchMarginDtos.CsvRowError(lineNo, "列の数が正しくありません"));
                continue;
            }
            // 末尾の任意列（契約ID・備考など）は省略できる。足りない分は空欄として読む。
            while (cols.size() < columns.size()) {
                cols.add("");
            }
            String engineerName = cell(cols, columns, "engineerName");
            Long engineerId = parseLongOrNull(cell(cols, columns, "engineerId"));
            String contractIdText = cell(cols, columns, "contractId");
            Long contractId = contractIdText.isBlank() ? null : parseLongOrNull(contractIdText);
            String targetMonth = cell(cols, columns, "targetMonth").trim();
            BigDecimal wageAmount = parseDecimalOrNull(cell(cols, columns, "wageAmount"));
            BigDecimal laborHours = parseDecimalOrNull(cell(cols, columns, "laborHours"));
            String noteText = cell(cols, columns, "note");
            String note = StringUtils.hasText(noteText) ? noteText.trim() : null;
            if (engineerId == null) {
                errors.add(new DispatchMarginDtos.CsvRowError(lineNo, "要員IDが正しくありません"));
                continue;
            }
            if (!contractIdText.isBlank() && contractId == null) {
                errors.add(new DispatchMarginDtos.CsvRowError(lineNo, "契約IDが正しくありません"));
                continue;
            }
            if (!targetMonth.matches("\\d{4}-(0[1-9]|1[0-2])")) {
                errors.add(new DispatchMarginDtos.CsvRowError(lineNo, "対象月はYYYY-MMで入力してください"));
                continue;
            }
            // DECIMAL(14,2) / DECIMAL(10,2) を超える値はDBで切り捨て・エラーになる前に行の誤りにする。
            if (wageAmount == null || wageAmount.signum() < 0 || wageAmount.scale() > 2
                    || wageAmount.compareTo(new BigDecimal("999999999999.99")) > 0) {
                errors.add(new DispatchMarginDtos.CsvRowError(lineNo, "賃金の総額が正しくありません"));
                continue;
            }
            if (laborHours == null || laborHours.signum() < 0 || laborHours.scale() > 2
                    || laborHours.compareTo(new BigDecimal("99999999.99")) > 0) {
                errors.add(new DispatchMarginDtos.CsvRowError(lineNo, "対象の労働時間が正しくありません"));
                continue;
            }
            // #1108: 備考が長すぎる行は、行番号と理由を出して止める（TEXT列の切り捨てで500にしない）。
            if (note != null && note.length() > WAGE_NOTE_MAX_CHARS) {
                errors.add(new DispatchMarginDtos.CsvRowError(lineNo,
                        "備考は" + WAGE_NOTE_MAX_CHARS + "文字以内で入力してください（この行は"
                                + note.length() + "文字です）"));
                continue;
            }
            String targetError = wageTargetError(engineerId, contractId, engineerName);
            if (targetError != null) {
                errors.add(new DispatchMarginDtos.CsvRowError(lineNo, targetError));
                continue;
            }
            String key = engineerId + "|" + contractId + "|" + targetMonth;
            if (!seenKeys.add(key)) {
                errors.add(new DispatchMarginDtos.CsvRowError(lineNo,
                        "同じ要員・契約・対象月の行がファイルの中で重なっています"));
                continue;
            }
            // CSVの自然キーを持たない行＝画面で登録・修正した行。足すと2倍になり、上書きすると直した値が消える。
            if (hasManualWage(engineerId, contractId, targetMonth)) {
                errors.add(new DispatchMarginDtos.CsvRowError(lineNo,
                        "同じ要員・契約・対象月の賃金が画面で登録または修正されています"
                                + "（CSVからこの行を除くか、画面の行を削除してから取り込んでください）"));
                continue;
            }
            rows.add(new ParsedWageRow(lineNo, engineerId, contractId, targetMonth,
                    wageAmount, laborHours, note));
        }
        if (columns == null) {
            errors.add(new DispatchMarginDtos.CsvRowError(0, "見出し行がありません"));
        }
        result.setErrors(errors);
        return rows;
    }

    private static String cell(List<String> cols, Map<String, Integer> columns, String key) {
        Integer index = columns.get(key);
        return index == null ? "" : cols.get(index);
    }

    /**
     * 見出し行を列の対応に直す（#1109）。新しい日本語の見出しと、旧い英語の内部名の
     * どちらも受ける。要員の名前の列（要員／要員名）は任意で、無くてもよい。
     * 知らない列・重なった列・必須列の欠けは見出しの誤りとしてnullを返す。
     */
    private static Map<String, Integer> wageCsvColumns(List<String> header) {
        Map<String, String> aliases = Map.ofEntries(
                Map.entry("要員", "engineerName"),
                Map.entry("要員名", "engineerName"),
                Map.entry("engineer_name", "engineerName"),
                Map.entry("engineer", "engineerName"),
                Map.entry("要員ID", "engineerId"),
                Map.entry("engineer_id", "engineerId"),
                Map.entry("契約ID", "contractId"),
                Map.entry("契約ID(任意)", "contractId"),
                Map.entry("contract_id", "contractId"),
                Map.entry("対象月", "targetMonth"),
                Map.entry("target_month", "targetMonth"),
                Map.entry("賃金の総額(円)", "wageAmount"),
                Map.entry("賃金の総額", "wageAmount"),
                Map.entry("wage_amount", "wageAmount"),
                Map.entry("対象の労働時間(時間)", "laborHours"),
                Map.entry("対象の労働時間", "laborHours"),
                Map.entry("labor_hours", "laborHours"),
                Map.entry("備考", "note"),
                Map.entry("note", "note"));
        Map<String, Integer> columns = new HashMap<>();
        for (int i = 0; i < header.size(); i++) {
            // 空白と全角括弧の違いは吸収する（Excelで直した見出しでも読めるように）。
            String name = header.get(i).trim()
                    .replace("（", "(").replace("）", ")")
                    .replaceAll("[\\s　]+", "");
            String key = aliases.get(name);
            if (key == null || columns.putIfAbsent(key, i) != null) {
                return null;
            }
        }
        if (!columns.keySet().containsAll(List.of("engineerId", "targetMonth", "wageAmount", "laborHours"))) {
            return null;
        }
        return columns;
    }

    /**
     * 賃金CSVの文字コードを判定して読む（#1107）。
     * BOM付き・BOM無しのUTF-8を厳密に読み、読めなければShift_JIS（MS932）として厳密に読む。
     * どちらでも読めない、または既に化けた文字（置換文字・NUL）を含む場合はnullを返し、
     * 化けたまま保存しない。置き換えでごまかさないため、両方ともREPORTで読む。
     */
    private static String decodeWageCsv(byte[] content) {
        int offset = content.length >= 3
                && (content[0] & 0xFF) == 0xEF && (content[1] & 0xFF) == 0xBB && (content[2] & 0xFF) == 0xBF
                ? 3 : 0;
        String text = decodeStrict(content, offset, StandardCharsets.UTF_8);
        if (text == null && offset == 0) {
            text = decodeStrict(content, 0, WAGE_CSV_SHIFT_JIS);
        }
        if (text == null || text.indexOf('\uFFFD') >= 0 || text.indexOf('\0') >= 0) {
            return null;
        }
        return text;
    }

    private static String decodeStrict(byte[] content, int offset, Charset charset) {
        try {
            return charset.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(content, offset, content.length - offset))
                    .toString();
        } catch (CharacterCodingException e) {
            return null;
        }
    }

    /** 引用符付きの列に対応する簡易CSV分割（列の中の改行は扱わない）。 */
    static List<String> splitCsvLine(String line) {
        List<String> cols = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean inQuotes = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (inQuotes) {
                if (c == '"') {
                    if (i + 1 < line.length() && line.charAt(i + 1) == '"') {
                        current.append('"');
                        i++;
                    } else {
                        inQuotes = false;
                    }
                } else {
                    current.append(c);
                }
            } else if (c == '"') {
                inQuotes = true;
            } else if (c == ',') {
                cols.add(current.toString());
                current.setLength(0);
            } else {
                current.append(c);
            }
        }
        cols.add(current.toString());
        return cols;
    }

    /**
     * 同じ要員・契約・月の賃金が既にあれば止める。2行になると賃金の平均とマージン率に
     * 2回足される（#1120）。手入力・CSVのどちらで入れた行も対象にする。
     */
    private void assertNoDuplicateWage(Long selfId, DispatchMarginDtos.WageSaveRequest request) {
        LambdaQueryWrapper<DispatchWageMonthly> wrapper = new LambdaQueryWrapper<DispatchWageMonthly>()
                .eq(DispatchWageMonthly::getTenantId, tenantId())
                .eq(DispatchWageMonthly::getEngineerId, request.getEngineerId())
                .eq(DispatchWageMonthly::getTargetMonth, request.getTargetMonth())
                .ne(selfId != null, DispatchWageMonthly::getId, selfId);
        if (request.getContractId() == null) {
            wrapper.isNull(DispatchWageMonthly::getContractId);
        } else {
            wrapper.eq(DispatchWageMonthly::getContractId, request.getContractId());
        }
        Long count = wageMapper.selectCount(wrapper);
        if (count != null && count > 0) {
            throw BusinessException.of(409, "dispatchMargin.error.duplicateWage");
        }
    }

    /** CSV以外で入れた、または画面で直した賃金が同じ要員・契約・月にあるか。 */
    private boolean hasManualWage(Long engineerId, Long contractId, String targetMonth) {
        LambdaQueryWrapper<DispatchWageMonthly> wrapper = new LambdaQueryWrapper<DispatchWageMonthly>()
                .eq(DispatchWageMonthly::getTenantId, tenantId())
                .eq(DispatchWageMonthly::getEngineerId, engineerId)
                .eq(DispatchWageMonthly::getTargetMonth, targetMonth)
                .isNull(DispatchWageMonthly::getImportKey);
        if (contractId == null) {
            wrapper.isNull(DispatchWageMonthly::getContractId);
        } else {
            wrapper.eq(DispatchWageMonthly::getContractId, contractId);
        }
        return wageMapper.selectCount(wrapper) > 0;
    }

    private boolean sameWage(DispatchWageMonthly existing, ParsedWageRow row) {
        return existing.getWageAmount().compareTo(row.wageAmount()) == 0
                && existing.getLaborHours().compareTo(row.laborHours()) == 0
                && java.util.Objects.equals(existing.getNote(), row.note());
    }

    private String importKey(Long engineerId, Long contractId, String targetMonth) {
        return sha256(tenantId() + "|" + engineerId + "|" + (contractId == null ? 0 : contractId)
                + "|" + targetMonth);
    }

    private void applyWageRequest(DispatchWageMonthly wage, DispatchMarginDtos.WageSaveRequest request) {
        wage.setEngineerId(request.getEngineerId());
        wage.setContractId(request.getContractId());
        wage.setTargetMonth(request.getTargetMonth());
        wage.setWageAmount(request.getWageAmount());
        wage.setLaborHours(request.getLaborHours());
        wage.setNote(StringUtils.hasText(request.getNote()) ? request.getNote().trim() : null);
    }

    private void validateWageTarget(Long engineerId, Long contractId) {
        String error = wageTargetError(engineerId, contractId);
        if (error != null) {
            throw new BusinessException(error);
        }
        dataScopeService.assertAllowedEngineer(engineerId);
        if (contractId != null) {
            dataScopeService.assertAllowedContract(contractId);
        }
    }

    private String wageTargetError(Long engineerId, Long contractId) {
        return wageTargetError(engineerId, contractId, null);
    }

    /**
     * 要員・契約の存在と組み合わせの確認。問題なければnull。
     * CSVの要員の名前の列（#1109）は確認用で、書いてあれば要員IDの要員と合うか確かめる
     * （空欄はそのまま受ける。IDの打ち間違いを名前で気づけるようにするため）。
     */
    private String wageTargetError(Long engineerId, Long contractId, String engineerName) {
        Engineer engineer = engineerMapper.selectOne(new LambdaQueryWrapper<Engineer>()
                .eq(Engineer::getTenantId, tenantId()).eq(Engineer::getId, engineerId));
        if (engineer == null) {
            return "要員が見つかりません";
        }
        if (StringUtils.hasText(engineerName)
                && !normalizePersonName(engineerName).equals(normalizePersonName(engineer.getFullName()))) {
            return "要員の名前が要員IDの要員と一致しません（名前は確認用です。IDか名前を直してください）";
        }
        if (contractId != null) {
            Contract contract = contractMapper.selectOne(new LambdaQueryWrapper<Contract>()
                    .eq(Contract::getTenantId, tenantId()).eq(Contract::getId, contractId));
            if (contract == null) {
                return "契約が見つかりません";
            }
            if (!engineerId.equals(contract.getEngineerId())) {
                return "契約の要員と要員IDが一致しません";
            }
            if (!CONTRACT_TYPE_DISPATCH.equals(contract.getContractType())) {
                return "派遣契約ではありません（賃金は派遣の分だけを入れてください）";
            }
        }
        return null;
    }

    /** 氏名の照合用に空白（全角含む）を取り除く。 */
    private static String normalizePersonName(String name) {
        return name == null ? "" : name.replaceAll("[\\s　]+", "");
    }

    private DispatchWageMonthly requireWage(Long id) {
        DispatchWageMonthly wage = id == null ? null : wageMapper.selectOne(
                new LambdaQueryWrapper<DispatchWageMonthly>()
                        .eq(DispatchWageMonthly::getTenantId, tenantId())
                        .eq(DispatchWageMonthly::getId, id));
        if (wage == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        return wage;
    }

    private DispatchMarginDtos.WageDto toWageDto(DispatchWageMonthly wage) {
        DispatchMarginDtos.WageDto dto = new DispatchMarginDtos.WageDto();
        dto.setId(wage.getId());
        dto.setEngineerId(wage.getEngineerId());
        Engineer engineer = engineerMapper.selectById(wage.getEngineerId());
        dto.setEngineerName(engineer == null ? null : engineer.getFullName());
        dto.setContractId(wage.getContractId());
        dto.setTargetMonth(wage.getTargetMonth());
        dto.setWageAmount(wage.getWageAmount());
        dto.setLaborHours(wage.getLaborHours());
        dto.setSource(wage.getSource());
        dto.setNote(wage.getNote());
        dto.setVersion(wage.getVersion());
        return dto;
    }

    // ---------------------------------------------------------------- 集計

    /** 集計の中間結果（summary・confirm・hash再計算で共用する）。 */
    private record Aggregation(DispatchOffice office, YearMonth from, YearMonth to,
                               List<DispatchMarginQueryMapper.WorkRecordRow> records,
                               List<DispatchMarginQueryMapper.WorkRecordRow> confirmed,
                               List<DispatchMarginQueryMapper.WageRow> wages,
                               BigDecimal feeTotal, BigDecimal wageTotal,
                               BigDecimal feeHours, BigDecimal wageHours,
                               boolean feeTaxIncluded, BigDecimal feeTaxRatePercent,
                               DispatchMarginCalculator.Result result,
                               List<DispatchMarginDtos.MissingWage> missingWages,
                               List<DispatchMarginDtos.UnconfirmedRecord> unconfirmed,
                               List<DispatchMarginDtos.UnassignedContract> unassigned,
                               int clientCount, int populationWorkerCount) {
    }

    private Aggregation aggregate(Long officeId, int fiscalYear) {
        // 事業年度は画面の入力範囲（2000〜2100）だけ受け付ける（#1117）。
        DispatchFiscalYear.requireInRange(fiscalYear,
                "dispatchMargin.error.fiscalYearRange");
        DispatchOffice office = requireOffice(officeId);
        if (office.getFiscalYearEndMonth() == null) {
            // 事業年度の末月が無いと年度の範囲を決められない。推測で埋めない。
            throw BusinessException.of(400, "dispatchMargin.error.fiscalYearEndMonthMissing");
        }
        YearMonth[] period = DispatchMarginCalculator.fiscalPeriod(fiscalYear, office.getFiscalYearEndMonth());
        String from = period[0].toString();
        String to = period[1].toString();
        List<DispatchMarginQueryMapper.WorkRecordRow> records =
                queryMapper.selectWorkRecords(tenantId(), officeId, from, to);
        List<DispatchMarginQueryMapper.WorkRecordRow> confirmed = records.stream()
                .filter(r -> StatusConstants.WORK_RECORD_CONFIRMED.equals(r.getStatus()))
                .toList();
        List<DispatchMarginDtos.UnconfirmedRecord> unconfirmed = new ArrayList<>(records.stream()
                .filter(r -> !StatusConstants.WORK_RECORD_CONFIRMED.equals(r.getStatus()))
                .map(r -> {
                    DispatchMarginDtos.UnconfirmedRecord dto = new DispatchMarginDtos.UnconfirmedRecord();
                    dto.setEngineerId(r.getEngineerId());
                    dto.setEngineerName(r.getEngineerName());
                    dto.setTargetMonth(r.getWorkMonth());
                    dto.setStatus(r.getStatus());
                    return dto;
                }).toList());
        // 実績行そのものが無い月も未確定として出す（契約ごとにまとめる）。
        Set<String> recordKeys = records.stream()
                .map(r -> DispatchWorkMonthCoverage.key(r.getContractId(), r.getWorkMonth()))
                .collect(Collectors.toSet());
        for (DispatchAnnualReportQueryMapper.ContractRow contract
                : contractQueryMapper.selectOfficeContracts(tenantId(), officeId)) {
            List<String> months = DispatchWorkMonthCoverage.missingMonths(
                    contract, period[0], period[1], recordKeys);
            if (!months.isEmpty()) {
                DispatchMarginDtos.UnconfirmedRecord dto = new DispatchMarginDtos.UnconfirmedRecord();
                dto.setEngineerId(contract.getEngineerId());
                dto.setEngineerName(contract.getEngineerName());
                dto.setTargetMonth(String.join("、", months));
                dto.setStatus(RECORD_NOT_CREATED);
                unconfirmed.add(dto);
            }
        }
        // 派遣元事業所が決まっていない契約はどの事業所の集計にも入らないため、残る間は確定させない。
        List<DispatchMarginDtos.UnassignedContract> unassigned =
                contractQueryMapper.selectContractsWithoutOffice(tenantId()).stream()
                        .filter(c -> DispatchWorkMonthCoverage.overlaps(
                                c, period[0].atDay(1), period[1].atEndOfMonth()))
                        .map(c -> {
                            DispatchMarginDtos.UnassignedContract dto =
                                    new DispatchMarginDtos.UnassignedContract();
                            dto.setContractId(c.getContractId());
                            dto.setEngineerName(c.getEngineerName());
                            dto.setCustomerName(c.getCustomerName());
                            return dto;
                        }).toList();

        List<DispatchMarginQueryMapper.WageRow> wages = queryMapper.selectWages(tenantId(), officeId, from, to);

        // 賃金の無い人・月: 確定済み実績のある要員×月で、契約一致か契約指定なしの賃金が無いもの。
        Map<String, DispatchMarginDtos.MissingWage> missing = new LinkedHashMap<>();
        for (DispatchMarginQueryMapper.WorkRecordRow record : confirmed) {
            boolean covered = wages.stream().anyMatch(w ->
                    w.getEngineerId().equals(record.getEngineerId())
                            && w.getTargetMonth().equals(record.getWorkMonth())
                            && (w.getContractId() == null || w.getContractId().equals(record.getContractId())));
            if (!covered) {
                String key = record.getEngineerId() + "|" + record.getWorkMonth();
                missing.computeIfAbsent(key, k -> {
                    DispatchMarginDtos.MissingWage dto = new DispatchMarginDtos.MissingWage();
                    dto.setEngineerId(record.getEngineerId());
                    dto.setEngineerName(record.getEngineerName());
                    dto.setTargetMonth(record.getWorkMonth());
                    return dto;
                });
            }
        }

        boolean feeTaxIncluded = Boolean.parseBoolean(
                systemConfigService.getString(CONFIG_FEE_TAX_INCLUDED, "true"));
        BigDecimal feeTaxRate = systemConfigService.getDecimal(CONFIG_FEE_TAX_RATE, new BigDecimal("10"));
        BigDecimal feeTotalRaw = confirmed.stream()
                .map(r -> r.getBillingAmount() == null ? BigDecimal.ZERO : r.getBillingAmount())
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        // billing_amount は税抜き前提。初期値は事業報告書と同じ税込みとし税率で換算する。
        BigDecimal feeTotal = feeTaxIncluded
                ? feeTotalRaw.multiply(BigDecimal.ONE.add(feeTaxRate.movePointLeft(2)))
                        .setScale(2, RoundingMode.HALF_UP)
                : feeTotalRaw;
        BigDecimal feeHours = confirmed.stream()
                .map(r -> r.getActualHours() == null ? BigDecimal.ZERO : r.getActualHours())
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal wageTotal = wages.stream().map(DispatchMarginQueryMapper.WageRow::getWageAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal wageHours = wages.stream().map(DispatchMarginQueryMapper.WageRow::getLaborHours)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        DispatchMarginCalculator.Result result =
                DispatchMarginCalculator.calculate(feeTotal, feeHours, wageTotal, wageHours);
        int clientCount = (int) confirmed.stream()
                .map(DispatchMarginQueryMapper.WorkRecordRow::getCustomerId).distinct().count();
        int population = (int) confirmed.stream()
                .map(DispatchMarginQueryMapper.WorkRecordRow::getEngineerId).distinct().count();
        return new Aggregation(office, period[0], period[1], records, confirmed, wages,
                feeTotal, wageTotal, feeHours, wageHours, feeTaxIncluded, feeTaxRate, result,
                List.copyOf(missing.values()), unconfirmed, unassigned, clientCount, population);
    }

    @Override
    public DispatchMarginDtos.SummaryDto summary(Long officeId, int fiscalYear, String workerCountBasis) {
        assertAdminOrHr();
        Aggregation agg = aggregate(officeId, fiscalYear);
        String basis = normalizeBasis(workerCountBasis);
        LocalDate asOf = workerCountAsOf(agg.office(), fiscalYear, basis);

        DispatchMarginDtos.SummaryDto dto = new DispatchMarginDtos.SummaryDto();
        dto.setDispatchOfficeId(officeId);
        dto.setOfficeName(agg.office().getName());
        dto.setFiscalYear(fiscalYear);
        dto.setPeriodStartMonth(agg.from().toString());
        dto.setPeriodEndMonth(agg.to().toString());
        dto.setNoResult(agg.result().noResult());
        dto.setWorkerCount(queryMapper.countWorkersAsOf(tenantId(), officeId, asOf));
        dto.setWorkerCountAsOf(asOf);
        dto.setWorkerCountBasis(basis);
        dto.setPopulationWorkerCount(agg.populationWorkerCount());
        // 人数が少なくて1人の賃金が分かるときは確定の前に注意を出す。隠すことは決めない。
        // 平均の計算に入る人数と、画面に出る派遣労働者の数のどちらが少なくても注意する（#1272 HD-12）。
        dto.setSmallPopulationWarning(isSmallPopulation(agg.populationWorkerCount())
                || isSmallPopulation(dto.getWorkerCount()));
        dto.setClientCount(agg.clientCount());
        dto.setFeeTotal(agg.feeTotal());
        dto.setWageTotal(agg.wageTotal());
        dto.setLaborHoursTotal(agg.feeHours());
        dto.setWageHoursTotal(agg.wageHours());
        dto.setFeeAverage(agg.result().feeAverage());
        dto.setWageAverage(agg.result().wageAverage());
        dto.setMarginRate(agg.result().marginRate());
        dto.setFeeTaxIncluded(agg.feeTaxIncluded());
        dto.setFeeTaxRatePercent(agg.feeTaxRatePercent());
        dto.setMissingWages(agg.missingWages());
        dto.setUnconfirmedRecords(agg.unconfirmed());
        dto.setUnassignedContracts(agg.unassigned());
        dto.setConfirmable(agg.missingWages().isEmpty() && agg.unconfirmed().isEmpty()
                && agg.unassigned().isEmpty()
                && (agg.result().noResult() || agg.result().marginRate() != null));

        LaborAgreement agreement = currentAgreement(officeId);
        if (agreement != null) {
            dto.setSuggestedLaborAgreementId(agreement.getId());
            dto.setSuggestedAgreementScope(agreement.getTargetScope());
            dto.setSuggestedAgreementValidTo(agreement.getValidTo());
        }
        return dto;
    }

    private static boolean isSmallPopulation(Integer workers) {
        return workers != null && workers > 0 && workers <= 2;
    }

    private String normalizeBasis(String basis) {
        return DispatchMarginSnapshot.WORKER_BASIS_JUNE1.equals(basis)
                ? DispatchMarginSnapshot.WORKER_BASIS_JUNE1
                : DispatchMarginSnapshot.WORKER_BASIS_LATEST;
    }

    private LocalDate workerCountAsOf(DispatchOffice office, int fiscalYear, String basis) {
        if (DispatchMarginSnapshot.WORKER_BASIS_JUNE1.equals(basis)) {
            return DispatchMarginCalculator.juneFirstAsOf(fiscalYear, office.getFiscalYearEndMonth());
        }
        return LocalDate.now(clock);
    }

    /** 対象事業所の現在の労使協定（有効で有効期間の末日が最も遅いもの）。 */
    private LaborAgreement currentAgreement(Long officeId) {
        List<LaborAgreement> agreements = laborAgreementMapper.selectList(
                new LambdaQueryWrapper<LaborAgreement>()
                        .eq(LaborAgreement::getTenantId, tenantId())
                        .eq(LaborAgreement::getDispatchOfficeId, officeId)
                        .eq(LaborAgreement::getStatus, LaborAgreement.STATUS_ACTIVE)
                        .orderByDesc(LaborAgreement::getValidTo));
        return agreements.isEmpty() ? null : agreements.get(0);
    }

    // ---------------------------------------------------------------- 確定・公開記録

    @Override
    @Transactional(rollbackFor = Exception.class)
    public DispatchMarginDtos.SnapshotDto confirm(DispatchMarginDtos.ConfirmRequest request) {
        assertAdminOrHr();
        DispatchFiscalYear.requireInRange(request.getFiscalYear(),
                "dispatchMargin.error.fiscalYearRange");
        Aggregation agg = aggregate(request.getDispatchOfficeId(), request.getFiscalYear());
        if (!agg.missingWages().isEmpty() || !agg.unconfirmed().isEmpty()
                || !agg.unassigned().isEmpty()) {
            throw BusinessException.of(409, "dispatchMargin.error.notConfirmable");
        }
        if (!agg.result().noResult() && agg.result().marginRate() == null) {
            // 料金の実績があるのに賃金の対象労働時間が0では平均額を出せない。
            throw BusinessException.of(409, "dispatchMargin.error.wageHoursZero");
        }
        String basis = normalizeBasis(request.getWorkerCountBasis());
        LocalDate asOf = workerCountAsOf(agg.office(), request.getFiscalYear(), basis);

        DispatchMarginSnapshot snapshot = new DispatchMarginSnapshot();
        snapshot.setTenantId(tenantId());
        snapshot.setDispatchOfficeId(request.getDispatchOfficeId());
        snapshot.setOfficeName(agg.office().getName());
        snapshot.setFiscalYear(request.getFiscalYear());
        snapshot.setPeriodStartMonth(agg.from().toString());
        snapshot.setPeriodEndMonth(agg.to().toString());
        snapshot.setVersionNo(nextVersionNo(request.getDispatchOfficeId(), request.getFiscalYear()));
        snapshot.setNoResultFlag(agg.result().noResult() ? 1 : 0);
        snapshot.setWorkerCount(queryMapper.countWorkersAsOf(tenantId(), request.getDispatchOfficeId(), asOf));
        snapshot.setWorkerCountAsOf(asOf);
        snapshot.setWorkerCountBasis(basis);
        snapshot.setClientCount(agg.clientCount());
        snapshot.setFeeTotal(agg.feeTotal());
        snapshot.setWageTotal(agg.wageTotal());
        snapshot.setLaborHoursTotal(agg.feeHours());
        snapshot.setWageHoursTotal(agg.wageHours());
        snapshot.setFeeAverage(agg.result().feeAverage());
        snapshot.setWageAverage(agg.result().wageAverage());
        snapshot.setMarginRate(agg.result().marginRate());
        snapshot.setFeeTaxIncludedFlag(agg.feeTaxIncluded() ? 1 : 0);
        snapshot.setFeeTaxRatePercent(agg.feeTaxRatePercent());
        snapshot.setLaborAgreementId(request.getLaborAgreementId());
        snapshot.setAgreementFlag(Boolean.TRUE.equals(request.getAgreementFlag()) ? 1 : 0);
        snapshot.setAgreementScope(trimToNull(request.getAgreementScope()));
        snapshot.setAgreementValidTo(request.getAgreementValidTo());
        snapshot.setTrainingContent(trimToNull(request.getTrainingContent()));
        snapshot.setConsultationContact(trimToNull(request.getConsultationContact()));
        snapshot.setOtherNote(trimToNull(request.getOtherNote()));
        snapshot.setSourceHash(sourceHash(agg));
        snapshot.setConfirmedBy(SecurityUtils.currentUserId());
        snapshot.setConfirmedByName(currentUserDisplayName());
        snapshot.setConfirmedAt(LocalDateTime.now(clock));
        snapshot.setVersion(0);
        snapshotMapper.insert(snapshot);
        return toSnapshotDto(snapshot, agg);
    }

    private int nextVersionNo(Long officeId, int fiscalYear) {
        List<DispatchMarginSnapshot> existing = snapshotMapper.selectList(
                new LambdaQueryWrapper<DispatchMarginSnapshot>()
                        .eq(DispatchMarginSnapshot::getTenantId, tenantId())
                        .eq(DispatchMarginSnapshot::getDispatchOfficeId, officeId)
                        .eq(DispatchMarginSnapshot::getFiscalYear, fiscalYear)
                        .orderByDesc(DispatchMarginSnapshot::getVersionNo));
        return existing.isEmpty() ? 1 : existing.get(0).getVersionNo() + 1;
    }

    @Override
    public List<DispatchMarginDtos.SnapshotDto> listSnapshots(Long officeId, Integer fiscalYear) {
        assertAdminOrHr();
        DispatchFiscalYear.requireInRangeIfPresent(fiscalYear,
                "dispatchMargin.error.fiscalYearRange");
        LambdaQueryWrapper<DispatchMarginSnapshot> wrapper = new LambdaQueryWrapper<DispatchMarginSnapshot>()
                .eq(DispatchMarginSnapshot::getTenantId, tenantId())
                .orderByDesc(DispatchMarginSnapshot::getFiscalYear)
                .orderByDesc(DispatchMarginSnapshot::getVersionNo);
        if (officeId != null) {
            wrapper.eq(DispatchMarginSnapshot::getDispatchOfficeId, officeId);
        }
        if (fiscalYear != null) {
            wrapper.eq(DispatchMarginSnapshot::getFiscalYear, fiscalYear);
        }
        List<DispatchMarginSnapshot> snapshots = snapshotMapper.selectList(wrapper);
        // 同じ事業所×年度の集計は1回だけ計算して使い回す。
        Map<String, Aggregation> aggregations = new HashMap<>();
        List<DispatchMarginDtos.SnapshotDto> result = new ArrayList<>();
        for (DispatchMarginSnapshot snapshot : snapshots) {
            String key = snapshot.getDispatchOfficeId() + "|" + snapshot.getFiscalYear();
            Aggregation agg = aggregations.computeIfAbsent(key, k -> {
                try {
                    return aggregate(snapshot.getDispatchOfficeId(), snapshot.getFiscalYear());
                } catch (BusinessException e) {
                    return null;
                }
            });
            result.add(toSnapshotDto(snapshot, agg));
        }
        return result;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public DispatchMarginDtos.SnapshotDto addPublication(Long snapshotId,
                                                         DispatchMarginDtos.PublicationRequest request) {
        assertAdminOrHr();
        lockSnapshotVersion(snapshotId, request.getVersion());
        DispatchMarginPublication publication = new DispatchMarginPublication();
        publication.setTenantId(tenantId());
        publication.setSnapshotId(snapshotId);
        applyPublication(publication, request);
        publicationMapper.insert(publication);
        return toSnapshotDto(requireSnapshot(snapshotId), null);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public DispatchMarginDtos.SnapshotDto updatePublication(Long snapshotId, Long publicationId,
                                                            DispatchMarginDtos.PublicationRequest request) {
        assertAdminOrHr();
        lockSnapshotVersion(snapshotId, request.getVersion());
        DispatchMarginPublication publication = requirePublication(snapshotId, publicationId);
        applyPublication(publication, request);
        publicationMapper.updateById(publication);
        return toSnapshotDto(requireSnapshot(snapshotId), null);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public DispatchMarginDtos.SnapshotDto deletePublication(Long snapshotId, Long publicationId,
                                                            Integer version) {
        assertAdminOrHr();
        lockSnapshotVersion(snapshotId, version);
        publicationMapper.deleteById(requirePublication(snapshotId, publicationId).getId());
        return toSnapshotDto(requireSnapshot(snapshotId), null);
    }

    /**
     * 公開の記録を変える前に確定snapshotの版を1つ進める。画面を開いた後に誰かが
     * 公開の記録を足した・直した・消したときは、後の人を409で断る（#1523）。
     */
    private void lockSnapshotVersion(Long snapshotId, Integer version) {
        DispatchMarginSnapshot snapshot = requireSnapshot(snapshotId);
        if (!java.util.Objects.equals(version, snapshot.getVersion())
                || snapshotMapper.updateById(snapshot) == 0) {
            throw BusinessException.of(409, "dispatchMargin.error.versionConflict");
        }
    }

    private DispatchMarginPublication requirePublication(Long snapshotId, Long publicationId) {
        DispatchMarginPublication publication = publicationMapper.selectOne(
                new LambdaQueryWrapper<DispatchMarginPublication>()
                        .eq(DispatchMarginPublication::getTenantId, tenantId())
                        .eq(DispatchMarginPublication::getSnapshotId, snapshotId)
                        .eq(DispatchMarginPublication::getId, publicationId));
        if (publication == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        return publication;
    }

    private void applyPublication(DispatchMarginPublication publication,
                                  DispatchMarginDtos.PublicationRequest request) {
        String url = trimToNull(request.getPublishedUrl());
        if (url != null && !url.startsWith("http://") && !url.startsWith("https://")) {
            throw BusinessException.of(400, "dispatchMargin.error.urlFormat");
        }
        publication.setPlaceType(request.getPlaceType());
        publication.setPublishedDate(request.getPublishedDate());
        publication.setPublishedUrl(url);
        publication.setPublishedBy(SecurityUtils.currentUserId());
        publication.setPublishedByName(currentUserDisplayName());
    }

    /** 確定snapshotの公開の記録（公開した日の順。日付の無い移行行は最後）。 */
    private List<DispatchMarginDtos.PublicationDto> publicationsOf(Long snapshotId) {
        return publicationMapper.selectList(new LambdaQueryWrapper<DispatchMarginPublication>()
                        .eq(DispatchMarginPublication::getTenantId, tenantId())
                        .eq(DispatchMarginPublication::getSnapshotId, snapshotId)
                        .orderByAsc(DispatchMarginPublication::getId))
                .stream()
                .sorted(java.util.Comparator.comparing(DispatchMarginPublication::getPublishedDate,
                        java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder())))
                .map(publication -> {
                    DispatchMarginDtos.PublicationDto dto = new DispatchMarginDtos.PublicationDto();
                    dto.setId(publication.getId());
                    dto.setPlaceType(publication.getPlaceType());
                    dto.setPublishedDate(publication.getPublishedDate());
                    dto.setPublishedUrl(publication.getPublishedUrl());
                    dto.setPublishedByName(publication.getPublishedByName());
                    return dto;
                }).toList();
    }

    @Override
    public DispatchMarginSnapshot requireSnapshot(Long snapshotId) {
        assertAdminOrHr();
        DispatchMarginSnapshot snapshot = snapshotId == null ? null : snapshotMapper.selectOne(
                new LambdaQueryWrapper<DispatchMarginSnapshot>()
                        .eq(DispatchMarginSnapshot::getTenantId, tenantId())
                        .eq(DispatchMarginSnapshot::getId, snapshotId));
        if (snapshot == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        return snapshot;
    }

    private DispatchMarginDtos.SnapshotDto toSnapshotDto(DispatchMarginSnapshot snapshot, Aggregation agg) {
        DispatchMarginDtos.SnapshotDto dto = new DispatchMarginDtos.SnapshotDto();
        dto.setId(snapshot.getId());
        dto.setDispatchOfficeId(snapshot.getDispatchOfficeId());
        dto.setOfficeName(snapshot.getOfficeName());
        dto.setFiscalYear(snapshot.getFiscalYear());
        dto.setPeriodStartMonth(snapshot.getPeriodStartMonth());
        dto.setPeriodEndMonth(snapshot.getPeriodEndMonth());
        dto.setVersionNo(snapshot.getVersionNo());
        dto.setNoResult(Integer.valueOf(1).equals(snapshot.getNoResultFlag()));
        dto.setWorkerCount(snapshot.getWorkerCount());
        dto.setWorkerCountAsOf(snapshot.getWorkerCountAsOf());
        dto.setWorkerCountBasis(snapshot.getWorkerCountBasis());
        dto.setClientCount(snapshot.getClientCount());
        dto.setFeeAverage(snapshot.getFeeAverage());
        dto.setWageAverage(snapshot.getWageAverage());
        dto.setMarginRate(snapshot.getMarginRate());
        dto.setFeeTaxIncluded(Integer.valueOf(1).equals(snapshot.getFeeTaxIncludedFlag()));
        dto.setFeeTaxRatePercent(snapshot.getFeeTaxRatePercent());
        dto.setLaborAgreementId(snapshot.getLaborAgreementId());
        dto.setAgreementFlag(Integer.valueOf(1).equals(snapshot.getAgreementFlag()));
        dto.setAgreementScope(snapshot.getAgreementScope());
        dto.setAgreementValidTo(snapshot.getAgreementValidTo());
        dto.setTrainingContent(snapshot.getTrainingContent());
        dto.setConsultationContact(snapshot.getConsultationContact());
        dto.setOtherNote(snapshot.getOtherNote());
        dto.setConfirmedByName(snapshot.getConfirmedByName());
        dto.setConfirmedAt(snapshot.getConfirmedAt() == null ? null
                : snapshot.getConfirmedAt().format(CONFIRMED_AT_FORMAT));
        dto.setPublications(publicationsOf(snapshot.getId()));
        dto.setVersion(snapshot.getVersion());
        // 確定後に実績や賃金が変わったら知らせる。公開した版の数字は変えない。
        dto.setSourceChanged(agg != null && !snapshot.getSourceHash().equals(sourceHash(agg)));
        dto.setRepublishNeeded(agreementChanged(snapshot));
        return dto;
    }

    /** 協定の期限が確定時点から変わっていたら出し直しを知らせる。 */
    private boolean agreementChanged(DispatchMarginSnapshot snapshot) {
        if (snapshot.getLaborAgreementId() == null) {
            return false;
        }
        LaborAgreement agreement = laborAgreementMapper.selectOne(new LambdaQueryWrapper<LaborAgreement>()
                .eq(LaborAgreement::getTenantId, tenantId())
                .eq(LaborAgreement::getId, snapshot.getLaborAgreementId()));
        if (agreement == null) {
            return true;
        }
        return !java.util.Objects.equals(agreement.getValidTo(), snapshot.getAgreementValidTo())
                || !java.util.Objects.equals(trimToNull(agreement.getTargetScope()),
                        trimToNull(snapshot.getAgreementScope()));
    }

    /** 元データのhash。実績・賃金・税の扱いが変われば変わる。 */
    private String sourceHash(Aggregation agg) {
        StringBuilder sb = new StringBuilder();
        sb.append(agg.office().getId()).append('|').append(agg.from()).append('|').append(agg.to())
                .append('|').append(agg.feeTaxIncluded()).append('|')
                .append(agg.feeTaxRatePercent().toPlainString()).append('\n');
        agg.records().stream()
                .sorted(Comparator.comparing(DispatchMarginQueryMapper.WorkRecordRow::getId))
                .forEach(r -> sb.append("WR|").append(r.getId()).append('|').append(r.getContractId())
                        .append('|').append(r.getWorkMonth()).append('|')
                        .append(plain(r.getActualHours())).append('|').append(plain(r.getBillingAmount()))
                        .append('|').append(r.getStatus()).append('\n'));
        agg.wages().stream()
                .sorted(Comparator.comparing(DispatchMarginQueryMapper.WageRow::getId))
                .forEach(w -> sb.append("WG|").append(w.getId()).append('|').append(w.getEngineerId())
                        .append('|').append(w.getContractId()).append('|').append(w.getTargetMonth())
                        .append('|').append(plain(w.getWageAmount())).append('|')
                        .append(plain(w.getLaborHours())).append('\n'));
        return sha256(sb.toString());
    }

    // ---------------------------------------------------------------- 期限の知らせ

    @Override
    public int notifyOverdueUnconfirmed() {
        int deadlineMonths = systemConfigService.getInt(CONFIG_DEADLINE_MONTHS, 1);
        LocalDate today = LocalDate.now(clock);
        int notified = 0;
        List<DispatchOffice> offices = officeMapper.selectList(new LambdaQueryWrapper<DispatchOffice>()
                .eq(DispatchOffice::getTenantId, tenantId())
                .eq(DispatchOffice::getStatus, "ACTIVE")
                .isNotNull(DispatchOffice::getFiscalYearEndMonth));
        for (DispatchOffice office : offices) {
            // 直近に終わった事業年度だけを見る。
            int fiscalYear = latestEndedFiscalYear(office.getFiscalYearEndMonth(), today);
            LocalDate periodEnd = DispatchMarginCalculator
                    .fiscalPeriodEndDate(fiscalYear, office.getFiscalYearEndMonth());
            if (today.isBefore(periodEnd.plusMonths(deadlineMonths))) {
                continue;
            }
            long confirmedCount = snapshotMapper.selectCount(new LambdaQueryWrapper<DispatchMarginSnapshot>()
                    .eq(DispatchMarginSnapshot::getTenantId, tenantId())
                    .eq(DispatchMarginSnapshot::getDispatchOfficeId, office.getId())
                    .eq(DispatchMarginSnapshot::getFiscalYear, fiscalYear));
            if (confirmedCount > 0) {
                continue;
            }
            // HRへ個人宛に知らせる（全体配信にはしない）。
            String message = "[\"dispatchMargin.notify.message\", \""
                    + office.getName().replace("\\", "").replace("\"", "")
                    + "\", \"" + fiscalYear + "\"]";
            for (SysUser user : hrRecipients()) {
                // 題名も本文と同じkey形式で保存し、表示時に閲覧者の言語で訳す（#1215）。
                // 定時処理には表示言語が無く、生成時に解決するとJVM既定言語の題名が固定されてしまう。
                notificationService.publishToUser(user.getId(), "DISPATCH_MARGIN_UNCONFIRMED",
                        "[\"dispatchMargin.notify.title\"]",
                        message, NotificationLinks.DISPATCH_MANAGEMENT,
                        "dispatch-margin-unconfirmed-" + office.getId() + "-" + fiscalYear,
                        "dispatch-management");
                notified++;
            }
        }
        return notified;
    }

    private List<SysUser> hrRecipients() {
        return sysUserMapper.selectList(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getTenantId, tenantId())
                .eq(SysUser::getRole, StatusConstants.ROLE_HR)
                .eq(SysUser::getStatus, 1));
    }

    /** 終わりが今日以前で最も新しい事業年度（年度の始まる年）。 */
    static int latestEndedFiscalYear(int fiscalYearEndMonth, LocalDate today) {
        int fiscalYear = today.getYear();
        while (DispatchMarginCalculator.fiscalPeriodEndDate(fiscalYear, fiscalYearEndMonth).isAfter(today)) {
            fiscalYear--;
        }
        return fiscalYear;
    }

    // ---------------------------------------------------------------- 共通

    private DispatchOffice requireOffice(Long officeId) {
        DispatchOffice office = officeId == null ? null : officeMapper.selectOne(
                new LambdaQueryWrapper<DispatchOffice>()
                        .eq(DispatchOffice::getTenantId, tenantId())
                        .eq(DispatchOffice::getId, officeId));
        if (office == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        return office;
    }

    /** 管理者・HR以外は403。group割当の有無やmenu設定に左右されない最終防衛。 */
    private void assertAdminOrHr() {
        String role = SecurityUtils.currentRole();
        if (!StatusConstants.ROLE_ADMIN.equals(role) && !StatusConstants.ROLE_HR.equals(role)) {
            throw BusinessException.of(403, "error.forbidden");
        }
    }

    private String currentUserDisplayName() {
        String username = SecurityUtils.currentUsername();
        return username;
    }

    private String tenantId() {
        return tenantResolver.currentTenantId();
    }

    private String trimToNull(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }

    private String plain(BigDecimal value) {
        return value == null ? "" : value.stripTrailingZeros().toPlainString();
    }

    private Long parseLongOrNull(String value) {
        try {
            return Long.parseLong(value.trim());
        } catch (RuntimeException e) {
            return null;
        }
    }

    private BigDecimal parseDecimalOrNull(String value) {
        try {
            return new BigDecimal(value.trim().replace(",", ""));
        } catch (RuntimeException e) {
            return null;
        }
    }

    private String sha256(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("hashの計算に失敗しました", e);
        }
    }
}
