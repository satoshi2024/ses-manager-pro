package com.ses.service;

import com.ses.dto.dispatch.LaborAgreementDto;
import com.ses.dto.dispatch.LaborAgreementSaveRequest;
import org.springframework.web.multipart.MultipartFile;

import java.time.LocalDate;
import java.util.List;

/**
 * 労使協定台帳（#1026「派遣管理」のタブ）。管理者とHRだけが読み書きできる。
 * 有効期間の終わりから3年は削除できない。終わる90・60・30日前に
 * HRへ通知する（同じ協定・同じ段階では1回だけ）。
 */
public interface LaborAgreementService {

    List<LaborAgreementDto> listAgreements();

    LaborAgreementDto createAgreement(LaborAgreementSaveRequest request);

    LaborAgreementDto updateAgreement(Long id, LaborAgreementSaveRequest request);

    void deleteAgreement(Long id);

    /** 協定書PDFを文書台帳へ入れて台帳へ紐付ける。 */
    LaborAgreementDto uploadAgreementFile(Long id, MultipartFile file);

    /**
     * 終わる90・60・30日前の協定をHRへ通知する（重複なし）。
     * 通知生成の入口から日次で呼ぶ。戻り値は送った通知の件数。
     */
    int notifyExpiringAgreements(LocalDate today);
}
