package com.ses.service;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.dto.crm.LeadConversionDto;
import com.ses.dto.crm.LeadSaveRequest;
import com.ses.entity.Lead;

import java.util.List;

/** リードの可視性・重複候補・冪等転換を一元管理するサービス。 */
public interface LeadService {
    List<Lead> list(String status, String companyName);
    Page<Lead> page(String status, String companyName, long current, long size);
    Lead getVisible(Long id);
    Lead create(LeadSaveRequest request);
    Lead update(Long id, LeadSaveRequest request);
    List<Lead> duplicateCandidates(String companyName, String contactEmail, String contactPhone, Long excludeId);
    /** 削除（#1594）。転換済・破棄のリードも消せる。作った顧客・商機は残る。 */
    void delete(Long id, Integer expectedVersion);
    LeadConversionDto convert(Long id, Integer expectedVersion);
}
