package com.ses.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import com.ses.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 要員空き状況メール取込ジョブエンティティ
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("t_bp_availability_ingestion")
public class BpAvailabilityIngestion extends BaseEntity {

    private Long legalEntityId;

    private String originalFileName;
    private String storedFileName;
    private String fileExt;
    private String status;
    private String extractedText;
    private String parsedJson;
    private String aiProvider;
    private String aiModel;
    private String errorMessage;
    private Long convertedAvailabilityId;
    private String reviewNote;

    /** 解析・レビュー・確定の状態CAS用バージョン（#1694）。全ての業務更新で +1 する。 */
    @Version
    private Integer version;

    /** 同一メール二重取込の検知用ハッシュ（#1447）。原文から逆算できないよう画面・APIには出さない。 */
    @com.fasterxml.jackson.annotation.JsonIgnore
    private String contentHash;

    @TableField(fill = FieldFill.INSERT)
    private Long createdBy;
}
