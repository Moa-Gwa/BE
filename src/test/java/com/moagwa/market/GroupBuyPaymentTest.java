package com.moagwa.market;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import com.moagwa.auth.JwtService;
import com.moagwa.user.User;
import com.moagwa.user.UserRepository;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/** 같이 사기 결제: 토스 API는 가짜로 대체하고 승인·환불 호출 여부까지 검증 */
@SpringBootTest
@AutoConfigureMockMvc
class GroupBuyPaymentTest {

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JwtService jwt;
    @Autowired UserRepository users;
    @Autowired JdbcTemplate jdbc;
    @Autowired GroupBuyPaymentService paymentService;
    @MockitoBean TossPaymentsClient toss;

    private User host;
    private User buyer;
    private User other;

    @BeforeEach
    void setUp() {
        String tag = UUID.randomUUID().toString().substring(0, 8);
        host = verifiedUser("host-" + tag);
        buyer = verifiedUser("buyer-" + tag);
        other = verifiedUser("other-" + tag);
        when(toss.enabled()).thenReturn(true);
        when(toss.confirm(anyString(), anyString(), anyLong())).thenAnswer(inv -> new TossPaymentsClient.Payment(
                inv.getArgument(0), inv.getArgument(1), "DONE", inv.getArgument(2)));
    }

    @Test
    void paidJoinConfirmsOnceAndRefundsOnLeave() throws Exception {
        long id = createGroupBuy(3000, 3);
        perform(post("/api/market/group-buys/" + id + "/join"), buyer, "{\"quantity\":1}")
                .andExpect(status().isConflict());

        JsonNode order = order(id, buyer, 2);
        assertThat(order.get("amount").asInt()).isEqualTo(500);
        String orderId = order.get("orderId").asString();

        // 참가비는 수량과 관계없이 500원
        mvc.perform(get("/api/market/group-buys/" + id).header("Authorization", token(buyer)))
                .andExpect(jsonPath("$.myPaid").value(false)).andExpect(jsonPath("$.participationFee").value(500));
        confirm(buyer, "pk-" + orderId, orderId, 500).andExpect(status().isOk())
                .andExpect(jsonPath("$.summary.myQuantity").value(2)).andExpect(jsonPath("$.myPaid").value(true))
                .andExpect(jsonPath("$.myPaidAmount").value(500));
        // 성공 페이지 새로고침 등 같은 승인 재요청은 결과만 반환
        confirm(buyer, "pk-" + orderId, orderId, 500).andExpect(status().isOk());
        verify(toss, times(1)).confirm(anyString(), eq(orderId), anyLong());

        perform(post("/api/market/group-buys/" + id + "/payments"), buyer, "{\"quantity\":1}")
                .andExpect(status().isConflict());
        mvc.perform(get("/api/market/group-buys/" + id + "/participants").header("Authorization", token(host)))
                .andExpect(jsonPath("$[0].paid").value(true)).andExpect(jsonPath("$[0].quantity").value(2));
        mvc.perform(get("/api/market/group-buys/" + id + "/participants").header("Authorization", token(buyer)))
                .andExpect(status().isForbidden());

        mvc.perform(delete("/api/market/group-buys/" + id + "/join").header("Authorization", token(buyer)))
                .andExpect(status().isNoContent());
        verify(toss).cancel("pk-" + orderId, orderId, "참여 취소");
        assertThat(paymentStatus(orderId)).isEqualTo("CANCELED");
        assertThat(participantCount(id)).isZero();
    }

    @Test
    void legacyPaymentShowsItsActualAmount() throws Exception {
        long id = createGroupBuy(3000, 3);
        // 참가비 도입 전 단가 × 수량으로 결제한 주문은 실제 금액을 그대로 안내·환불
        jdbc.update("""
                INSERT INTO group_buy_payments (order_id, group_buy_id, user_id, quantity, amount, status, payment_key, paid_at)
                VALUES (?, ?, ?, 2, 6000, 'PAID', ?, now())""", "legacy-" + id, id, buyer.getId(), "pk-legacy-" + id);
        mvc.perform(get("/api/market/group-buys/" + id).header("Authorization", token(buyer)))
                .andExpect(jsonPath("$.myPaid").value(true)).andExpect(jsonPath("$.myPaidAmount").value(6000))
                .andExpect(jsonPath("$.participationFee").value(500));
    }

    @Test
    void confirmRejectsWrongAmountAndFullGroupWithoutCharging() throws Exception {
        long id = createGroupBuy(1000, 2);
        String mine = order(id, buyer, 2).get("orderId").asString();
        String others = order(id, other, 1).get("orderId").asString();

        confirm(buyer, "pk-" + mine, mine, 1).andExpect(status().isBadRequest());
        confirm(buyer, "pk-" + mine, mine, 500).andExpect(status().isOk());
        // 다른 사람이 먼저 남은 수량을 채우면 승인 전에 막혀 결제되지 않음
        confirm(other, "pk-" + others, others, 500).andExpect(status().isConflict());
        confirm(other, "pk-" + mine, mine, 500).andExpect(status().isForbidden());

        verify(toss, never()).confirm(anyString(), eq(others), anyLong());
        verify(toss, times(1)).confirm(anyString(), anyString(), anyLong());
    }

    @Test
    void hostCancelAndMissedTargetRefundEveryPayment() throws Exception {
        long canceledByHost = createGroupBuy(2000, 5);
        String a = paidOrder(canceledByHost, buyer, 1);
        String b = paidOrder(canceledByHost, other, 2);
        perform(post("/api/market/group-buys/" + canceledByHost + "/cancel"), buyer, null)
                .andExpect(status().isForbidden());
        perform(post("/api/market/group-buys/" + canceledByHost + "/cancel"), host, null)
                .andExpect(status().isNoContent());
        assertThat(paymentStatus(a)).isEqualTo("CANCELED");
        assertThat(paymentStatus(b)).isEqualTo("CANCELED");
        mvc.perform(get("/api/market/group-buys/" + canceledByHost).header("Authorization", token(buyer)))
                .andExpect(jsonPath("$.summary.status").value("CANCELED"));

        long missed = createGroupBuy(2000, 5);
        String c = paidOrder(missed, buyer, 1);
        jdbc.update("UPDATE group_buys SET deadline_at = now() - interval '1 minute' WHERE id = ?", missed);
        paymentService.refundFailedGroupBuys();
        assertThat(paymentStatus(c)).isEqualTo("CANCELED");
        verify(toss).cancel("pk-" + c, c, "모집 취소");
    }

    @Test
    void rejectedAndStaleApprovalsSettleWithoutJoining() throws Exception {
        long id = createGroupBuy(1000, 5);
        String rejected = order(id, buyer, 1).get("orderId").asString();
        when(toss.confirm(anyString(), eq(rejected), anyLong()))
                .thenThrow(com.moagwa.common.exception.ApiException.badRequest("카드 한도가 초과되었습니다."));
        confirm(buyer, "pk-" + rejected, rejected, 500).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("카드 한도가 초과되었습니다."));
        assertThat(paymentStatus(rejected)).isEqualTo("FAILED");
        assertThat(participantCount(id)).isZero();

        // 결제사 승인 후 저장이 끝나지 않고 남은 주문은 정리 작업이 결제를 취소
        String stale = order(id, other, 2).get("orderId").asString();
        jdbc.update("UPDATE group_buy_payments SET status = 'APPROVING', payment_key = ?, "
                + "approving_at = now() - interval '11 minutes' WHERE order_id = ?", "pk-" + stale, stale);
        // 승인 중 수량은 다른 사람의 남은 수량에서도 미리 제외
        perform(post("/api/market/group-buys/" + id + "/payments"), buyer, "{\"quantity\":4}")
                .andExpect(status().isConflict());
        paymentService.refundFailedGroupBuys();
        verify(toss).cancel("pk-" + stale, stale, "승인 처리 실패로 자동 취소");
        assertThat(paymentStatus(stale)).isEqualTo("CANCELED");
    }

    @Test
    void groupCanceledDuringApprovalRefundsInsteadOfJoining() throws Exception {
        long id = createGroupBuy(1000, 5);
        String orderId = order(id, buyer, 1).get("orderId").asString();
        // 결제사 승인을 기다리는 사이 주최자가 모집 취소
        when(toss.confirm(anyString(), eq(orderId), anyLong())).thenAnswer(inv -> {
            jdbc.update("UPDATE group_buys SET status = 'CANCELED' WHERE id = ?", id);
            return new TossPaymentsClient.Payment(inv.getArgument(0), orderId, "DONE", 500);
        });
        confirm(buyer, "pk-" + orderId, orderId, 500).andExpect(status().isConflict());
        verify(toss).cancel("pk-" + orderId, orderId, "결제 처리 중 오류로 자동 취소");
        assertThat(paymentStatus(orderId)).isEqualTo("CANCELED");
        assertThat(participantCount(id)).isZero();
    }

    @Test
    void paidGroupClosesOnlyAfterReachingTarget() throws Exception {
        long id = createGroupBuy(1000, 3);
        paidOrder(id, buyer, 2);
        perform(post("/api/market/group-buys/" + id + "/close"), host, null).andExpect(status().isConflict());
        paidOrder(id, other, 1);
        perform(post("/api/market/group-buys/" + id + "/close"), host, null).andExpect(status().isNoContent());
    }

    private String paidOrder(long id, User user, int quantity) throws Exception {
        JsonNode order = order(id, user, quantity);
        String orderId = order.get("orderId").asString();
        confirm(user, "pk-" + orderId, orderId, order.get("amount").asLong()).andExpect(status().isOk());
        return orderId;
    }

    private JsonNode order(long id, User user, int quantity) throws Exception {
        String body = perform(post("/api/market/group-buys/" + id + "/payments"), user,
                "{\"quantity\":" + quantity + "}").andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return json.readTree(body);
    }

    private ResultActions confirm(User user, String paymentKey, String orderId, long amount) throws Exception {
        return perform(post("/api/market/group-buys/payments/confirm"), user, json.writeValueAsString(
                Map.of("paymentKey", paymentKey, "orderId", orderId, "amount", amount)));
    }

    private long createGroupBuy(int unitPrice, int target) throws Exception {
        Map<String, Object> body = Map.of("title", "같이 사요", "unitPrice", unitPrice, "targetQuantity", target,
                "deadlineAt", Instant.now().plus(2, ChronoUnit.DAYS).toString(), "imageUrl", "/uploads/g.png");
        String res = perform(post("/api/market/group-buys"), host, json.writeValueAsString(body))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.paymentRequired").value(true))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return json.readTree(res).get("summary").get("id").asLong();
    }

    private ResultActions perform(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder req,
                                  User user, String body) throws Exception {
        req.header("Authorization", token(user));
        if (body != null) {
            req.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return mvc.perform(req);
    }

    private String paymentStatus(String orderId) {
        return jdbc.queryForObject("SELECT status FROM group_buy_payments WHERE order_id = ?", String.class, orderId);
    }

    private int participantCount(long id) {
        return jdbc.queryForObject("SELECT count(*) FROM group_buy_participants WHERE group_buy_id = ?",
                Integer.class, id);
    }

    private User verifiedUser(String name) {
        User u = users.save(new User("DEV", name, name));
        jdbc.update("UPDATE users SET verified_at = now() WHERE id = ?", u.getId());
        return u;
    }

    private String token(User u) {
        return "Bearer " + jwt.issueStudent(u.getId(), true);
    }
}
