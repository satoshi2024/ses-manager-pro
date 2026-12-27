package com.ses.service.compliance;

import com.ses.entity.ContractComplianceProfile;
import com.ses.entity.ContractComplianceWorkerSnapshot;
import com.ses.entity.Engineer;
import com.ses.entity.EngineerDispatchEmployment;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.Period;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * worker snapshot の内容組み立て（#1021 HK-02、純ロジック・DBアクセスなし）。
 * 要員・雇用条件・保険の現在値から snapshot 候補を作り、不足項目を列挙する。
 * 値が無い法定項目は推測で埋めず、不足として返す（本番帳票の生成停止・指摘の根拠）。
 * 年齢区分は派遣開始日で判定し、基準日を age_at_reference_date に残す。
 * 60歳以上の別は無期・有期と同じ基準日（生成日。派遣期間の外なら端の日）で判定する（#1518）。
 * 生成日そのものは内容 hash に入れない（毎日違う版にしない）。
 */
public final class WorkerSnapshotAssembler {

    /** 不足項目（code は指摘 fingerprint 用、labelJa は画面・エラーに出す日本語の項目名）。 */
    public record MissingItem(String code, String labelJa) {
    }

    /**
     * 組み立て結果。candidate は未保存の snapshot 候補（不足項目の値は NULL のまま）。
     * missing が空のときだけ本番帳票用に保存してよい。
     */
    public record Assessment(ContractComplianceWorkerSnapshot candidate, List<MissingItem> missing) {

        public boolean complete() {
            return missing.isEmpty();
        }

        /** 不足項目名（日本語）を「、」でつないだ文字列。 */
        public String missingLabelsJa() {
            return String.join("、", missing.stream().map(MissingItem::labelJa).toList());
        }

        /** 不足項目 code をつないだ fingerprint（指摘の同一性判定用）。 */
        public String missingFingerprint() {
            return String.join(",", missing.stream().map(MissingItem::code).toList());
        }
    }

    /** 派遣先への変更通知が要る項目（#1518）。 */
    public static final String CHANGE_EMPLOYMENT_TERM = "EMPLOYMENT_TERM";
    public static final String CHANGE_AGE_OVER_60 = "AGE_OVER_60";

    private WorkerSnapshotAssembler() {
    }

    /**
     * 基準日に有効な雇用条件の行を選ぶ。
     * valid_from が基準日以前で、valid_to が NULL か基準日以降の行のうち、
     * valid_from が最も新しいものを返す（期間が重ならない前提の安全側の選択）。
     */
    public static EngineerDispatchEmployment selectValidAt(List<EngineerDispatchEmployment> rows,
                                                           LocalDate referenceDate) {
        if (rows == null || rows.isEmpty() || referenceDate == null) {
            return null;
        }
        return rows.stream()
                .filter(row -> row.getValidFrom() != null && !row.getValidFrom().isAfter(referenceDate))
                .filter(row -> row.getValidTo() == null || !row.getValidTo().isBefore(referenceDate))
                .max(Comparator.comparing(EngineerDispatchEmployment::getValidFrom)
                        .thenComparing(row -> row.getId() == null ? 0L : row.getId()))
                .orElse(null);
    }

    /** 基準日の満年齢。 */
    public static int ageAt(LocalDate birthDate, LocalDate referenceDate) {
        return Period.between(birthDate, referenceDate).getYears();
    }

    /**
     * 年齢区分の印字値。45歳以上は「45歳以上」、18歳未満は「17歳」のように年齢、
     * それ以外は「その他」（派遣先への通知の項目）。
     */
    public static String ageBand(int age) {
        if (age >= 45) {
            return "45歳以上";
        }
        if (age < 18) {
            return age + "歳";
        }
        return "その他";
    }

    /**
     * snapshot 候補を組み立てる。
     *
     * @param engineer      要員（氏名・性別・生年月日）
     * @param employment    基準日に有効な雇用条件（未登録なら null）
     * @param profile       契約の compliance profile（保険3種の現在値）
     * @param dispatchStart 派遣開始日（年齢区分の基準日）
     * @param over60ReferenceDate 60歳以上の別の基準日（雇用条件を選ぶ基準日と同じ日）
     * @param employerName  雇用主名称（発行法人プロフィールの法人名＝派遣元）
     */
    public static Assessment assess(Engineer engineer, EngineerDispatchEmployment employment,
                                    ContractComplianceProfile profile, LocalDate dispatchStart,
                                    LocalDate over60ReferenceDate, String employerName) {
        List<MissingItem> missing = new ArrayList<>();
        ContractComplianceWorkerSnapshot candidate = new ContractComplianceWorkerSnapshot();

        if (engineer == null || isBlank(engineer.getFullName())) {
            missing.add(new MissingItem("WORKER_NAME", "氏名"));
        } else {
            candidate.setWorkerName(engineer.getFullName());
        }
        candidate.setEmployerName(isBlank(employerName) ? null : employerName);

        if (engineer == null || isBlank(engineer.getGender())) {
            missing.add(new MissingItem("GENDER", "性別"));
        } else {
            candidate.setGender(engineer.getGender());
        }

        if (dispatchStart == null) {
            missing.add(new MissingItem("DISPATCH_START", "派遣開始日"));
        }
        if (engineer == null || engineer.getBirthDate() == null) {
            missing.add(new MissingItem("BIRTH_DATE", "生年月日"));
        } else if (dispatchStart != null) {
            int age = ageAt(engineer.getBirthDate(), dispatchStart);
            candidate.setAgeBand(ageBand(age));
            candidate.setAgeAtReferenceDate(dispatchStart);
            candidate.setAgeOver60Flag(ageAt(engineer.getBirthDate(),
                    over60ReferenceDate == null ? dispatchStart : over60ReferenceDate) >= 60 ? 1 : 0);
        }

        if (employment == null) {
            missing.add(new MissingItem("EMPLOYMENT", "雇用条件（無期・有期の別、雇用契約期間）"));
        } else {
            String termType = employment.getEmploymentTermType();
            if (!EngineerDispatchEmployment.TERM_INDEFINITE.equals(termType)
                    && !EngineerDispatchEmployment.TERM_FIXED_TERM.equals(termType)) {
                missing.add(new MissingItem("EMPLOYMENT_TERM_TYPE", "無期・有期の別"));
            } else {
                candidate.setEmploymentTermType(termType);
                candidate.setIndefiniteWorkerFlag(
                        EngineerDispatchEmployment.TERM_INDEFINITE.equals(termType) ? 1 : 0);
            }
            if (employment.getEmploymentStartDate() == null) {
                missing.add(new MissingItem("EMPLOYMENT_START_DATE", "雇用契約期間（開始日）"));
            } else {
                candidate.setEmploymentFrom(employment.getEmploymentStartDate());
            }
            if (EngineerDispatchEmployment.TERM_FIXED_TERM.equals(termType)) {
                if (employment.getEmploymentEndDate() == null) {
                    missing.add(new MissingItem("EMPLOYMENT_END_DATE", "雇用契約期間（終了日）"));
                } else {
                    candidate.setEmploymentTo(employment.getEmploymentEndDate());
                }
            } else if (EngineerDispatchEmployment.TERM_INDEFINITE.equals(termType)) {
                // 無期に終了日は無い。登録値があっても印字しない（推測で期間を作らない）。
                candidate.setEmploymentTo(null);
            }
        }

        if (profile != null) {
            candidate.setHealthInsuranceStatus(profile.getHealthInsuranceStatus());
            candidate.setHealthInsuranceMissingReason(profile.getHealthInsuranceMissingReason());
            candidate.setHealthInsuranceExpectedDate(profile.getHealthInsuranceExpectedDate());
            candidate.setPensionInsuranceStatus(profile.getPensionInsuranceStatus());
            candidate.setPensionInsuranceMissingReason(profile.getPensionInsuranceMissingReason());
            candidate.setPensionInsuranceExpectedDate(profile.getPensionInsuranceExpectedDate());
            candidate.setEmploymentInsuranceStatus(profile.getEmploymentInsuranceStatus());
            candidate.setEmploymentInsuranceMissingReason(profile.getEmploymentInsuranceMissingReason());
            candidate.setEmploymentInsuranceExpectedDate(profile.getEmploymentInsuranceExpectedDate());
        }

        return new Assessment(candidate, List.copyOf(missing));
    }

    /**
     * 派遣先への変更通知が要る項目のうち、無期・有期の別と60歳以上の別の違い（#1518）。
     * どちらかの値が無い項目は比べない（値を推測しない）。
     */
    public static List<String> clientNoticeChanges(ContractComplianceWorkerSnapshot delivered,
                                                   ContractComplianceWorkerSnapshot current) {
        List<String> changes = new ArrayList<>();
        if (delivered == null || current == null) {
            return changes;
        }
        if (differs(delivered.getIndefiniteWorkerFlag(), current.getIndefiniteWorkerFlag())) {
            changes.add(CHANGE_EMPLOYMENT_TERM);
        }
        if (differs(delivered.getAgeOver60Flag(), current.getAgeOver60Flag())) {
            changes.add(CHANGE_AGE_OVER_60);
        }
        return changes;
    }

    private static boolean differs(Integer before, Integer after) {
        return before != null && after != null && !before.equals(after);
    }

    /**
     * snapshot 内容の hash（同一内容なら旧版を再利用する判定に使う）。
     * 印字する値全部を含め、1つでも変われば新しい版になる。
     */
    public static String contentHash(ContractComplianceWorkerSnapshot s) {
        String canonical = String.join("|",
                "workerName=" + value(s.getWorkerName()),
                "employerName=" + value(s.getEmployerName()),
                "employerAddress=" + value(s.getEmployerAddress()),
                "employerTitle=" + value(s.getEmployerTitle()),
                "gender=" + value(s.getGender()),
                "ageBand=" + value(s.getAgeBand()),
                "ageAtReferenceDate=" + value(s.getAgeAtReferenceDate()),
                "employmentTermType=" + value(s.getEmploymentTermType()),
                "employmentFrom=" + value(s.getEmploymentFrom()),
                "employmentTo=" + value(s.getEmploymentTo()),
                "indefiniteWorkerFlag=" + value(s.getIndefiniteWorkerFlag()),
                "ageOver60Flag=" + value(s.getAgeOver60Flag()),
                "workerRestrictionType=" + value(s.getWorkerRestrictionType()),
                "healthInsuranceStatus=" + value(s.getHealthInsuranceStatus()),
                "healthInsuranceMissingReason=" + value(s.getHealthInsuranceMissingReason()),
                "healthInsuranceExpectedDate=" + value(s.getHealthInsuranceExpectedDate()),
                "pensionInsuranceStatus=" + value(s.getPensionInsuranceStatus()),
                "pensionInsuranceMissingReason=" + value(s.getPensionInsuranceMissingReason()),
                "pensionInsuranceExpectedDate=" + value(s.getPensionInsuranceExpectedDate()),
                "employmentInsuranceStatus=" + value(s.getEmploymentInsuranceStatus()),
                "employmentInsuranceMissingReason=" + value(s.getEmploymentInsuranceMissingReason()),
                "employmentInsuranceExpectedDate=" + value(s.getEmploymentInsuranceExpectedDate()));
        return sha256(canonical);
    }

    private static String value(Object v) {
        return v == null ? "∅" : String.valueOf(v);
    }

    private static boolean isBlank(String v) {
        return v == null || v.isBlank();
    }

    private static String sha256(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder builder = new StringBuilder();
            for (byte b : bytes) {
                builder.append(String.format("%02x", b));
            }
            return builder.toString();
        } catch (Exception e) {
            throw new IllegalStateException("hash計算に失敗しました", e);
        }
    }
}
