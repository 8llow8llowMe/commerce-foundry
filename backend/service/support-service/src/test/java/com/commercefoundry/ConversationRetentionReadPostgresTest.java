package com.commercefoundry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.commercefoundry.domainlayer.conversation.adapter.in.scheduler.ConversationRetentionScheduler;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** 보존 정리(#470)를 켠 서비스에서 스케줄러가 락을 얻어 실제로 지우고, 지운 뒤 고객 · 운영자 화면 API 가 무엇을 돌려주는지 끝까지 본다. */
@SpringBootTest(properties = {
    "spring.jpa.hibernate.ddl-auto=validate", "support.ai.enabled=false", "ai.enabled=false", "support.stream.relay.enabled=false", "support.ai-feedback.enabled=true",
    "support.retention.enabled=true", "support.retention.mode=ERASE",
    // 시험이 직접 부른다 — 시험 도중 스스로 돌지 않게 1월 1일로 민다
    "support.retention.cron=0 0 0 1 1 *"
})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DirtiesContext
@Testcontainers
@EnabledWithDockerOrOnCi
@ExtendWith(OutputCaptureExtension.class)
class ConversationRetentionReadPostgresTest {

    private static final long OWNER_ID = 470_920_001L;
    private static final long OPERATOR_ID = 470_920_002L;
    private static final long AI_MESSAGE_ID = 470_920_100L;
    private static final long SECOND_MESSAGE_ID = 470_920_101L;
    private static final String CUSTOMER_PATH = "/api/v1/support/conversations";
    private static final String ADMIN_PATH = "/api/v1/admin/support";
    private static final String KEY = "00000000-0000-4000-8000-000000047092";
    private static final String QUESTION = "Synthetic shipping question.";
    private static final String ANSWER = "Synthetic shipment answer.";
    private static final String ERASED = "This message was deleted after its retention period.";
    private static final String LOCK_NAME = "support-conversation-retention";

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/support-schema.sql");

    @Autowired private MockMvc mvc;
    @Autowired private JsonMapper json;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ConversationRetentionScheduler scheduler;

    private final String owner = bearer(OWNER_ID, MemberRole.CUSTOMER);
    private final String operator = bearer(OPERATOR_ID, MemberRole.MANAGER);
    private long conversationId;

    @BeforeEach
    void endedConversationPastItsRetention() throws Exception {
        for (String table : List.of("support_conversation_retention_hold", "support_cs_message_feedback", "support_message",
            "support_conversation_event", "support_conversation")) {
            jdbc.update("delete from support." + table);
        }
        // 락 행은 지우지 않는다 — ShedLock 은 만든 행을 기억해 UPDATE 만 하므로 행이 사라지면 락을 얻지 못한다
        lockedUntil(Instant.EPOCH);
        conversationId = Long.parseLong(body(mvc.perform(post(CUSTOMER_PATH).header("Authorization", owner).contentType(MediaType.APPLICATION_JSON)
            .content("{\"locale\":\"EN\"}")).andExpect(status().isOk())).path("id").asString());
        long questionId = Long.parseLong(body(append(QUESTION).andExpect(status().isOk())).path("id").asString());
        Timestamp now = Timestamp.from(Instant.now());
        jdbc.update("""
            insert into support.support_message
                (id, conversation_id, seq, author_type, source_customer_message_id, shipment_answer, status, content, created_at, updated_at)
            values (?, ?, 2, 'AI', ?, true, 'COMPLETED', ?, ?, ?)
            """, AI_MESSAGE_ID, conversationId, questionId, ANSWER, now, now);
        jdbc.update("""
            insert into support.support_message
                (id, conversation_id, seq, author_type, author_member_id, client_message_id, status, content, created_at, updated_at)
            values (?, ?, 3, 'CUSTOMER', ?, '00000000-0000-4000-8000-000000047093', 'COMPLETED', 'Synthetic second question.', ?, ?)
            """, SECOND_MESSAGE_ID, conversationId, OWNER_ID, now, now);
        jdbc.update("""
            insert into support.support_cs_message_feedback (id, conversation_id, message_id, reviewer_member_id, reason, created_at, updated_at)
            values (1, ?, ?, ?, 'WRONG_ANSWER', ?, ?)
            """, conversationId, AI_MESSAGE_ID, OPERATOR_ID, now, now);
        jdbc.update("update support.support_conversation set status = 'CLOSED', open_member_id = null, last_seq = 3 where id = ?", conversationId);
        Timestamp endedAt = Timestamp.from(Instant.now().minus(3 * 366, ChronoUnit.DAYS));
        jdbc.update("""
            insert into support.support_conversation_event
                (id, conversation_id, kind, from_status, to_status, actor_type, occurred_at, created_at, updated_at)
            values (1, ?, 'STATUS_CHANGED', 'AI_ACTIVE', 'CLOSED', 'SYSTEM', ?, ?, ?)
            """, conversationId, endedAt, now, now);
    }

    @Test
    @DisplayName("고객 · 운영자 메시지 페이지는 순번 · 커서 · 식별자가 그대로이고 본문만 고정 문구다")
    void pagesKeepTheirShapeWithTheFixedContent(CapturedOutput output) throws Exception {
        var customerBefore = pages(CUSTOMER_PATH + "/{id}/messages", owner);
        var adminBefore = pages(ADMIN_PATH + "/conversations/{id}/messages", operator);
        var answersBefore = pages(ADMIN_PATH + "/conversations/{id}/ai-answers", operator);
        assertThat(contents(customerBefore)).contains(QUESTION).doesNotContain(ERASED);
        assertThat(contents(adminBefore)).contains(QUESTION).doesNotContain(ERASED);
        assertThat(contents(answersBefore)).containsExactly(ANSWER);

        scheduler.cleanUp();

        assertThat(output).contains("support retention finished. mode=ERASE, complete=true, stop=EXHAUSTED, conversations=1, messages=3, disputeRecords=1,")
            .doesNotContain(QUESTION, ANSWER, Long.toString(conversationId), Long.toString(OWNER_ID));
        var customerAfter = pages(CUSTOMER_PATH + "/{id}/messages", owner);
        var adminAfter = pages(ADMIN_PATH + "/conversations/{id}/messages", operator);
        var answersAfter = pages(ADMIN_PATH + "/conversations/{id}/ai-answers", operator);
        assertThat(contents(customerAfter)).isNotEmpty().containsOnly(ERASED);
        assertThat(contents(adminAfter)).isNotEmpty().containsOnly(ERASED);
        assertThat(contents(answersAfter)).containsExactly(ERASED);
        assertThat(withoutContent(customerAfter)).isEqualTo(withoutContent(customerBefore));
        assertThat(withoutContent(adminAfter)).isEqualTo(withoutContent(adminBefore));
        assertThat(withoutContent(answersAfter)).isEqualTo(withoutContent(answersBefore));
    }

    @Test
    @DisplayName("같은 멱등 키 재생은 지우기 전에는 원래 메시지, 지운 뒤에는 409 SUPPORT_014 다")
    void replayingTheSameKeyConflictsAfterErasure() throws Exception {
        append(QUESTION).andExpect(status().isOk()).andExpect(jsonPath("$.dataBody.content").value(QUESTION));

        scheduler.cleanUp();

        append(QUESTION).andExpect(status().isConflict()).andExpect(jsonPath("$.dataHeader.resultCode").value("SUPPORT_014"));
        assertThat(jdbc.queryForList("select content from support.support_message", String.class)).hasSize(3).containsOnly(ERASED);
    }

    @Test
    @DisplayName("피드백 목록은 지운 AI 답변의 본문을 null 로 돌려주고 피드백은 남는다")
    void improvementsHaveNoContentAfterErasure() throws Exception {
        improvements().andExpect(status().isOk()).andExpect(jsonPath("$.dataBody.items[0].messageContent").value(ANSWER));

        scheduler.cleanUp();

        var items = body(improvements().andExpect(status().isOk())).path("items");
        assertThat(items).hasSize(1);
        assertThat(items.get(0).path("messageId").asString()).isEqualTo(Long.toString(AI_MESSAGE_ID));
        assertThat(items.get(0).has("messageContent")).isTrue();
        assertThat(items.get(0).path("messageContent").isNull()).isTrue();
    }

    @Test
    @DisplayName("운영자가 보류한 대화는 정리가 지나가도 그대로이고, 풀면 다음 정리가 지운다")
    void heldConversationSurvivesUntilItIsReleased(CapturedOutput output) throws Exception {
        String holds = ADMIN_PATH + "/conversations/{id}/retention-holds";
        String holdId = body(mvc.perform(post(holds, conversationId).header("Authorization", operator).contentType(MediaType.APPLICATION_JSON)
            .content("{\"reason\":\"PAYMENT_DISPUTE\"}")).andExpect(status().isCreated()).andExpect(jsonPath("$.dataBody.contentErased").value(false)))
            .path("activeHold").path("holdId").asString();

        scheduler.cleanUp();

        assertThat(jdbc.queryForList("select content from support.support_message", String.class)).hasSize(3).doesNotContain(ERASED);
        assertThat(output).contains("mode=ERASE, complete=true, stop=EXHAUSTED, conversations=0, messages=0,");

        mvc.perform(post(holds + "/{holdId}/release", conversationId, holdId).header("Authorization", operator).contentType(MediaType.APPLICATION_JSON)
            .content("{\"reason\":\"REASON_ENDED\"}")).andExpect(status().isOk()).andExpect(jsonPath("$.dataBody.contentErased").value(false));
        scheduler.cleanUp();

        assertThat(jdbc.queryForList("select content from support.support_message", String.class)).hasSize(3).containsOnly(ERASED);
        mvc.perform(get(holds, conversationId).header("Authorization", operator)).andExpect(status().isOk())
            .andExpect(jsonPath("$.dataBody.contentErased").value(true)).andExpect(jsonPath("$.dataBody.activeHold").isEmpty())
            .andExpect(jsonPath("$.dataBody.holds[0].release.releasedByMemberId").value(Long.toString(OPERATOR_ID)));
        assertThat(output).contains("action=CONVERSATION_RETENTION_HOLD_PLACE", "action=CONVERSATION_RETENTION_HOLD_RELEASE")
            .doesNotContain("PAYMENT_DISPUTE", "REASON_ENDED");
    }

    @Test
    @DisplayName("다른 인스턴스가 락을 쥐고 있으면 지우지 않고, 풀리면 지우고 락을 반납한다")
    void waitsForTheSharedLock(CapturedOutput output) {
        lockedUntil(Instant.now().plusSeconds(600));

        scheduler.cleanUp();
        assertThat(output).contains("support retention skipped. reason=already-running");
        assertThat(jdbc.queryForList("select content from support.support_message", String.class)).doesNotContain(ERASED);

        lockedUntil(Instant.now().minusSeconds(1));
        scheduler.cleanUp();
        scheduler.cleanUp();

        assertThat(jdbc.queryForList("select content from support.support_message", String.class)).containsOnly(ERASED);
        assertThat(output).contains("conversations=1, messages=3,").contains("conversations=0, messages=0,");
    }

    private void lockedUntil(Instant until) {
        jdbc.update("""
            insert into support.shedlock (name, lock_until, locked_at, locked_by) values (?, ?, ?, 'other-instance')
            on conflict (name) do update set lock_until = excluded.lock_until, locked_by = excluded.locked_by
            """, LOCK_NAME, Timestamp.from(until), Timestamp.from(Instant.EPOCH));
    }

    private ResultActions append(String content) throws Exception {
        return mvc.perform(post(CUSTOMER_PATH + "/{id}/messages", conversationId).header("Authorization", owner).header("Idempotency-Key", KEY)
            .contentType(MediaType.APPLICATION_JSON).content(json.createObjectNode().put("content", content).toString()));
    }

    private ResultActions improvements() throws Exception {
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Seoul"));
        return mvc.perform(get(ADMIN_PATH + "/message-feedbacks").header("Authorization", operator)
            .param("from", today.minusDays(1).toString()).param("to", today.plusDays(1).toString()));
    }

    private JsonNode page(String path, String token, long cursor, int size) throws Exception {
        return body(mvc.perform(get(path, conversationId).header("Authorization", token).param("cursor", Long.toString(cursor)).param("size", Integer.toString(size)))
            .andExpect(status().isOk()));
    }

    /** 한 건씩 응답의 커서를 따라 끝까지 읽는다. */
    private List<JsonNode> pages(String path, String token) throws Exception {
        List<JsonNode> pages = new ArrayList<>();
        long cursor = 0;
        JsonNode page;
        do {
            page = page(path, token, cursor, 1);
            pages.add(page);
            cursor = page.path("nextCursor").asLong();
        } while (!rows(page).isEmpty());
        return pages;
    }

    /** 메시지 목록은 messages, AI 답변 목록은 answers 다. */
    private static JsonNode rows(JsonNode page) {
        JsonNode rows = page.has("messages") ? page.path("messages") : page.path("answers");
        assertThat(rows.isArray()).isTrue();
        return rows;
    }

    private static List<String> contents(List<JsonNode> pages) {
        return pages.stream().flatMap(page -> rows(page).valueStream()).map(item -> item.path("content").asString()).toList();
    }

    private static List<String> withoutContent(List<JsonNode> pages) {
        return pages.stream().map(page -> {
            JsonNode copy = page.deepCopy();
            rows(copy).forEach(item -> ((ObjectNode) item).remove("content"));
            return copy.toString();
        }).toList();
    }

    private JsonNode body(ResultActions actions) throws Exception {
        return json.readTree(actions.andReturn().getResponse().getContentAsByteArray()).path("dataBody");
    }

    private static String bearer(long id, MemberRole role) {
        return "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(id, role).tokenValue();
    }
}
