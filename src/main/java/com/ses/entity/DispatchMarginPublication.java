package com.ses.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.ses.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;

/**
 * マージン率等の情報提供を公開した場所の記録（#1523）。確定snapshot 1件に何件でも付けられる。
 * 同時に触ったときの確認は、親の {@link DispatchMarginSnapshot#getVersion()} で行う。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("t_dispatch_margin_publication")
public class DispatchMarginPublication extends BaseEntity {

    /** 会社のサイト。 */
    public static final String PLACE_COMPANY_SITE = "COMPANY_SITE";
    /** 人材サービス総合サイト。 */
    public static final String PLACE_JINZAI_SERVICE_SITE = "JINZAI_SERVICE_SITE";
    /** その他。 */
    public static final String PLACE_OTHER = "OTHER";
    /** 種類の記録なし。V280で移した行だけが持ち、画面からは選べない。 */
    public static final String PLACE_UNSPECIFIED = "UNSPECIFIED";

    private String tenantId;
    private Long snapshotId;
    private String placeType;
    /** 公開した日。V280で移した行だけ空があり得る。 */
    private LocalDate publishedDate;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String publishedUrl;
    /** 記録した人（最後に直した人）。 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long publishedBy;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String publishedByName;
}
