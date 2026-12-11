package com.ses.service;

import com.ses.service.resume.parse.WorkbookGrid;

import java.util.Optional;

/**
 * 表形式のファイル（xlsx/xls）を、行・列・結合セルを保ったまま読み出す。
 * スキルシートの規則解析で、表の構造（凡例・スキル表・業務経歴の表）を使うためのもの。
 */
public interface DocumentGridExtractor {

    /**
     * @param storedFileName 保存ファイル名
     * @param ext            拡張子（xlsx/xls）
     * @return 格子。表形式でないファイル・読めないファイルは空
     */
    Optional<WorkbookGrid> extractGrid(String storedFileName, String ext);
}
