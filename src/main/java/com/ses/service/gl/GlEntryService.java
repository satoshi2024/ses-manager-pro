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

import java.util.List;

/** 仕訳（下書き・確定・取消・訂正・ひな形・証憑）サービス。 */
public interface GlEntryService {

    List<DraftView> listDrafts(Long legalEntityId);

    DraftView getDraft(Long draftId);

    DraftView createDraft(DraftSaveRequest request);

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
