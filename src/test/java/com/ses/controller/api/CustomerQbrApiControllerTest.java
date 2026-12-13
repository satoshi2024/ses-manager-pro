package com.ses.controller.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.dto.servicedesk.CustomerQbrCreateRequest;
import com.ses.dto.servicedesk.CustomerQbrUpdateRequest;
import com.ses.entity.Customer;
import com.ses.mapper.CustomerMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import com.ses.config.LoginUser;
import com.ses.service.accounting.AccountingTenantContextHolder;

import java.time.LocalDate;
import java.util.UUID;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class CustomerQbrApiControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private CustomerMapper customerMapper;

    @Autowired
    private ObjectMapper objectMapper;

    private Long testCustomerId;

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        Customer c = Customer.builder()
                .companyName("QBRテスト顧客-" + UUID.randomUUID().toString().substring(0, 6))
                .tenantId("default")
                .build();
        customerMapper.insert(c);
        testCustomerId = c.getId();
    }

    @Test
    @DisplayName("定例会(QBR)の作成・取得・更新・削除のCRUDが正常に動作すること")
    void testQbrCrudFlow() throws Exception {
        CustomerQbrCreateRequest req = CustomerQbrCreateRequest.builder()
                .customerId(testCustomerId)
                .meetingDate(LocalDate.now())
                .title("2026年第2四半期 定例振り返り")
                .agenda("稼働状況確認、来期増員のご相談")
                .minutes("要員評価は良好。来期1名増員の意向あり。")
                .actionItems("スキルシート送付: 来週金曜まで")
                .attendees("顧客側: 山田部長、弊社: 佐藤")
                .build();

        // 1. 作成 (POST)
        String resJson = mockMvc.perform(post("/api/customer-success/qbrs").with(tenantAuthentication())
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.id").isNumber())
                .andExpect(jsonPath("$.data.title").value("2026年第2四半期 定例振り返り"))
                .andReturn().getResponse().getContentAsString();

        Long qbrId = objectMapper.readTree(resJson).path("data").path("id").asLong();

        // 2. 詳細取得 (GET)
        mockMvc.perform(get("/api/customer-success/qbrs/" + qbrId).with(tenantAuthentication()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.id").value(qbrId))
                .andExpect(jsonPath("$.data.agenda").value("稼働状況確認、来期増員のご相談"))
                .andExpect(jsonPath("$.data.minutes").value("要員評価は良好。来期1名増員の意向あり。"));

        // 3. 一覧検索 (GET)
        mockMvc.perform(get("/api/customer-success/qbrs").with(tenantAuthentication())
                        .param("customerId", String.valueOf(testCustomerId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.records").isArray())
                .andExpect(jsonPath("$.data.total").value(1));

        // 4. 更新 (PUT)
        CustomerQbrUpdateRequest updateReq = CustomerQbrUpdateRequest.builder()
                .meetingDate(LocalDate.now())
                .title("2026年第2四半期 定例振り返り (修正版)")
                .agenda("更新済みアジェンダ")
                .minutes("更新済み議事録")
                .actionItems("更新済みアクション")
                .attendees("参加者更新")
                .build();

        mockMvc.perform(put("/api/customer-success/qbrs/" + qbrId).with(tenantAuthentication())
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(updateReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        // 5. 削除 (DELETE)
        mockMvc.perform(delete("/api/customer-success/qbrs/" + qbrId).with(tenantAuthentication())
                        .with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        // 6. 削除後の取得は 404
        mockMvc.perform(get("/api/customer-success/qbrs/" + qbrId).with(tenantAuthentication()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(404));
    }

    @Test
    @DisplayName("タイトル256文字以上は500ではなく400の入力エラーになること (#357)")
    void titleTooLongReturns400() throws Exception {
        CustomerQbrCreateRequest tooLong = CustomerQbrCreateRequest.builder()
                .customerId(testCustomerId)
                .meetingDate(LocalDate.now())
                .title("あ".repeat(256))
                .build();
        mockMvc.perform(post("/api/customer-success/qbrs").with(tenantAuthentication())
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(tooLong)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(
                        org.hamcrest.Matchers.containsString("255文字以内")));

        // 255文字ちょうどは登録できる。
        CustomerQbrCreateRequest maxOk = CustomerQbrCreateRequest.builder()
                .customerId(testCustomerId)
                .meetingDate(LocalDate.now())
                .title("あ".repeat(255))
                .build();
        String resJson = mockMvc.perform(post("/api/customer-success/qbrs").with(tenantAuthentication())
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(maxOk)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        Long qbrId = objectMapper.readTree(resJson).path("data").path("id").asLong();

        // 更新でも同じく400になる。
        CustomerQbrUpdateRequest updateTooLong = CustomerQbrUpdateRequest.builder()
                .meetingDate(LocalDate.now())
                .title("あ".repeat(256))
                .build();
        mockMvc.perform(put("/api/customer-success/qbrs/" + qbrId).with(tenantAuthentication())
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(updateTooLong)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(
                        org.hamcrest.Matchers.containsString("255文字以内")));

        // 本文系（TEXT列）の上限超過も400になる。
        CustomerQbrCreateRequest attendeesTooLong = CustomerQbrCreateRequest.builder()
                .customerId(testCustomerId)
                .meetingDate(LocalDate.now())
                .title("参加者が長すぎる定例会")
                .attendees("あ".repeat(10001))
                .build();
        mockMvc.perform(post("/api/customer-success/qbrs").with(tenantAuthentication())
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(attendeesTooLong)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(
                        org.hamcrest.Matchers.containsString("参加者は10000文字以内")));
    }

    @Test
    @DisplayName("編集で顧客を付け替えでき、存在しない顧客への付け替えは404で変わらないこと (#354)")
    void updateCanChangeCustomer() throws Exception {
        Customer other = Customer.builder()
                .companyName("付け替え先顧客-" + UUID.randomUUID().toString().substring(0, 6))
                .tenantId("default")
                .build();
        customerMapper.insert(other);

        CustomerQbrCreateRequest req = CustomerQbrCreateRequest.builder()
                .customerId(testCustomerId)
                .meetingDate(LocalDate.now())
                .title("顧客を間違えた定例会")
                .minutes("議事録")
                .build();
        String resJson = mockMvc.perform(post("/api/customer-success/qbrs").with(tenantAuthentication())
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        Long qbrId = objectMapper.readTree(resJson).path("data").path("id").asLong();

        // 存在しない顧客への付け替えは404で、元の顧客のまま。
        CustomerQbrUpdateRequest toMissing = CustomerQbrUpdateRequest.builder()
                .customerId(999999999L)
                .meetingDate(LocalDate.now())
                .title("顧客を間違えた定例会")
                .build();
        mockMvc.perform(put("/api/customer-success/qbrs/" + qbrId).with(tenantAuthentication())
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(toMissing)))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/customer-success/qbrs/" + qbrId).with(tenantAuthentication()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.customerId").value(testCustomerId));

        // 実在する顧客へ付け替えできる。
        CustomerQbrUpdateRequest toOther = CustomerQbrUpdateRequest.builder()
                .customerId(other.getId())
                .meetingDate(LocalDate.now())
                .title("顧客を間違えた定例会（修正済み）")
                .minutes("議事録")
                .build();
        mockMvc.perform(put("/api/customer-success/qbrs/" + qbrId).with(tenantAuthentication())
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(toOther)))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/customer-success/qbrs/" + qbrId).with(tenantAuthentication()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.customerId").value(other.getId()))
                .andExpect(jsonPath("$.data.customerName").value(other.getCompanyName()))
                .andExpect(jsonPath("$.data.title").value("顧客を間違えた定例会（修正済み）"));

        // 顧客未送信の更新では現在の顧客を保持する。
        CustomerQbrUpdateRequest noCustomer = CustomerQbrUpdateRequest.builder()
                .meetingDate(LocalDate.now())
                .title("顧客未送信の更新")
                .build();
        mockMvc.perform(put("/api/customer-success/qbrs/" + qbrId).with(tenantAuthentication())
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(noCustomer)))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/customer-success/qbrs/" + qbrId).with(tenantAuthentication()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.customerId").value(other.getId()));
    }

    private RequestPostProcessor tenantAuthentication() {
        com.ses.entity.SysUser user = new com.ses.entity.SysUser();
        user.setId(1L);
        user.setUsername("admin");
        user.setPassword("password");
        user.setRole("管理者");
        user.setStatus(1);
        user.setTenantId("default");
        LoginUser principal = new LoginUser(user,
                java.util.List.of(new SimpleGrantedAuthority("ROLE_管理者")));
        return org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors
                .authentication(new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities()));
    }
}
