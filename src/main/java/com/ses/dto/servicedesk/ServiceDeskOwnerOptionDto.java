package com.ses.dto.servicedesk;

/**
 * サービスデスク担当者候補（#333）。画面表示に必要な氏名と役割だけを返し、
 * ログインID（username）は開示しない。
 */
public record ServiceDeskOwnerOptionDto(Long id, String realName, String role) {
}
