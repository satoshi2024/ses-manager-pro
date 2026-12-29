package com.ses.service.gl;

import com.ses.dto.gl.GlFixedAssetDtos.Beppyo16SummaryView;
import com.ses.dto.gl.GlFixedAssetDtos.BsReconciliationView;
import com.ses.dto.gl.GlFixedAssetDtos.DeferralDraftRunResult;
import com.ses.dto.gl.GlFixedAssetDtos.DeferralSaveRequest;
import com.ses.dto.gl.GlFixedAssetDtos.DeferralView;
import com.ses.dto.gl.GlFixedAssetDtos.DepreciationHistoryView;
import com.ses.dto.gl.GlFixedAssetDtos.DepreciationPreviewItem;
import com.ses.dto.gl.GlFixedAssetDtos.DepreciationRunRequest;
import com.ses.dto.gl.GlFixedAssetDtos.DepreciationRunResult;
import com.ses.dto.gl.GlFixedAssetDtos.DisposalRequest;
import com.ses.dto.gl.GlFixedAssetDtos.DisposalResult;
import com.ses.dto.gl.GlFixedAssetDtos.FixedAssetSaveRequest;
import com.ses.dto.gl.GlFixedAssetDtos.FixedAssetView;
import com.ses.dto.gl.GlFixedAssetDtos.LinkableMAssetView;
import com.ses.entity.gl.GlDepreciationRate;

import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/** 固定資産台帳・減価償却・前払費用・繰延資産（AC-11 #1575）サービス。 */
public interface GlFixedAssetService {

    GlDepreciationCalculator.TreatmentEvaluation evaluateTreatments(
            Long legalEntityId, BigDecimal acquisitionCost, LocalDate acquisitionDate,
            String assetKind, LocalDate inServiceDate, Long excludeAssetId);

    List<GlDepreciationRate> listRates();

    List<LinkableMAssetView> listLinkableMAssets(Long legalEntityId);

    List<FixedAssetView> listAssets(Long legalEntityId);

    FixedAssetView getAsset(Long id);

    FixedAssetView createAsset(FixedAssetSaveRequest request);

    FixedAssetView updateAsset(Long id, FixedAssetSaveRequest request);

    void deleteAsset(Long id);

    List<DepreciationPreviewItem> previewDepreciation(DepreciationRunRequest request);

    DepreciationRunResult runDepreciation(DepreciationRunRequest request);

    List<DepreciationHistoryView> listDepreciationHistory(Long legalEntityId, Long periodId);

    DisposalResult disposeAsset(Long id, DisposalRequest request);

    BsReconciliationView reconcileWithBalanceSheet(Long legalEntityId, Long periodId);

    Beppyo16SummaryView getBeppyo16Summary(Long legalEntityId, Long periodId);

    List<DeferralView> listDeferrals(Long legalEntityId);

    DeferralView createDeferral(DeferralSaveRequest request);

    DeferralView updateDeferral(Long id, DeferralSaveRequest request);

    void deleteDeferral(Long id);

    DeferralDraftRunResult generateDeferralDrafts(Long legalEntityId, String workMonth);

    void writeFixedAssetCsv(Long legalEntityId, Long periodId, String encoding, OutputStream out) throws IOException;

    byte[] buildFixedAssetPdf(Long legalEntityId, Long periodId);
}
