-- ============================================================
-- V235: スキルシート改修（#830）
-- 職務要約・自己PR（t_engineer）と、担当工程・環境（t_engineer_career）の列。
-- 技術サマリのカテゴリは既存の m_skill_tag.category を使うため列追加は無い。
-- 保有資格は既存の t_engineer_certification（有効なもの）から出す。
-- V231〜V234 は並行branch（#827 / #828 / #825 / #829）の予約番号。
-- ============================================================

ALTER TABLE t_engineer
    ADD COLUMN career_summary TEXT NULL COMMENT '職務要約（スキルシート用）' AFTER resume_summary,
    ADD COLUMN self_pr TEXT NULL COMMENT '自己PR（スキルシート用）' AFTER career_summary;

ALTER TABLE t_engineer_career
    ADD COLUMN phases VARCHAR(200) NULL
        COMMENT '担当工程の正規コード（カンマ区切り。REQUIREMENT/BASIC_DESIGN/DETAIL_DESIGN/DEVELOPMENT/TEST/OPERATION）'
        AFTER team_size,
    ADD COLUMN os VARCHAR(200) NULL COMMENT '環境 OS（スキルシート用）' AFTER phases,
    ADD COLUMN db VARCHAR(200) NULL COMMENT '環境 DB（スキルシート用）' AFTER os,
    ADD COLUMN framework VARCHAR(200) NULL COMMENT '環境 フレームワーク（スキルシート用）' AFTER db;
