package com.ses.service;

import com.ses.dto.dispatch.DispatchOfficeSaveRequest;
import com.ses.dto.common.OptionDto;
import com.ses.entity.DispatchOffice;

import java.util.List;

/**
 * 派遣元事業所マスタ（#1020「派遣管理」）。
 * 賃金・待遇・苦情を扱う画面の土台のため、読み書きとも管理者とHRだけに限る。
 * 画面・menu・action権限で隠すだけでなく、ここでも必ず確かめる。
 */
public interface DispatchOfficeService {

    List<DispatchOffice> listOffices();

    /** 事業所に付けられる法人（登録済みの発行法人プロフィール）。idは法人ID、nameは正式名称。 */
    List<OptionDto> listLegalEntities();

    DispatchOffice createOffice(DispatchOfficeSaveRequest request);

    DispatchOffice updateOffice(Long id, DispatchOfficeSaveRequest request);

    /** 使用中（profileが参照中）の事業所は理由付き409で拒み、無効化を促す。versionが無い・古い削除も409。 */
    void deleteOffice(Long id, Integer version);
}
