package com.ses.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * ポータル利用規約の版と本文（t_portal_terms_version、#1204）。
 * append-only（版ごとに1行。UNIQUE(version)で同じ版の上書きを防ぐ）。
 * 現行版の指針は従来どおり m_system_config の portal.terms.current-version で、
 * 本文はこのテーブルの当該版の行が正。行が無い版（V261以前に発行された版）は
 * プログラム既定の本文（messages の portal.terms.body.*）で表示する。
 */
@Data
@TableName("t_portal_terms_version")
public class PortalTermsVersion {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 利用規約version（数字文字列） */
    private String version;

    /** 利用規約本文（管理者が画面で編集して発行した本文） */
    private String body;

    /** 本文のSHA-256 hash */
    private String bodyHash;

    /** 発行者（内部sys_user ID。取得できない場合はNULL） */
    private Long publishedBy;

    /** 発行日時 */
    private LocalDateTime publishedAt;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;
}
