package com.ses.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.ses.entity.CostCenter;

import java.io.Serializable;

/** 原価部門マスタサービス。 */
public interface CostCenterService extends IService<CostCenter> {

    boolean deactivate(Long costCenterId);

    /** 原価部門の法人の番号を、違うものだけ書き換える（版番号の CAS。組織の一括の割当てと同じ transaction で呼ぶ）。 */
    void assignLegalEntity(java.util.List<CostCenter> costCenters, Long legalEntityId);

    @Override
    boolean removeById(Serializable id);
}
