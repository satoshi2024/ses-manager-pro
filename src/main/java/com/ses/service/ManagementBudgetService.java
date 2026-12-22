package com.ses.service;

import com.baomidou.mybatisplus.spring.service.IService;
import com.ses.dto.csv.CsvImportResultDto;
import com.ses.entity.ManagementBudget;
import org.springframework.web.multipart.MultipartFile;

import java.time.LocalDate;
import java.util.List;

/** 管理会計予算サービス。 */
public interface ManagementBudgetService extends IService<ManagementBudget> {

    ManagementBudget upsert(ManagementBudget budget, Integer expectedVersion);

    List<ManagementBudget> listByMonth(LocalDate budgetMonth);

    /**
     * 予算CSVを行ごとに検証し、正しい行だけを取り込む。既存行はversion付きupsertする。
     * 失敗した行は行番号と理由を返す。値が全部空の行は飛ばす。
     *
     * @param file CSVファイル
     * @return 取込件数と失敗した行
     */
    CsvImportResultDto importFromCsv(MultipartFile file);
}
