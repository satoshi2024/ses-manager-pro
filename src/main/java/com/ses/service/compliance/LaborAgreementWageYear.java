package com.ses.service.compliance;

import com.ses.entity.LaborAgreement;
import com.ses.entity.LaborAgreementWageCheck;

import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;

/**
 * 労使協定の一般賃金が年度ごとに確認済みかの判定（#1519）。指摘・通知・一覧が同じ判定を使う。
 * 締結したときの年度は確認済みとみなし、その後の年度は「同等以上」の記録と確認書がそろって確認済みになる。
 */
public final class LaborAgreementWageYear {

    /** ある年度の確認の状態。 */
    public enum Status {
        /** 確認済み（締結したときの年度、または同等以上と確認書がそろった年度）。 */
        CONFIRMED,
        /** 記録が無い。 */
        UNCONFIRMED,
        /** 同等以上と記録したが確認書が無い。 */
        DOCUMENT_MISSING,
        /** 一般賃金を下回ると記録した（協定の締結し直しが要る）。 */
        BELOW
    }

    private LaborAgreementWageYear() {
    }

    /**
     * 締結したときに確認済みとみなす年度。登録時に固定した年度を使い、編集で年度の欄を進めても進まない。
     * 欄が小さい年度へ直されていれば、その年度までしか確認済みとみなさない。
     * 年度が未登録の協定は、有効期間が始まる年度を締結したときの年度とする。
     */
    public static Integer concludedYear(LaborAgreement agreement) {
        Integer concluded = agreement.getConcludedWageFiscalYear();
        if (concluded == null) {
            concluded = agreement.getValidFrom() == null ? null
                    : TreatmentAccess.currentFiscalYear(agreement.getValidFrom());
        }
        Integer edited = agreement.getGeneralWageFiscalYear();
        if (concluded == null || edited == null) {
            return concluded == null ? edited : concluded;
        }
        return Math.min(concluded, edited);
    }

    public static Status statusOf(LaborAgreement agreement, List<LaborAgreementWageCheck> checks, int fiscalYear) {
        LaborAgreementWageCheck latest = checks == null ? null : checks.stream()
                .filter(c -> agreement.getId() != null && agreement.getId().equals(c.getLaborAgreementId()))
                .filter(c -> c.getFiscalYear() != null && c.getFiscalYear() == fiscalYear)
                .max(Comparator.comparing(LaborAgreementWageCheck::getId)).orElse(null);
        if (latest != null && LaborAgreementWageCheck.RESULT_BELOW.equals(latest.getResult())) {
            return Status.BELOW;
        }
        if (latest != null && latest.getDocumentId() != null) {
            return Status.CONFIRMED;
        }
        Integer concluded = concludedYear(agreement);
        if (concluded == null || fiscalYear <= concluded) {
            return Status.CONFIRMED;
        }
        return latest == null ? Status.UNCONFIRMED : Status.DOCUMENT_MISSING;
    }

    /** 基準日より後に来る最初の4月1日。 */
    public static LocalDate nextApril1(LocalDate base) {
        return LocalDate.of(TreatmentAccess.currentFiscalYear(base) + 1, 4, 1);
    }

    /** 有効期間が次の4月1日をまたぐか（3月31日に終わる協定・4月1日以後に始まる協定は含めない）。 */
    public static boolean spansNextApril1(LaborAgreement agreement, LocalDate base) {
        LocalDate april1 = nextApril1(base);
        return agreement.getValidFrom() != null && agreement.getValidTo() != null
                && agreement.getValidFrom().isBefore(april1) && !agreement.getValidTo().isBefore(april1);
    }
}
