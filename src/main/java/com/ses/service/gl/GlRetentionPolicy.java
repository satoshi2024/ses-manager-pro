package com.ses.service.gl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.config.gl.GeneralLedgerProperties;
import com.ses.entity.Document;
import com.ses.entity.gl.GlPeriod;
import com.ses.mapper.gl.GlPeriodMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/**
 * 会計の資料を廃棄してよい最初の日（AC-15 #1579）。
 *
 * <ul>
 *   <li>起算日は、法人税法施行規則59条2項の「事業年度終了の日の翌日から2月を経過した日」。会社法432条2項の
 *       「会計帳簿の閉鎖の時」と、申告が遅れた場合にも足りるよう、期を確定した日の翌日・申告した日の翌日の方が遅ければ
 *       そちらを使う。</li>
 *   <li>期間は一律10年。税の7年・欠損の期の10年・会社法の10年のどれより短くならない。設定で短くできない
 *       （文書種別の保存年数とは別に、廃棄の入口で必ず確かめる）。</li>
 *   <li>取引日を含む会計期間が見つからない文書は、期間が最長（1年）だった場合の期末で計算する。</li>
 *   <li>会計帳簿のスイッチが OFF の間は制限しない（従来の文書種別ごとの保存期限だけで動く）。</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class GlRetentionPolicy {

    public static final int RETENTION_YEARS = 10;
    public static final String PERIOD_ARCHIVE_DOCUMENT_TYPE = "GL_PERIOD_ARCHIVE";

    /** 帳簿の記載の元になる書類。会社法432条2項の「事業に関する重要な資料」と法人税法施行規則59条1項の書類。 */
    private static final Set<String> ACCOUNTING_DOCUMENT_TYPES = Set.of(
            "INVOICE_OUT", "INVOICE_IN", "BP_SUBMISSION", "RECEIPT", "QUOTATION",
            "CONTRACT", "SIGNED_PDF", "ESIGN_CERT", "ORDER_RECEIVED", "ORDER_ACKNOWLEDGEMENT",
            "ACCEPTANCE", "WORK_REPORT", "BP_ORDER", "BP_ORDER_ACK", PERIOD_ARCHIVE_DOCUMENT_TYPE);

    private final GeneralLedgerProperties properties;
    private final GlPeriodMapper periodMapper;

    public static boolean isAccountingDocumentType(String documentType) {
        return documentType != null && ACCOUNTING_DOCUMENT_TYPES.contains(documentType);
    }

    /**
     * この文書を廃棄してよい最初の日。制限しない文書・スイッチOFFなら null。
     * 文書自身の保存期限（{@code retention_until}）とは別の下限で、呼出側は両方を確かめる。
     */
    public LocalDate disposableFrom(Document document) {
        if (document == null || !properties.isEnabled() || !isAccountingDocumentType(document.getDocumentType())) {
            return null;
        }
        LocalDate transactionDate = document.getTransactionDate() != null ? document.getTransactionDate()
                : document.getCreatedAt() != null ? document.getCreatedAt().toLocalDate() : null;
        if (transactionDate == null) {
            return LocalDate.MAX;
        }
        List<GlPeriod> periods = periodMapper.selectList(new LambdaQueryWrapper<GlPeriod>()
                .eq(GlPeriod::getTenantId, document.getTenantId())
                .eq(document.getLegalEntityId() != null, GlPeriod::getLegalEntityId, document.getLegalEntityId())
                .le(GlPeriod::getStartDate, transactionDate)
                .ge(GlPeriod::getEndDate, transactionDate));
        // 法人が分からない文書は、どの法人の期とも決められないため、最も遅い日にそろえる。
        LocalDate longest = disposableFrom(transactionDate.plusYears(1).minusDays(1), null, null);
        if (periods == null || periods.isEmpty()) {
            return longest;
        }
        LocalDate latest = periods.stream().map(GlRetentionPolicy::disposableFrom)
                .max(Comparator.naturalOrder()).orElse(longest);
        return document.getLegalEntityId() == null && longest.isAfter(latest) ? longest : latest;
    }

    /** 会計期間の帳簿・書類を廃棄してよい最初の日。 */
    public static LocalDate disposableFrom(GlPeriod period) {
        return disposableFrom(period.getEndDate(),
                period.getFinalizedAt() == null ? null : period.getFinalizedAt().toLocalDate(), period.getTaxFiledDate());
    }

    static LocalDate disposableFrom(LocalDate periodEnd, LocalDate finalizedOn, LocalDate taxFiledOn) {
        LocalDate start = Stream.of(periodEnd.plusDays(1).plusMonths(2),
                        finalizedOn == null ? null : finalizedOn.plusDays(1),
                        taxFiledOn == null ? null : taxFiledOn.plusDays(1))
                .filter(java.util.Objects::nonNull).max(Comparator.naturalOrder()).orElseThrow();
        return start.plusYears(RETENTION_YEARS);
    }
}
