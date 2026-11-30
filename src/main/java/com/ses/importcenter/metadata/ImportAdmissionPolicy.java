package com.ses.importcenter.metadata;

import com.ses.importcenter.foundation.ImportEntity;
import com.ses.importcenter.foundation.SesImportV1Schema;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * NF-06 の取込元の許可の名単（設定 {@code nf06.import-admission.source-codes}）の純粋な規則（ENT-FE-C2。Q-5）。
 *
 * <ul>
 *   <li>名単は 1〜{@value #MAX_SOURCE_CODES} 件の source code で、小文字にそろえて比べる（{@link #normalizeSourceCode}）。空・形式外・
 *       件数の超過は評価が成り立たない（fail-closed。NF06 を開けず、取込も拒否する）。</li>
 *   <li>取り込める entity と schema は初回リリースの {@code CUSTOMER}／{@code ses-import-v1} に固定する。</li>
 *   <li>設定の指紋（{@link #fingerprint}）: tenant・名単・entity・schema の正規形の SHA-256。取込の2段の token と監査は先頭16桁を使い、
 *       間に名単が変わったことを検出する。値は秘密ではない。</li>
 * </ul>
 * 違反は固定コードだけで返し、設定値そのものを含めない。I/Oや状態を持たない。以前の Data Owner の決定 ID・署名日・失効日・digest の
 * 検査は、2026-11-29 の D-12（署名の廃止）で無くした。
 */
public final class ImportAdmissionPolicy {

    /** 許可できるsource codeの最大件数。 */
    public static final int MAX_SOURCE_CODES = 50;
    /** 指紋の正規形の版。 */
    public static final String FINGERPRINT_FORMAT_VERSION = "nf06-import-admission-v2";
    /** 取り込める entity（初回リリース）。 */
    public static final ImportEntity APPROVED_ENTITY = ImportEntity.CUSTOMER;
    /** token・監査に使う指紋の桁数。 */
    public static final int FINGERPRINT_PREFIX = 16;
    /** 名単が無い。 */
    public static final String VIOLATION_MISSING = "sourceCodes.missing";
    /** 形式の違う code がある。 */
    public static final String VIOLATION_FORMAT = "sourceCodes.format";
    /** 件数が多い。 */
    public static final String VIOLATION_TOO_MANY = "sourceCodes.tooMany";

    /** {@code ImportMetadataService}のsource code形式と同じ。比較は小文字化した値で行う。 */
    private static final Pattern SOURCE_CODE = Pattern.compile("[A-Za-z][A-Za-z0-9_-]{0,63}");
    private static final Pattern TENANT = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:-]{0,99}");

    private ImportAdmissionPolicy() {
    }

    /** 名単を評価する（空の要素は無視する）。tenantId は設定の tenant。 */
    public static Evaluation evaluate(String tenantId, Collection<String> sourceCodes) {
        TreeSet<String> normalized = new TreeSet<>();
        boolean formatValid = tenantId != null && TENANT.matcher(tenantId).matches();
        List<String> violations = new ArrayList<>();
        if (!formatValid) {
            violations.add("tenantId.format");
        }
        boolean codesValid = true;
        for (String raw : sourceCodes == null ? List.<String>of() : sourceCodes) {
            if (trim(raw).isEmpty()) continue;
            String code = normalizeSourceCode(raw);
            if (code == null) {
                codesValid = false;
                continue;
            }
            normalized.add(code);
        }
        if (!codesValid) {
            violations.add(VIOLATION_FORMAT);
        } else if (normalized.isEmpty()) {
            violations.add(VIOLATION_MISSING);
        } else if (normalized.size() > MAX_SOURCE_CODES) {
            violations.add(VIOLATION_TOO_MANY);
        }
        if (!violations.isEmpty()) {
            return new Evaluation(false, violations, null);
        }
        return new Evaluation(true, List.of(), new Snapshot(tenantId, normalized, fingerprintOf(tenantId, normalized)));
    }

    /**
     * 指紋の正規形。1行目は版、以降は「key=value」を固定順でLF終端する（最終行もLFで終える）。source code は小文字化して昇順の
     * カンマ区切りとする。
     */
    static String canonicalContent(String tenantId, Collection<String> normalizedCodes) {
        StringBuilder sb = new StringBuilder();
        sb.append(FINGERPRINT_FORMAT_VERSION).append('\n');
        sb.append("tenant-id=").append(tenantId).append('\n');
        sb.append("entity=").append(APPROVED_ENTITY.name()).append('\n');
        sb.append("schema-version=").append(SesImportV1Schema.VERSION).append('\n');
        sb.append("source-codes=").append(String.join(",", new TreeSet<>(normalizedCodes))).append('\n');
        return sb.toString();
    }

    /** source codeを名単と比較できる形（小文字）へ正規化する。形式外はnull。 */
    public static String normalizeSourceCode(String raw) {
        String value = trim(raw);
        if (!SOURCE_CODE.matcher(value).matches()) return null;
        return value.toLowerCase(Locale.ROOT);
    }

    /** 設定の値（カンマ区切り）を要素に分ける（正規化はしない。空の要素は評価が無視する）。 */
    public static List<String> split(String value) {
        List<String> codes = new ArrayList<>();
        if (value != null) {
            for (String code : value.split(",", -1)) {
                codes.add(code.trim());
            }
        }
        return codes;
    }

    private static String fingerprintOf(String tenantId, Collection<String> normalizedCodes) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(canonicalContent(tenantId, normalizedCodes).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256を利用できません", ex);
        }
    }

    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }

    /** 評価結果。completeの場合だけsnapshotを持つ。violationsは固定コードのみ。 */
    public record Evaluation(boolean complete, List<String> violations, Snapshot snapshot) {
        public Evaluation {
            violations = violations == null ? List.of() : List.copyOf(violations);
            if (complete != (snapshot != null) || (complete && !violations.isEmpty())) {
                throw new IllegalArgumentException("取込元の許可の名単の評価結果が不整合です");
            }
        }
    }

    /** 有効な名単（秘密値を含まない）。 */
    public record Snapshot(String tenantId, Set<String> sourceCodes, String fingerprint) {
        public Snapshot {
            sourceCodes = sourceCodes == null ? Set.of() : Set.copyOf(sourceCodes);
        }

        /** source code（大文字小文字を問わない）が名単に含まれるか。 */
        public boolean approvesSourceCode(String sourceCode) {
            String normalized = normalizeSourceCode(sourceCode);
            return normalized != null && sourceCodes.contains(normalized);
        }

        /** token・監査に使う指紋の先頭（{@value #FINGERPRINT_PREFIX} 桁）。 */
        public String fingerprintPrefix() {
            return fingerprint.substring(0, FINGERPRINT_PREFIX);
        }
    }
}
