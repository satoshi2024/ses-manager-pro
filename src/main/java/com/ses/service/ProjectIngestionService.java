package com.ses.service;

import com.baomidou.mybatisplus.spring.service.IService;
import com.ses.dto.projectingestion.ReviewedProjectDto;
import com.ses.entity.ProjectIngestion;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.springframework.web.multipart.MultipartFile;

/**
 * 案件メール取込サービス。
 */
public interface ProjectIngestionService extends IService<ProjectIngestion> {

    Page<ProjectIngestion> pageForCurrentTenant(Page<ProjectIngestion> page, String status);

    ProjectIngestion getForCurrentTenant(Long id);

    /**
     * アップロードされたファイルからジョブを作成し、非同期で解析を開始する。
     */
    ProjectIngestion createJob(MultipartFile file);

    /**
     * 貼付テキストからジョブを作成し、非同期で解析を開始する。
     */
    ProjectIngestion createJobFromPaste(String text);

    /**
     * 指定されたジョブの抽出・解析を非同期で行う（再解析用も兼ねる）。
     */
    void parseAsync(Long id, String tenantId);

    /**
     * 非同期実行へtenantと法人IDを明示的に引き渡す。SecurityContextに依存しない。
     */
    void parseAsync(Long id, String tenantId, Long expectedLegalEntityId);

    /**
     * 操作利用者（作成者・再解析者）を非同期解析へ引き継ぐ（#819）。
     * AI外部送信の利用者上限と監査主体に使う。nullならjob作成者へ倒す。
     */
    default void parseAsync(Long id, String tenantId, Long expectedLegalEntityId, Long operatorUserId) {
        parseAsync(id, tenantId, expectedLegalEntityId);
    }

    /**
     * 失敗/要確認状態のジョブを再解析キューに入れる。
     */
    void reparse(Long id);

    /**
     * レビュー結果を一時保存する。
     */
    void saveReview(Long id, ReviewedProjectDto dto);

    /**
     * レビュー結果を確定し、Projectエンティティを生成する。
     * @return 生成された Project の ID
     */
    Long confirm(Long id, ReviewedProjectDto dto);

    /**
     * 取込を却下する。
     */
    void reject(Long id, String reason);
}
