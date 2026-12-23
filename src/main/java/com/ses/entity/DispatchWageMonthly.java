package com.ses.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import com.ses.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.math.BigDecimal;

/**
 * 派遣労働者に払った賃金の月次履歴（#1027）。
 * 同じ人・同じ月に派遣でない仕事があるときは派遣の分だけを入れてもらい、
 * 自動で按分しない。賞与は支払った月に入れる。
 * {@code importKey} はCSV取込の自然キーhashで、同じファイルの再取込で
 * 2倍にならないための一意キー（手入力・freeeはNULL）。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("t_dispatch_wage_monthly")
public class DispatchWageMonthly extends BaseEntity {

    /** 入れ方: CSV取込。 */
    public static final String SOURCE_CSV = "CSV";
    /** 入れ方: 手入力。 */
    public static final String SOURCE_MANUAL = "MANUAL";
    /** 入れ方: freee（取込自体は後で足す。値だけ先に用意する）。 */
    public static final String SOURCE_FREEE = "FREEE";

    private String tenantId;

    private Long engineerId;

    /** 派遣契約ID（任意）。賞与など実績の無い月に払った分は契約を指定する。 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long contractId;

    /** 対象月（YYYY-MM）。 */
    private String targetMonth;

    /** 賃金の総額（円。手当・賞与を含む派遣の分だけ）。 */
    private BigDecimal wageAmount;

    /** 対象の労働時間（時間）。 */
    private BigDecimal laborHours;

    /** CSV / MANUAL / FREEE。 */
    private String source;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String note;

    /** CSV取込の自然キーhash。 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String importKey;

    @Version
    private Integer version;
}
