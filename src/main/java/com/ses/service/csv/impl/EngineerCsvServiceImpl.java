package com.ses.service.csv.impl;

import com.ses.common.i18n.EnumMappings;

import com.ses.common.util.CsvUtils;
import com.ses.dto.csv.CsvImportResultDto;
import com.ses.entity.Engineer;
import com.ses.service.EngineerService;
import com.ses.service.csv.EngineerCsvService;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.io.Writer;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;

/**
 * 要員CSV入出力サービス実装。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class EngineerCsvServiceImpl implements EngineerCsvService {

    private final EngineerService engineerService;
    private final Validator validator;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.security.LegalEntityContextService legalEntityContextService;

    /** 見出し・区分表示名を日本語画面と同じ表示名で出す（#1010）。未配線sliceでは既定の日本語表示名。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.context.MessageSource messageSource;

    /** 出力の文言。画面の表示言語に依らず日本語に固定する（#1031）。 */
    private String message(String key, String japaneseDefault) {
        return message(key, japaneseDefault, java.util.Locale.JAPANESE);
    }

    private String message(String key, String japaneseDefault, java.util.Locale locale) {
        return messageSource == null ? japaneseDefault
                : messageSource.getMessage(key, null, japaneseDefault, locale);
    }

    /**
     * ヘッダー（列順は従来どおり。表示言語に依らず日本語。#1031）。
     * 退社日（#1018）は、取込が先頭11列を位置で読むため必ず末尾に置く。
     */
    private String[] header() {
        return new String[]{
                message("engineer.name", "氏名"), message("engineer.nameKana", "フリガナ"),
                message("engineer.initialName", "イニシャル"), message("engineer.gender", "性別"),
                message("engineer.employmentType", "雇用形態"), message("engineer.status", "稼働状態"),
                message("engineer.expectedPrice", "希望単価"), message("engineer.experience", "経験年数"),
                message("engineer.nearestStation", "最寄り駅"),
                message("engineer.japaneseLevel", "日本語レベル"), message("engineer.remarks", "備考"),
                "退社日"};
    }

    /** 区分のDB値→画面表示名（SES.i18n.e と同じ enum キー）。 */
    private String enumLabel(String group, String dbValue) {
        if (dbValue == null || dbValue.isBlank()) return "";
        String suffix = EnumMappings.GROUPS.getOrDefault(group, java.util.Map.of()).get(dbValue);
        if (suffix == null) return dbValue;
        String japaneseDisplay = switch (dbValue) {
            case "稼動中" -> "稼働中";
            case "Bench" -> "待機";
            case "退場予定" -> "離任予定";
            default -> dbValue;
        };
        return message("enum." + group + "." + suffix, japaneseDisplay);
    }

    /**
     * 取込値→DB値。従来のDB値に加え、出力した日本語の表示名も受け付ける。
     * 日本語固定（#1031）より前に他の言語で出力したCSVも取り込めるよう、4言語の表示名を受け付ける。
     * 出力だけ表示名に変えて再取込できなくなるのを避ける（#1010）。
     */
    private String enumDbValue(String group, String value) {
        if (value == null || value.isBlank()) return value;
        java.util.Map<String, String> dbToSuffix =
                EnumMappings.GROUPS.getOrDefault(group, java.util.Map.of());
        if (dbToSuffix.containsKey(value)) return value;
        // 日本語画面表記（稼働中・待機・離任予定など、DB値と字が違うもの）
        java.util.Map<String, String> japaneseDisplay = switch (group) {
            case "engineerStatus" -> java.util.Map.of(
                    "稼働中", "稼動中", "待機", "Bench", "離任予定", "退場予定");
            default -> java.util.Map.of();
        };
        if (japaneseDisplay.containsKey(value)) return japaneseDisplay.get(value);
        for (java.util.Locale locale : java.util.List.of(java.util.Locale.JAPANESE,
                java.util.Locale.ENGLISH, java.util.Locale.SIMPLIFIED_CHINESE, java.util.Locale.KOREAN)) {
            for (java.util.Map.Entry<String, String> entry : dbToSuffix.entrySet()) {
                if (value.equals(message("enum." + group + "." + entry.getValue(), entry.getKey(), locale))) {
                    return entry.getKey();
                }
            }
        }
        return value;
    }

    @Override
    public byte[] exportCsv(List<Engineer> engineers) {
        StringBuilder sb = new StringBuilder(CsvUtils.UTF8_BOM);
        try {
            writeCsv(engineers, new StringBuilderWriter(sb));
        } catch (IOException ex) {
            throw new IllegalStateException("CSV生成に失敗しました", ex);
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    @Override
    public void writeCsv(List<Engineer> engineers, Writer writer) throws IOException {
        writeCsvHeader(writer);
        writeCsvRows(engineers, writer);
    }

    @Override
    public void writeCsvHeader(Writer writer) throws IOException {
        writer.write(CsvUtils.UTF8_BOM);
        CsvUtils.appendLine(writer, header());
    }

    @Override
    public void writeCsvRows(List<Engineer> engineers, Writer writer) throws IOException {
        for (Engineer e : engineers) {
            CsvUtils.appendLine(writer,
                    nz(e.getFullName()),
                    nz(e.getFullNameKana()),
                    nz(e.getInitialName()),
                    enumLabel("gender", e.getGender()),
                    enumLabel("employmentType", e.getEmploymentType()),
                    enumLabel("engineerStatus", e.getStatus()),
                    e.getExpectedUnitPrice() != null ? e.getExpectedUnitPrice().toPlainString() : "",
                    e.getExperienceYears() != null ? String.valueOf(e.getExperienceYears()) : "",
                    nz(e.getNearestStation()),
                    nz(e.getJapaneseLevel()),
                    nz(e.getRemarks()),
                    e.getResignedAt() != null ? e.getResignedAt().toString() : "");
        }
    }

    /** StringBuilderへ既存のbyte[] APIと同じ内容を書き出すための最小Writer。 */
    private static final class StringBuilderWriter extends Writer {
        private final StringBuilder target;

        private StringBuilderWriter(StringBuilder target) {
            this.target = target;
        }

        @Override
        public void write(char[] cbuf, int off, int len) {
            target.append(cbuf, off, len);
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }
    }

    @Override
    public CsvImportResultDto importCsv(InputStream in) {
        CsvImportResultDto result = new CsvImportResultDto();
        List<List<String>> rows;
        try {
            rows = CsvUtils.parse(in);
        } catch (IOException e) {
            log.error("CSVの読み込みに失敗しました", e);
            result.addError(0, "CSVの読み込みに失敗しました");
            return result;
        }
        if (rows.isEmpty()) {
            result.addError(0, "CSVが空です");
            return result;
        }
        // 1行目はヘッダーとして扱う
        for (int i = 1; i < rows.size(); i++) {
            int lineNo = i + 1; // 1始まり・ヘッダー込みの行番号
            List<String> cols = rows.get(i);
            // 完全な空行はスキップ
            if (cols.stream().allMatch(s -> s == null || s.isBlank())) {
                continue;
            }
            try {
                Engineer e = toEngineer(cols);
                
                if (e.getGender() != null && !e.getGender().isBlank() && !EnumMappings.GROUPS.get("gender").containsKey(e.getGender())) {
                    result.addError(lineNo, "性別の区分値が不正です");
                    continue;
                }
                if (e.getEmploymentType() != null && !e.getEmploymentType().isBlank() && !EnumMappings.GROUPS.get("employmentType").containsKey(e.getEmploymentType())) {
                    result.addError(lineNo, "雇用形態の区分値が不正です");
                    continue;
                }
                if (e.getStatus() != null && !e.getStatus().isBlank() && !EnumMappings.GROUPS.get("engineerStatus").containsKey(e.getStatus())) {
                    result.addError(lineNo, "ステータスの区分値が不正です");
                    continue;
                }

                Set<ConstraintViolation<Engineer>> violations = validator.validate(e);
                if (!violations.isEmpty()) {
                    String msg = violations.iterator().next().getMessage();
                    result.addError(lineNo, msg);
                    continue;
                }
                if (legalEntityContextService == null) {
                    throw com.ses.common.exception.BusinessException.of(503, "LEGAL_ENTITY_CONTEXT_REQUIRED");
                }
                e.setLegalEntityId(legalEntityContextService.requireCurrentLegalEntityId());
                engineerService.save(e);
                result.incrementSuccess();
            } catch (NumberFormatException nfe) {
                result.addError(lineNo, "数値項目の形式が不正です");
            } catch (Exception ex) {
                log.error("CSV import error at line {}", lineNo, ex);
                result.addError(lineNo, "取込に失敗しました");
            }
        }
        return result;
    }

    /** 先頭11列だけを読む。12列目の退社日は出力専用で、退社は入退場の手続きで記録するため取り込まない（#1018）。 */
    private Engineer toEngineer(List<String> cols) {
        Engineer e = new Engineer();
        e.setFullName(get(cols, 0));
        e.setFullNameKana(get(cols, 1));
        e.setInitialName(get(cols, 2));
        e.setGender(enumDbValue("gender", get(cols, 3)));
        e.setEmploymentType(enumDbValue("employmentType", get(cols, 4)));
        e.setStatus(enumDbValue("engineerStatus", get(cols, 5)));
        String price = get(cols, 6);
        if (price != null && !price.isBlank()) {
            e.setExpectedUnitPrice(new BigDecimal(price.trim()));
        }
        String exp = get(cols, 7);
        if (exp != null && !exp.isBlank()) {
            e.setExperienceYears(Integer.parseInt(exp.trim()));
        }
        e.setNearestStation(get(cols, 8));
        e.setJapaneseLevel(get(cols, 9));
        e.setRemarks(get(cols, 10));
        return e;
    }

    private static String get(List<String> cols, int idx) {
        if (idx >= cols.size()) {
            return null;
        }
        String v = cols.get(idx);
        return (v == null || v.isBlank()) ? null : v.trim();
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}

