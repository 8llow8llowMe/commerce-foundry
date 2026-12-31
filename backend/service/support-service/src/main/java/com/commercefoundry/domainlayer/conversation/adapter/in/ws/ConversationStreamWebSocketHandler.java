package com.commercefoundry.domainlayer.conversation.adapter.in.ws;

import com.commercefoundry.domainlayer.conversation.adapter.in.web.dto.response.ConversationWebResponses;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationException;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationStreamUseCase;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStreamEvent;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStreamGrant;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStreamMemberDisconnect;
import com.commercefoundry.domainlayer.conversation.domain.model.MessageAuthorType;
import com.commercefoundry.global.properties.SupportStreamProperties;
import java.io.IOException;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 고객 상담 실시간 연결 {@code /ws/v1/support?ticket=} (#470 PR-1a, 설계 3~5) — 원시 WebSocket + JSON 봉투(STOMP 아님).
 *
 * <ul>
 *   <li>연결 — 1회용 티켓을 한 번만 소비한다. 없음 · 만료 · 재사용 · 상한 초과면 받자마자 닫는다(정책 위반 1008 · 과부하 1013).</li>
 *   <li>받는 프레임 — {@code {"type":"subscribe","afterSeq":n}} · {@code {"type":"ping"}} 뿐이다(크기 상한 {@code support.stream.max-frame-bytes}).
 *       메시지 쓰기는 REST(멱등 키)다.</li>
 *   <li>보내는 프레임 — {@code snapshot}(지금 상태 + afterSeq 다음 메시지) · {@code message.created} · {@code conversation.status.changed} · {@code pong}.
 *       본문은 저장된 마스킹 본문이다. snapshot 조회 중 온 이벤트는 조회 뒤에 순번으로 걸러 보낸다.</li>
 *   <li>순번 빈틈 — 보낸 순번보다 2 이상 앞선 메시지, 또는 보낸 순번보다 앞선 lastSeq 의 상태 이벤트가 오면 보낸 순번 다음부터 DB 에서 다시 읽어
 *       {@code snapshot}(afterSeq 포함)으로 먼저 보낸다. 다른 인스턴스 이벤트가 늦게 오거나 pub/sub 에서 빠져도 순서가 지켜진다 (#470 PR-1b).</li>
 *   <li>답변 조각(#222) — {@code answer.delta} · {@code answer.discarded}. 저장하지 않는 임시 표시라 순번 커서 · 빈틈 복구 · 대기열과 무관하고,
 *       {@link #deliverDelta} 의 울타리를 통과할 때만 보낸다. 놓친 조각은 다시 보내지 않는다 — 완성은 언제나 {@code message.created} 다.</li>
 *   <li>수명 — {@code support.stream.max-connection-duration}(비회원은 세션 만료까지 중 이른 쪽)이 지나면 서버가 닫는다. 클라이언트는 새 티켓으로 붙어 재구독한다.</li>
 *   <li>탈퇴(#1932) — 탈퇴한 회원의 연결은 대화를 가리지 않고 1008 로 닫는다. 신호 전에 발급한 티켓이 살아 있는 동안 새로 붙는 연결도 닫는다.</li>
 * </ul>
 * 이벤트는 이 인스턴스의 커밋 뒤 이벤트와, 켜져 있으면 다른 인스턴스가 Redis 로 보낸 것(ConversationEventRedisRelayAdapter)이다. 프레임 · 로그에 본문 원문 · 토큰을 싣지 않는다.
 */
@Component
public class ConversationStreamWebSocketHandler extends TextWebSocketHandler implements DisposableBean {

    static final CloseStatus OVERLOADED = new CloseStatus(1013, "busy");
    private static final int SEND_TIME_LIMIT_MILLIS = 5_000;
    private static final int SEND_BUFFER_BYTES = 512 * 1024;
    private static final int MAX_PENDING_EVENTS = 1_000;
    /** 탈퇴 표시를 티켓 수명보다 더 두는 여유 — 만료 직전에 쓴 티켓의 연결 등록까지 덮는다. */
    private static final Duration WITHDRAWN_MARK_MARGIN = Duration.ofSeconds(5);

    private final ConversationStreamUseCase useCase;
    private final JsonMapper jsonMapper;
    private final SupportStreamProperties properties;
    private final Clock clock;
    private final Map<String, Connection> connections = new ConcurrentHashMap<>();
    /** 탈퇴한 회원 → 새 연결도 끊는 끝 시각(#1932). 신호가 올 때마다 만료된 것을 지운다. */
    private final Map<Long, Instant> withdrawnMembers = new ConcurrentHashMap<>();
    /** 연결 수명 만료 · 탈퇴 닫기 전용 — 스프링 TaskScheduler 빈으로 내보내지 않는다(내보내면 Boot 기본 스케줄러가 물러나 정기 작업이 이 스레드를 쓴다). */
    private final ScheduledExecutorService closer = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "support-stream-closer");
        thread.setDaemon(true);
        return thread;
    });

    public ConversationStreamWebSocketHandler(ConversationStreamUseCase useCase, JsonMapper jsonMapper, SupportStreamProperties properties, Clock clock) {
        this.useCase = useCase;
        this.jsonMapper = jsonMapper;
        this.properties = properties;
        this.clock = clock;
    }

    @Override
    public void destroy() {
        closer.shutdownNow();
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) throws IOException {
        session.setTextMessageSizeLimit(properties.maxFrameBytes());
        Optional<ConversationStreamGrant> grant = useCase.open(ticketOf(session.getUri()));
        if (grant.isEmpty()) {
            session.close(CloseStatus.POLICY_VIOLATION);
            return;
        }
        long conversationId = grant.get().conversationId();
        if (connections.size() >= properties.maxConnectionsPerInstance()
            || connections.values().stream().filter(connection -> connection.grant.conversationId() == conversationId).count()
            >= properties.maxConnectionsPerConversation()) {
            session.close(OVERLOADED);
            return;
        }
        Connection connection = new Connection(grant.get(), new ConcurrentWebSocketSessionDecorator(session, SEND_TIME_LIMIT_MILLIS, SEND_BUFFER_BYTES));
        connections.put(session.getId(), connection);
        // 등록한 뒤에 본다 — 끊기 신호는 표시한 뒤에 연결을 훑으므로 둘 중 하나는 반드시 이 연결을 닫는다
        if (withdrawn(grant.get().memberId())) {
            closeWithdrawn(session.getId());
            return;
        }
        Instant closeAt = clock.instant().plus(properties.maxConnectionDuration());
        if (grant.get().guest() && grant.get().guestExpiresAt().isBefore(closeAt)) {
            closeAt = grant.get().guestExpiresAt();
        }
        long delayMillis = Math.max(0, closeAt.toEpochMilli() - clock.millis());
        closer.schedule(() -> close(session.getId(), CloseStatus.GOING_AWAY), delayMillis, TimeUnit.MILLISECONDS);
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) throws IOException {
        Connection connection = connections.get(session.getId());
        if (connection == null) {
            return;
        }
        JsonNode frame;
        try {
            frame = jsonMapper.readTree(message.getPayload());
        } catch (RuntimeException exception) {
            close(session.getId(), CloseStatus.BAD_DATA);
            return;
        }
        String type = frame.path("type").asString("");
        switch (type) {
            case "ping" -> connection.send(json(Map.of("type", "pong")));
            case "subscribe" -> subscribe(session.getId(), connection, frame.path("afterSeq"));
            default -> close(session.getId(), CloseStatus.BAD_DATA);
        }
    }

    private void subscribe(String sessionId, Connection connection, JsonNode afterSeqNode) {
        if (!afterSeqNode.isIntegralNumber() || afterSeqNode.asLong() < 0) {
            close(sessionId, CloseStatus.BAD_DATA);
            return;
        }
        long afterSeq = afterSeqNode.asLong();
        synchronized (connection) {
            connection.subscribed = false;
            connection.pending = new ArrayList<>();
        }

        ConversationWebResponses.StreamSnapshot snapshot;
        try {
            snapshot = useCase.snapshot(connection.grant, afterSeq);
        } catch (RuntimeException exception) {
            closeAfterReplayFailure(sessionId, exception);
            return;
        }

        synchronized (connection) {
            if (connections.get(sessionId) != connection) {
                return;
            }
            try {
                sendSnapshot(connection, afterSeq, snapshot);
                connection.subscribed = true;
                List<ConversationStreamEvent> pending = connection.pending;
                connection.pending = null;
                for (ConversationStreamEvent event : pending) {
                    deliver(connection, event);
                }
            } catch (IOException | RuntimeException exception) {
                closeAfterReplayFailure(sessionId, exception);
            }
        }
    }

    /** 커밋된 이벤트 — 그 대화를 구독한 연결에만 보낸다. snapshot 조회 중에 도착하면 조회 뒤에 순번으로 걸러 보낸다. */
    @EventListener
    public void onEvent(ConversationStreamEvent event) {
        // 공개로 판정한 AI 답변은 전용 유형(FAQ · 공개 상품 · 배송)으로만 온다. 일반 유형의 AI 메시지는 저장 전용이라 내보내지 않는다
        if (event.type() == ConversationStreamEvent.Type.MESSAGE_CREATED && event.authorType() == MessageAuthorType.AI) {
            return;
        }
        boolean shipment = event.type() == ConversationStreamEvent.Type.SHIPMENT_ANSWER_CREATED;
        for (Map.Entry<String, Connection> entry : connections.entrySet()) {
            String sessionId = entry.getKey();
            Connection connection = entry.getValue();
            if (connection.grant.conversationId() != event.conversationId() || shipment && connection.grant.guest()) {
                continue;
            }
            synchronized (connection) {
                if (connections.get(sessionId) != connection) {
                    continue;
                }
                try {
                    if (event.type() == ConversationStreamEvent.Type.ANSWER_DELTA) {
                        deliverDelta(connection, event);
                    } else if (event.type() == ConversationStreamEvent.Type.ANSWER_DISCARDED) {
                        deliverDiscard(connection, event);
                    } else if (connection.subscribed) {
                        deliver(connection, event);
                    } else if (connection.pending != null) {
                        if (connection.pending.size() == MAX_PENDING_EVENTS) {
                            close(sessionId, CloseStatus.SESSION_NOT_RELIABLE);
                        } else {
                            connection.pending.add(event);
                        }
                    }
                } catch (IOException | RuntimeException exception) {
                    closeAfterReplayFailure(sessionId, exception);
                }
            }
        }
    }

    /** 탈퇴한 회원의 연결을 모두 끊는다(#1932). 티켓을 이미 받아 이 뒤에 붙는 연결은 표시를 보고 끊는다. 다른 회원 · 비회원 연결은 건드리지 않는다. */
    @EventListener
    public void onMemberDisconnect(ConversationStreamMemberDisconnect event) {
        Instant now = clock.instant();
        withdrawnMembers.values().removeIf(until -> !until.isAfter(now));
        withdrawnMembers.put(event.memberId(), now.plus(properties.ticketTtl()).plus(WITHDRAWN_MARK_MARGIN));
        connections.forEach((sessionId, connection) -> {
            if (Objects.equals(connection.grant.memberId(), event.memberId())) {
                closeWithdrawn(sessionId);
            }
        });
    }

    private boolean withdrawn(Long memberId) {
        Instant until = memberId == null ? null : withdrawnMembers.get(memberId);
        return until != null && until.isAfter(clock.instant());
    }

    /** 목록에서 바로 빼 더 받지 못하게 하고, 느릴 수 있는 소켓 닫기만 넘긴다 — 신호를 받은 스레드(Kafka · Redis 리스너)를 붙잡지 않는다. */
    private void closeWithdrawn(String sessionId) {
        Connection connection = connections.remove(sessionId);
        if (connection == null) {
            return;
        }
        try {
            closer.execute(() -> closeSession(connection, CloseStatus.POLICY_VIOLATION));
        } catch (RejectedExecutionException ignored) {
            // 종료 중이다 — 연결은 컨테이너가 닫는다
        }
    }

    private void closeAfterReplayFailure(String sessionId, Exception exception) {
        CloseStatus status = exception instanceof ConversationException ? CloseStatus.POLICY_VIOLATION : CloseStatus.SESSION_NOT_RELIABLE;
        close(sessionId, status);
    }

    private void sendSnapshot(Connection connection, long afterSeq, ConversationWebResponses.StreamSnapshot snapshot) throws IOException {
        Map<String, Object> frame = new LinkedHashMap<>();
        frame.put("type", "snapshot");
        frame.put("afterSeq", afterSeq);
        frame.put("conversation", snapshot.conversation());
        frame.put("messages", snapshot.messages());
        frame.put("truncated", snapshot.truncated());
        connection.send(json(frame));
        connection.lastSentSeq = snapshot.messages().isEmpty() ? afterSeq : snapshot.messages().getLast().seq();
        connection.aiActive = ConversationStatus.AI_ACTIVE.name().equals(snapshot.conversation().status());
        for (ConversationWebResponses.Message message : snapshot.messages()) {
            if (MessageAuthorType.AI.name().equals(message.authorType())) {
                connection.answerCompleted(message.seq());
            }
        }
    }

    /**
     * 이 연결이 지금 보고 있는 화면에 맞는 조각만 보낸다. 다른 인스턴스가 낸 이벤트는 순서가 뒤바뀌어 올 수 있어 연결마다 다시 거른다.
     * <ul>
     *   <li>구독 전 · snapshot 조회 중이면 버린다(쌓지 않는다).</li>
     *   <li>마지막으로 보낸 대화 상태가 AI_ACTIVE 가 아니면 보내지 않는다 — 상담원이 받은 화면에 늦은 조각이 끼지 않는다.</li>
     *   <li>마지막으로 보낸 메시지가 원본 고객 메시지일 때만 보낸다 — 완성 답변이나 새 메시지를 보낸 뒤 늦게 온 조각을 막는다.</li>
     *   <li>번호가 0부터 이어질 때만 보낸다 — 하나를 놓치면 그 답변의 나머지 조각은 보내지 않는다. 거둔 답변의 조각도 보내지 않는다.</li>
     * </ul>
     */
    private void deliverDelta(Connection connection, ConversationStreamEvent event) throws IOException {
        int index = event.deltaIndex();
        if (!connection.subscribed || !connection.aiActive || connection.lastSentSeq != event.seq() || event.seq() <= connection.discardedSourceSeq
            || connection.shownDeltas.getOrDefault(event.seq(), 0) != index) {
            return;
        }
        connection.send(json(Map.of("type", "answer.delta", "conversationId", String.valueOf(event.conversationId()),
            "sourceCustomerMessageId", String.valueOf(event.messageId()), "index", index, "text", event.deltaText())));
        connection.shownDeltas.put(event.seq(), index + 1);
    }

    /** 조각을 보낸 적이 있는 연결에만 보낸다. 재구독 조회 중이어도 이미 보인 조각은 바로 거둔다. */
    private void deliverDiscard(Connection connection, ConversationStreamEvent event) throws IOException {
        connection.discardedSourceSeq = Math.max(connection.discardedSourceSeq, event.seq());
        if (connection.shownDeltas.remove(event.seq()) != null) {
            connection.send(json(Map.of("type", "answer.discarded", "conversationId", String.valueOf(event.conversationId()),
                "sourceCustomerMessageId", String.valueOf(event.messageId()))));
        }
    }

    private void deliver(Connection connection, ConversationStreamEvent event) throws IOException {
        boolean created = event.type() != ConversationStreamEvent.Type.CONVERSATION_STATUS_CHANGED;
        // 순번 빈틈 — 다른 인스턴스의 이벤트가 늦게 오거나 pub/sub 에서 빠졌다. 보낸 순번 다음부터 DB 에서 다시 읽어 순서대로 메운다 (#470 PR-1b)
        if (event.seq() > connection.lastSentSeq + (created ? 1 : 0)) {
            ConversationWebResponses.StreamSnapshot recovered = useCase.snapshot(connection.grant, connection.lastSentSeq);
            sendSnapshot(connection, connection.lastSentSeq, recovered);
            if (recovered.truncated()) {
                return; // 나머지는 클라이언트가 커서 조회로 받는다 — 이 이벤트를 먼저 보내면 순서가 뒤집힌다
            }
        }
        if (created) {
            if (event.seq() <= connection.lastSentSeq) {
                return;
            }
            Map<String, Object> message = new LinkedHashMap<>();
            message.put("id", String.valueOf(event.messageId()));
            message.put("conversationId", String.valueOf(event.conversationId()));
            message.put("seq", event.seq());
            message.put("authorType", event.authorType().name());
            message.put("status", event.messageStatus().name());
            message.put("content", event.content());
            connection.send(json(Map.of("type", "message.created", "message", message)));
            connection.lastSentSeq = event.seq();
            if (event.authorType() == MessageAuthorType.AI) {
                connection.answerCompleted(event.seq());
            }
            return;
        }
        connection.send(json(Map.of("type", "conversation.status.changed", "conversationId", String.valueOf(event.conversationId()),
            "status", event.conversationStatus().name(), "lastSeq", event.seq())));
        connection.aiActive = event.conversationStatus() == ConversationStatus.AI_ACTIVE;
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) {
        close(session.getId(), CloseStatus.SERVER_ERROR);
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        connections.remove(session.getId());
    }

    int connectionCount() {
        return connections.size();
    }

    int withdrawnMarkCount() {
        return withdrawnMembers.size();
    }

    private void close(String sessionId, CloseStatus status) {
        Connection connection = connections.remove(sessionId);
        if (connection != null) {
            closeSession(connection, status);
        }
    }

    private static void closeSession(Connection connection, CloseStatus status) {
        try {
            connection.session.close(status);
        } catch (IOException | RuntimeException ignored) {
            // 이미 닫힌 연결이다
        }
    }

    private String json(Object frame) {
        return jsonMapper.writeValueAsString(frame);
    }

    private static String ticketOf(URI uri) {
        return uri == null ? null : UriComponentsBuilder.fromUri(uri).build().getQueryParams().getFirst("ticket");
    }

    private static final class Connection {
        private final ConversationStreamGrant grant;
        private final WebSocketSession session;
        private List<ConversationStreamEvent> pending;
        private boolean subscribed;
        private long lastSentSeq;
        /** 마지막으로 보낸 대화 상태가 AI_ACTIVE 인가. */
        private boolean aiActive;
        /** 완성 · 폐기되지 않은 답변 조각 — 원본 고객 메시지 순번 → 다음 조각 번호. */
        private final Map<Long, Integer> shownDeltas = new HashMap<>();
        private long discardedSourceSeq;

        private Connection(ConversationStreamGrant grant, WebSocketSession session) {
            this.grant = grant;
            this.session = session;
        }

        /** 자동 답변은 원본 고객 메시지 바로 다음 순번에만 저장된다(그 사이 다른 메시지가 오면 저장하지 않는다). */
        private void answerCompleted(long answerSeq) {
            shownDeltas.remove(answerSeq - 1);
        }

        private void send(String payload) throws IOException {
            session.sendMessage(new TextMessage(payload));
        }
    }
}
