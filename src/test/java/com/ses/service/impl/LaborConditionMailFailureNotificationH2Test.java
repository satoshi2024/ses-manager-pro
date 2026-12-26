package com.ses.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.dto.notification.NotificationDto;
import com.ses.entity.MailDelivery;
import com.ses.entity.Notification;
import com.ses.entity.SysUser;
import com.ses.mapper.NotificationMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.EmailTemplateService;
import com.ses.service.NotificationService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.MailSendException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 労働条件通知書のメール交付失敗を HR に知らせる通知（#1368、PR #1424 review 中2）。
 *
 * <p>以前は管理者と同じ {@code MAIL_FAILED}（user メニュー結び付け・監査ログへのリンク）で
 * HR 宛にも作っていたため、user メニューを持たない HR の一覧・未読に出なかった。
 * HR 宛は専用種別 {@code LABOR_CONDITION_MAIL_FAILED} とし、HR が持つ
 * labor-contract-deadlines メニューに結び付けて労働条件の画面へリンクする。
 * 管理者宛は従来どおり {@code MAIL_FAILED}・監査ログのままであること、
 * 労働条件通知書以外のメール失敗では HR に通知しないことも合わせて確かめる。</p>
 */
@SpringBootTest
@ActiveProfiles("test")
@Sql(scripts = "/sql/engineer-schema-h2.sql")
@Transactional
class LaborConditionMailFailureNotificationH2Test {

    @Autowired
    private NotificationService notificationService;
    @Autowired
    private NotificationMapper notificationMapper;
    @Autowired
    private SysUserMapper sysUserMapper;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    private SysUser admin;
    private SysUser hr;

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        ensureLaborContractDeadlinesMenuForHr();
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        admin = insertUser("labor_mail_admin_" + suffix, "管理者");
        hr = insertUser("labor_mail_hr_" + suffix, "HR");
    }

    @AfterEach
    void tearDown() {
        AccountingTenantContextHolder.clear();
    }

    /** V268 の seed（labor-contract-deadlines メニューと HR への付与）を前提として揃える。 */
    private void ensureLaborContractDeadlinesMenuForHr() {
        jdbcTemplate.update("INSERT INTO m_menu (menu_key, menu_name, path_prefix, api_prefix, sort_order) "
                + "SELECT 'labor-contract-deadlines', '雇用契約の期限', "
                + "'/labor-contract-deadlines', '/api/labor-conditions', 268 "
                + "WHERE NOT EXISTS (SELECT 1 FROM m_menu WHERE menu_key = 'labor-contract-deadlines')");
        jdbcTemplate.update("INSERT INTO t_role_menu (role, menu_id) "
                + "SELECT 'HR', m.id FROM m_menu m WHERE m.menu_key = 'labor-contract-deadlines' "
                + "AND NOT EXISTS (SELECT 1 FROM t_role_menu x WHERE x.role = 'HR' AND x.menu_id = m.id)");
    }

    private SysUser insertUser(String username, String role) {
        SysUser user = new SysUser();
        user.setTenantId("default");
        user.setUsername(username);
        user.setPassword("password");
        user.setRealName(username);
        user.setRole(role);
        user.setStatus(1);
        sysUserMapper.insert(user);
        return user;
    }

    @SuppressWarnings("unchecked")
    private MailServiceImpl mailServiceWithFailingSender() {
        JavaMailSender sender = mock(JavaMailSender.class);
        doThrow(new MailSendException("smtp failure")).when(sender).send(any(SimpleMailMessage.class));
        ObjectProvider<JavaMailSender> senderProvider = mock(ObjectProvider.class);
        when(senderProvider.getIfAvailable()).thenReturn(sender);
        ObjectProvider<NotificationService> notificationProvider = mock(ObjectProvider.class);
        doAnswer(invocation -> {
            invocation.<Consumer<NotificationService>>getArgument(0).accept(notificationService);
            return null;
        }).when(notificationProvider).ifAvailable(any());
        MailServiceImpl service = new MailServiceImpl(mock(EmailTemplateService.class),
                senderProvider, notificationProvider, "smtp.example.com", "noreply@example.com");
        ReflectionTestUtils.setField(service, "sysUserMapper", sysUserMapper);
        return service;
    }

    private void failSend(String purpose) {
        MailDelivery delivery = new MailDelivery();
        delivery.setId(System.nanoTime());
        delivery.setRecipient("worker@example.com");
        delivery.setSubject("労働条件通知書");
        delivery.setBody("本文");
        delivery.setStatus("QUEUED");
        delivery.setPurpose(purpose);
        mailServiceWithFailingSender().executeSend(delivery, "default");
        assertEquals("FAILED", delivery.getStatus());
    }

    private List<Notification> storedFor(Long recipientUserId, String type) {
        return notificationMapper.selectList(new LambdaQueryWrapper<Notification>()
                .eq(Notification::getTenantId, "default")
                .eq(Notification::getRecipientUserId, recipientUserId)
                .eq(Notification::getType, type));
    }

    private List<NotificationDto> listFor(Long userId, String type) {
        return notificationMapper.selectPageForUserByTenant("default", userId, type, null, 100, 0);
    }

    @Test
    void 労働条件通知書のメール交付失敗はHRの一覧と未読に出る() {
        failSend("LABOR_CONDITION_NOTICE");

        // HR宛の行は専用種別・HRが持つメニュー・労働条件の画面へのリンクで作られる。
        List<Notification> hrRows = storedFor(hr.getId(), "LABOR_CONDITION_MAIL_FAILED");
        assertEquals(1, hrRows.size());
        assertEquals("labor-contract-deadlines", hrRows.get(0).getMenuKey());
        assertEquals("/labor-contract-deadlines", hrRows.get(0).getLinkUrl());
        assertTrue(storedFor(hr.getId(), "MAIL_FAILED").isEmpty(),
                "HR宛に user メニュー結び付けの MAIL_FAILED を作らない");

        // HRの一覧・未読数・既読可否（実SQL）に出る。
        List<NotificationDto> hrList = listFor(hr.getId(), "LABOR_CONDITION_MAIL_FAILED");
        assertEquals(List.of(hrRows.get(0).getId()),
                hrList.stream().map(NotificationDto::getId).toList());
        assertEquals("/labor-contract-deadlines", hrList.get(0).getLinkUrl());
        assertEquals(1L, notificationMapper.countPageForUserByTenant(
                "default", hr.getId(), "LABOR_CONDITION_MAIL_FAILED", true));
        assertTrue(notificationMapper.countUnreadByTenant("default", hr.getId()) >= 1L);
        assertEquals(1L, notificationMapper.countVisibleByTenant(
                "default", hrRows.get(0).getId(), hr.getId()));

        // 管理者宛は従来どおり MAIL_FAILED・監査ログへのリンクで、一覧にも出る。
        List<Notification> adminRows = storedFor(admin.getId(), "MAIL_FAILED");
        assertEquals(1, adminRows.size());
        assertEquals("/audit-log", adminRows.get(0).getLinkUrl());
        assertTrue(listFor(admin.getId(), "MAIL_FAILED").stream()
                .anyMatch(dto -> adminRows.get(0).getId().equals(dto.getId())));
        assertTrue(storedFor(admin.getId(), "LABOR_CONDITION_MAIL_FAILED").isEmpty());
    }

    @Test
    void 労働条件通知書以外のメール失敗ではHRに通知しない() {
        failSend(null);

        assertTrue(storedFor(hr.getId(), "LABOR_CONDITION_MAIL_FAILED").isEmpty());
        assertTrue(storedFor(hr.getId(), "MAIL_FAILED").isEmpty());
        assertEquals(1, storedFor(admin.getId(), "MAIL_FAILED").size());
    }
}
