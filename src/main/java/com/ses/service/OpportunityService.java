package com.ses.service;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.spring.service.IService;
import com.ses.dto.crm.OpportunityConversionDto;
import com.ses.dto.crm.OpportunityListDto;
import com.ses.dto.crm.OpportunitySaveRequest;
import com.ses.entity.Opportunity;

import java.util.List;

/** 商機サービス。状態機械と受注変換を一元管理する。 */
public interface OpportunityService extends IService<Opportunity> {

    /** 商機ステージを状態機械に従って変更する。 */
    Opportunity changeStage(Long id, String newStage, String lostReason, Integer expectedVersion);

    /** 受注済み商機を案件・見積へ冪等変換する。 */
    OpportunityConversionDto convertToProjectAndQuotation(Long id);

    /** 既存提案forecastへ移った商機を除いた、商機forecastの母集団を取得する。 */
    List<Opportunity> listForecastCandidates();

    List<OpportunityListDto> listForScreen(String stage, Long ownerUserId);

    Page<OpportunityListDto> pageForScreen(String stage, Long ownerUserId, long current, long size);

    default Page<OpportunityListDto> pageForScreen(String stage, Long ownerUserId, Long customerId,
                                                    long current, long size) {
        return pageForScreen(stage, ownerUserId, current, size);
    }

    Opportunity createBasic(OpportunitySaveRequest request);

    Opportunity updateBasic(Long id, OpportunitySaveRequest request);

    /** 画面からの削除（#1594）。変換済み・提案のある商機は拒否する。 */
    void deleteOpportunity(Long id, Integer expectedVersion);
}
