package com.ses.privacy.production.retention.hold;

import com.ses.privacy.production.provider.AiLogProvider;
import com.ses.privacy.production.provider.DocumentFileProvider;
import com.ses.privacy.production.provider.EngineerProfileProvider;
import com.ses.privacy.production.provider.IngestionTextProvider;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

/**
 * NF07 hold の gate に接続した破壊的経路（production-bridge-phased-plan.md §3.4.1 の D1〜D10。A1H-2。D19 は #698 で追加）。
 * D7（integration hub の record purge）・D9（外部 API の read snapshot の purge）は Integration Hub ごと削除した。
 *
 * <p>経路ごとに、接続点の source（{@code src/main/java} からの相対 path）と、その経路が判定する data element を宣言する。
 * {@code PrivacyHoldPathClassificationTest} がこの宣言から逆に、各接続点が実際に gate を呼ぶこと（source にこの定数がある
 * こと）と、宣言した data element が catalog の seed（V196・V197）で UNKNOWN でないこと（C-2-2）を固定する。
 * D8（nonce）は個人情報を含まないため接続しない（宣言も持たない）。D10 は hold の対象そのものの保存名を守る provider で、
 * 固定の data element を持たない。
 */
public enum PrivacyHoldPath {

    /** 文書の廃棄執行（{@code DocumentServiceImpl#executeDisposal}。手動、同じ tx で 409）。 */
    D1("com/ses/service/impl/DocumentServiceImpl.java", documentElements()),
    /** 文書の廃棄申請（{@code DocumentServiceImpl#requestDisposal}。手動、同じ tx で 409）。 */
    D2("com/ses/service/impl/DocumentServiceImpl.java", documentElements()),
    /** 保存期限文書の廃棄候補の抽出（{@code DocumentRetentionJob}。tenant ごとに1回 snapshot）。 */
    D3("com/ses/service/job/DocumentRetentionJob.java", documentElements()),
    /** 履歴取込の原本・抽出本文の purge（{@code ResumeRetentionCleanupServiceImpl}）。 */
    D4("com/ses/service/impl/ResumeRetentionCleanupServiceImpl.java",
            List.of(IngestionTextProvider.RESUME_ORIGINAL, IngestionTextProvider.RESUME_TEXT)),
    /** BP 空き取込の抽出本文の消去（{@code ResumeRetentionCleanupServiceImpl}。D4 と同じ snapshot）。 */
    D5("com/ses/service/impl/ResumeRetentionCleanupServiceImpl.java", List.of(IngestionTextProvider.BP_TEXT)),
    /** AI 推薦の redacted summary の purge（{@code AiRecommendationRetentionServiceImpl}。scheduler の Bean に依存しない）。 */
    D6("com/ses/service/ai/impl/AiRecommendationRetentionServiceImpl.java", List.of(AiLogProvider.REDACTED_SUMMARY)),
    /** 孤児 file の清掃（{@code FileCleanupService}。{@link PrivacyHoldFileReferenceProvider} が hold の対象の保存名を守る）。 */
    D10("com/ses/privacy/production/retention/hold/PrivacyHoldFileReferenceProvider.java", List.of()),
    /** 資格番号の保存期限の破棄（{@code CertificationNumberRetentionService}。tenant ごとに1回 snapshot。#698）。 */
    D19("com/ses/service/certification/CertificationNumberRetentionService.java",
            List.of(EngineerProfileProvider.CERTIFICATION_PII));

    private final String connectionPoint;
    private final List<String> dataElements;

    PrivacyHoldPath(String connectionPoint, List<String> dataElements) {
        this.connectionPoint = connectionPoint;
        this.dataElements = List.copyOf(dataElements);
    }

    /** 接続点の source（{@code src/main/java} からの相対 path）。 */
    public String connectionPoint() {
        return connectionPoint;
    }

    /** 経路が判定する data element（文書の経路は全ての文書種別）。 */
    public List<String> dataElements() {
        return dataElements;
    }

    /** 文書種別の data element（{@code DOCUMENT:<document_type>}）。 */
    public static String documentElement(String documentType) {
        return documentType == null || documentType.isBlank() ? DocumentFileProvider.UNRESOLVED_ELEMENT
                : DocumentFileProvider.ELEMENT_PREFIX + documentType;
    }

    private static List<String> documentElements() {
        List<String> elements = new ArrayList<>();
        for (String type : new TreeSet<>(DocumentFileProvider.DOCUMENT_TYPE_RULES.keySet())) {
            elements.add(DocumentFileProvider.ELEMENT_PREFIX + type);
        }
        return elements;
    }
}
