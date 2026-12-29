package com.ses.service.gl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.ses.common.exception.BusinessException;
import com.ses.config.gl.GeneralLedgerProperties;
import com.ses.entity.Document;
import com.ses.entity.DocumentDisposalRequest;
import com.ses.entity.gl.GlPeriod;
import com.ses.mapper.DocumentDisposalRequestMapper;
import com.ses.mapper.DocumentMapper;
import com.ses.mapper.gl.GlPeriodMapper;
import com.ses.service.document.DocumentEligibilityService;
import com.ses.service.security.epoch.AuthorizationEpochFence;
import com.ses.privacy.production.retention.hold.PrivacyHoldTestGuards;
import com.ses.service.job.DocumentRetentionJob;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 会計の資料は、期の申告期限の翌日から10年を過ぎるまで廃棄の候補にも申請にもならない（AC-15 #1579）。
 * 時計を進めて、廃棄の入口（定時の処理・申請・執行）を実物の {@link DocumentEligibilityService} で確かめる。
 */
class GlRetentionPolicyTest {

    private static final ZoneId TOKYO = ZoneId.of("Asia/Tokyo");
    /** 期末 2030-03-31 → 翌日から2月を経過した日 2030-06-01 → 10年。 */
    private static final LocalDate START = LocalDate.of(2030, 6, 1);

    private final GlPeriodMapper periodMapper = mock(GlPeriodMapper.class);
    private final DocumentMapper documentMapper = mock(DocumentMapper.class);
    private final DocumentDisposalRequestMapper disposalMapper = mock(DocumentDisposalRequestMapper.class);
    private final GeneralLedgerProperties properties = new GeneralLedgerProperties();
    private DocumentEligibilityService eligibility;

    @BeforeAll
    static void initTableInfo() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, Document.class);
        TableInfoHelper.initTableInfo(assistant, DocumentDisposalRequest.class);
        TableInfoHelper.initTableInfo(assistant, GlPeriod.class);
    }

    @BeforeEach
    void setUp() {
        properties.setEnabled(true);
        eligibility = new DocumentEligibilityService(documentMapper, disposalMapper, mock(AuthorizationEpochFence.class));
        ReflectionTestUtils.setField(eligibility, "glRetentionPolicy", new GlRetentionPolicy(properties, periodMapper));
        when(periodMapper.selectList(any())).thenReturn(List.of(period()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"INVOICE_OUT", "INVOICE_IN", "BP_SUBMISSION", "RECEIPT", "CONTRACT", "GL_PERIOD_ARCHIVE"})
    void 時計を7年と9年11か月進めても残り10年を過ぎてから初めて廃棄の候補になる(String type) {
        // 文書種別の保存期限は、取引日から計算した分が先に過ぎている。
        Document document = document(type, LocalDate.of(2029, 4, 10), LocalDate.of(2036, 4, 10));

        for (LocalDate today : List.of(START.plusYears(7), START.plusYears(9).plusMonths(11),
                START.plusYears(10).minusDays(1))) {
            assertThat(runJob(document, today)).as(type + " " + today).isFalse();
            assertThatThrownBy(() -> requestDisposal(document, today)).as(type + " " + today)
                    .isInstanceOfSatisfying(BusinessException.class, e -> {
                        assertThat(e.getMessageKey()).isEqualTo("error.document.accountingRetention");
                        assertThat(e.getArgs()).containsExactly("2040-06-01");
                    });
        }
        assertThat(runJob(document, START.plusYears(10))).isTrue();
        assertThat(requestDisposal(document, START.plusYears(10))).isNotNull();
    }

    @Test
    void 確定や申告が遅れた期はその翌日から10年にする() {
        GlPeriod period = period();
        period.setFinalizedAt(LocalDateTime.of(2030, 7, 10, 9, 0));
        assertThat(GlRetentionPolicy.disposableFrom(period)).isEqualTo(LocalDate.of(2040, 7, 11));
        period.setTaxFiledDate(LocalDate.of(2030, 7, 31));
        assertThat(GlRetentionPolicy.disposableFrom(period)).isEqualTo(LocalDate.of(2040, 8, 1));
    }

    @Test
    void 期が見つからない文書は最長の期間だったとして計算する() {
        when(periodMapper.selectList(any())).thenReturn(List.of());
        GlRetentionPolicy policy = new GlRetentionPolicy(properties, periodMapper);
        // 2029-04-10 から1年の期とみなし、期末 2030-04-09 → 2030-06-10 → 10年
        assertThat(policy.disposableFrom(document("INVOICE_OUT", LocalDate.of(2029, 4, 10), null)))
                .isEqualTo(LocalDate.of(2040, 6, 10));
        Document unknownDate = document("INVOICE_OUT", null, null);
        assertThat(policy.disposableFrom(unknownDate)).isEqualTo(LocalDate.MAX);
    }

    @Test
    void 会計でない文書とスイッチOFFは従来の保存期限だけで動く() {
        GlRetentionPolicy policy = new GlRetentionPolicy(properties, periodMapper);
        assertThat(policy.disposableFrom(document("SKILL_SHEET", LocalDate.of(2029, 4, 10), null))).isNull();

        properties.setEnabled(false);
        Document invoice = document("INVOICE_OUT", LocalDate.of(2029, 4, 10), LocalDate.of(2036, 4, 10));
        assertThat(policy.disposableFrom(invoice)).isNull();
        assertThat(runJob(invoice, LocalDate.of(2036, 4, 10))).isTrue();
    }

    private boolean runJob(Document document, LocalDate today) {
        org.mockito.Mockito.clearInvocations(disposalMapper);
        when(documentMapper.selectList(any())).thenReturn(List.of(document));
        when(documentMapper.selectOne(any())).thenReturn(document);
        DocumentRetentionJob job = new DocumentRetentionJob(documentMapper, eligibility,
                PrivacyHoldTestGuards.noHoldsGuard());
        ReflectionTestUtils.setField(job, "clock", clock(today));
        job.processExpiredDocuments();
        boolean registered = !org.mockito.Mockito.mockingDetails(disposalMapper).getInvocations().stream()
                .filter(i -> i.getMethod().getName().equals("insert")).toList().isEmpty();
        if (!registered) {
            verify(disposalMapper, never()).insert(any(DocumentDisposalRequest.class));
        }
        return registered;
    }

    private DocumentDisposalRequest requestDisposal(Document document, LocalDate today) {
        ReflectionTestUtils.setField(eligibility, "clock", clock(today));
        when(documentMapper.selectOne(any())).thenReturn(document);
        return eligibility.requestDisposal(document.getTenantId(), document.getId(), 1L, "試験");
    }

    private static Clock clock(LocalDate today) {
        return Clock.fixed(today.atTime(9, 0).atZone(TOKYO).toInstant(), TOKYO);
    }

    private static GlPeriod period() {
        GlPeriod period = new GlPeriod();
        period.setStartDate(LocalDate.of(2029, 4, 1));
        period.setEndDate(LocalDate.of(2030, 3, 31));
        return period;
    }

    private static Document document(String type, LocalDate transactionDate, LocalDate retentionUntil) {
        Document document = new Document();
        document.setId(10L);
        document.setTenantId("default");
        document.setLegalEntityId("9301");
        document.setDocumentType(type);
        document.setStatus("CONFIRMED");
        document.setLegalHoldFlag(0);
        document.setTransactionDate(transactionDate);
        document.setRetentionUntil(retentionUntil);
        return document;
    }
}
