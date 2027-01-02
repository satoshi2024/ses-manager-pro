package com.ses.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import com.ses.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * スキルシート取込ジョブエンティティ
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("t_resume_ingestion")
public class ResumeIngestion extends BaseEntity {

    /** 原本取込ジョブのtenant ownership。NULL legacy行は認可母集団に入れない。 */
    private String tenantId;

    /** 取込ジョブと確定先要員を同一法人へ束縛する。 */
    private Long legalEntityId;

    /** アップロード時の元ファイル名 */
    private String originalFileName;

    /** 同じ内容のファイルから作った他の取込の件数。アップロードの応答だけで返す（DB列ではない。#1834）。 */
    @com.baomidou.mybatisplus.annotation.TableField(exist = false)
    private Integer duplicateCount;

    /** 保存名（UUID.ext）。/api/files で参照 */
    private String storedFileName;

    /** 拡張子（pdf/xlsx/docx） */
    private String fileExt;

    /**
     * ステータス: 取込待ち/抽出中/要確認/確定済/却下/失敗
     */
    private String status;

    /** 抽出したプレーンテキスト（PIIを含む） */
    private String extractedText;

    /** AI構造化結果 + レビュー編集後の内容（JSON） */
    private String parsedJson;

    /** 解析に使ったプロバイダ */
    private String aiProvider;

    /** 解析に使ったモデル */
    private String aiModel;

    /** 失敗理由（サニタイズ済み） */
    private String errorMessage;

    /** 確定で生成した t_engineer.id */
    private Long convertedEngineerId;

    /** 候補者起点の場合の t_candidate.id（任意） */
    private Long candidateId;

    @Version
    private Integer version;

    /** レビュー担当メモ */
    private String reviewNote;

    /** 登録者ID（自動設定） */
    @TableField(fill = FieldFill.INSERT)
    private Long createdBy;
}
