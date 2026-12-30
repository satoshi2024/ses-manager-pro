package com.ses.entity.gl;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 償却資産の種類別明細書CSVの増減行の写し（追記専用、AC-16 #1580）。
 *
 * <p>増減だけを残す。翌年の「前回までの保有」は、年度ごとの最新の記録の増減を
 * 古い順に積み上げて復元する（増加で足し、減少で外す）。</p>
 */
@Data
@TableName("t_eltax_asset_export_line")
public class EltaxAssetExportLine {

    public static final int CHANGE_INCREASE = 1;
    public static final int CHANGE_DECREASE = 2;

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long exportId;
    private String tenantId;
    private Long legalEntityId;
    private Long assetId;
    private String assetCode;
    /** 1=増加・全資産 / 2=減少 */
    private Integer changeType;
    /** 減少の事由（1=売却 2=減失 3=移動 4=その他） */
    private Integer changeReason;
    private String assetName;
    private Integer depreciableType;
    private Integer quantity;
    private LocalDate acquisitionDate;
    private BigDecimal acquisitionCost;
    private Integer usefulLifeYears;
    private String reason;
    private LocalDateTime createdAt;
}
