package com.ses.service.gl;

import com.ses.dto.gl.GlJournalDtos.AttachmentView;
import com.ses.dto.gl.GlJournalDtos.CorrectRequest;
import com.ses.dto.gl.GlJournalDtos.DraftSaveRequest;
import com.ses.dto.gl.GlJournalDtos.DraftView;
import com.ses.dto.gl.GlJournalDtos.EntryView;
import com.ses.dto.gl.GlJournalDtos.ReverseRequest;
import com.ses.dto.gl.GlJournalDtos.TemplateView;
import org.springframework.core.io.Resource;
import org.springframework.web.multipart.MultipartFile;

import java.time.LocalDate;
import java.util.List;

/** 仕訳（下書き・確定・取消・訂正・ひな形・証憑）サービス。 */
public interface GlEntryService {

    /** 決算画面が作成し、取消のみ手動で許可する source_type（訂正は不可・取消後に決算画面で再作成）。 */
    String SRC_YEAR_END_TAX_SETTLEMENT = "YEAR_END_TAX_SETTLEMENT";
    String SRC_YEAR_END_INCOME_TAX = "YEAR_END_INCOME_TAX";
    /** 決算画面の「剰余金の配当の下書き」。株主資本等変動計算書の配当の行は、この種類の仕訳だけから作る（#1611）。 */
    String SRC_DIVIDEND = "DIVIDEND";
    /** 固定資産の償却（期中の除売却前の償却を含む）・除売却・前払費用の振替。訂正はできず、取消だけができる（GL-R12）。 */
    String SRC_FIXED_ASSET_DEPRECIATION = "FIXED_ASSET_DEPRECIATION";
    String SRC_FIXED_ASSET_DISPOSAL = "FIXED_ASSET_DISPOSAL";
    String SRC_DEFERRAL_TRANSFER = "DEFERRAL_TRANSFER";

    /** 自動仕訳エンジンから確定仕訳を登録するためのコマンド（認証コンテキスト不要）。 */
    record AutoEntryCommand(
            String tenantId,
            Long legalEntityId,
            LocalDate transactionDate,
            String entryType,
            String summary,
            String sourceType,
            Long sourceId,
            String sourceEvent,
            int priorMonthFlag,
            String reason,
            List<com.ses.dto.gl.GlJournalDtos.LineRequest> lines,
            Long actorId,
            String actorName
    ) {
    }

    /** 自動仕訳エンジン経由で確定仕訳を登録する（期間ロック・採番・スナップショット・DB再集計を共用）。 */
    com.ses.entity.gl.GlEntry postAutoEntry(AutoEntryCommand command);

    /** 自動仕訳の反対仕訳（取消）を登録する（元明細スナップショットを反対側へ複写、1回限り）。 */
    com.ses.entity.gl.GlEntry reverseAutoEntry(String tenantId, Long legalEntityId, Long originalEntryId,
                                               String sourceType, Long sourceId, String sourceEvent,
                                               LocalDate requestedDate, String reason,
                                               Long actorId, String actorName);

    /** 指定元データ・イベントの未取消の確定仕訳IDを新しい順に返す。 */
    List<Long> findActiveEntryIdsBySource(String tenantId, Long legalEntityId,
                                          String sourceType, Long sourceId, List<String> sourceEvents);

    /** 指定 source_type・source_event に一致する未取消の確定仕訳を返す（入金振替後のsource_id非依存検索用）。 */
    List<com.ses.entity.gl.GlEntry> findActiveEntriesBySourceEvent(String tenantId, Long legalEntityId,
                                                                   String sourceType, String sourceEvent);

    /** 指定 source_type・source_event 接頭辞に一致する未取消の確定仕訳を返す（振替仕訳の取消用）。 */
    List<com.ses.entity.gl.GlEntry> findActiveEntriesBySourceEventPrefix(String tenantId, Long legalEntityId,
                                                                         String sourceType, String sourceEventPrefix);

    List<DraftView> listDrafts(Long legalEntityId);

    DraftView getDraft(Long draftId);

    DraftView createDraft(DraftSaveRequest request);

    DraftView createDraftWithSource(DraftSaveRequest request, String sourceType, Long sourceId, String sourceEvent);

    DraftView updateDraft(Long draftId, DraftSaveRequest request);

    void deleteDraft(Long draftId);

    EntryView postDraft(Long draftId);

    EntryView postDraft(Long draftId, Integer expectedVersion);

    /** 画面やAPIから直接確定仕訳を登録する（内部で検証・ロック・採番・DB再集計）。 */
    EntryView postDirect(DraftSaveRequest request);

    EntryView getEntry(Long entryId);

    List<EntryView> findEntriesBySource(Long legalEntityId, String sourceType, Long sourceId);

    EntryView reverseEntry(Long entryId, ReverseRequest request);

    EntryView correctEntry(Long entryId, CorrectRequest request);

    List<TemplateView> listTemplates();

    int generateMonthlyRecurringDrafts(Long legalEntityId, String workMonth);

    /** スケジューラ用: テナント内の全法人に対して定期下書きを冪等に生成する。 */
    int generateMonthlyRecurringDraftsForTenant(String tenantId, String workMonth);

    AttachmentView uploadDraftAttachment(Long draftId, MultipartFile file);

    AttachmentView uploadEntryAttachment(Long entryId, MultipartFile file);

    record DownloadedAttachment(Resource resource, String originalName, String contentType) {
    }

    DownloadedAttachment downloadAttachment(Long attachmentId);
}
