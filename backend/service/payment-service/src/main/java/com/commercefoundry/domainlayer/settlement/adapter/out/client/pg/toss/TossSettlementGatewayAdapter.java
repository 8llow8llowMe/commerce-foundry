package com.commercefoundry.domainlayer.settlement.adapter.out.client.pg.toss;

import com.commercefoundry.domainlayer.settlement.adapter.out.client.pg.toss.dto.TossSettlementResponse;
import com.commercefoundry.domainlayer.settlement.application.exception.SettlementCollectionException;
import com.commercefoundry.domainlayer.settlement.application.exception.SettlementCollectionException.Failure;
import com.commercefoundry.domainlayer.settlement.application.port.out.SettlementGatewayPort;
import com.commercefoundry.domainlayer.settlement.domain.model.PgSettlementItem;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementPaymentMethod;
import com.commercefoundry.global.properties.TossPaymentsProperties;
import com.commercefoundry.shared.commerce.CurrencyCode;
import feign.FeignException;
import feign.RetryableException;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.json.JsonMapper;

/**
 * 토스페이먼츠 정산 조회 어댑터 (#219, {@code payment-guide.md} §10). 매출일 하루를 {@value #PAGE_SIZE} 건씩 모든 페이지 읽어 정산 도메인 거래로 바꾼다 —
 * 토스 응답 타입은 이 패키지 밖으로 나가지 않는다.
 *
 * <ul>
 *   <li><b>429 만</b> 이 어댑터가 다시 부른다(GET 조회라 안전) — 최대 {@value #MAX_RATE_LIMIT_RETRIES}회, 1s → 2s → 4s, {@code Retry-After}(초)가 있으면 그 값
 *       (상한 30s). 5xx · 타임아웃 · 연결 실패 · 그 밖의 4xx 는 다시 부르지 않고 수집 실패다. Feign 단계 재시도는 끈다({@link TossSettlementsClientConfiguration}).
 *       단, JDK HttpURLConnection(Feign {@code Client.Default})은 연결이 끊긴 GET 을 전송 계층에서 한 번 더 보낼 수 있다 — 조회라 해가 없다.</li>
 *   <li><b>서킷을 걸지 않는다.</b> 결제 승인용 {@code toss} 서킷을 같이 쓰면 정산 실패가 승인 서킷을 열어 결제를 막는다. 따로 둘 이유도 약하다 — 하루 몇 번 부르는
 *       배치 조회라 서킷이 열릴 만큼 호출이 쌓이지 않고, 실패는 수집 실패로 끝나 호출자(operations 작업 엔진)가 백오프로 다시 부른다.</li>
 *   <li><b>수집 전체 시간 상한 {@value #COLLECTION_DEADLINE_MINUTES}분.</b> 모든 페이지 · 429 백오프를 합쳐 넘으면 다음 요청을 보내기 전에 {@code UNAVAILABLE} 로 끊는다.
 *       매출일 수집 리스(15분, 같은 매출일의 중복 실행 방지)보다 짧아야 한다 — 리스가 풀린 뒤에도 이 수집이 PG 를 계속 부르면 같은 매출일이 겹쳐 돈다.
 *       마지막 요청 하나가 read timeout(60초)까지, 위 전송 계층 재전송까지 겹쳐도 최악은 10분 + 2분이고 리스 안이다.</li>
 *   <li>로그에 시크릿 · Authorization · 결제키 · 주문번호 · 금액 값을 남기지 않는다 — 매출일 · 페이지 · 항목 순번 · 칸 이름 · 상태 코드 · 예외 타입만.</li>
 * </ul>
 */
@Slf4j
@Component
public class TossSettlementGatewayAdapter implements SettlementGatewayPort {

    /** 한 페이지 건수. 마지막 페이지는 받은 건수가 이보다 적은 페이지다. */
    static final int PAGE_SIZE = 5_000;
    /** 페이지 상한 — 응답이 계약과 달라 끝나지 않는 순회를 막는다(하루 100만 건). */
    static final int MAX_PAGES = 200;
    static final int MAX_RATE_LIMIT_RETRIES = 3;
    static final Duration MAX_RETRY_AFTER = Duration.ofSeconds(30);
    static final String DATE_TYPE_SOLD_DATE = "soldDate";
    static final int COLLECTION_DEADLINE_MINUTES = 10;
    /** 한 매출일 수집 전체(모든 페이지 · 429 백오프) 상한 — 매출일 수집 리스(15분)보다 짧다. */
    static final Duration COLLECTION_DEADLINE = Duration.ofMinutes(COLLECTION_DEADLINE_MINUTES);

    private static final int TOO_MANY_REQUESTS = 429;
    private static final String RETRY_AFTER = "Retry-After";

    private final TossSettlementsClient client;
    private final TossPaymentsProperties properties;
    private final JsonMapper jsonMapper;
    private final ObjectReader settlementReader;
    private final Clock clock;
    private final Sleeper sleeper;

    @Autowired
    public TossSettlementGatewayAdapter(TossSettlementsClient client, TossPaymentsProperties properties, JsonMapper jsonMapper, Clock clock) {
        this(client, properties, jsonMapper, clock, Sleeper.THREAD);
    }

    /** 시험이 앞당길 수 있는 {@link Clock} 과 대기를 기록만 하는 {@link Sleeper} 를 넣는다. */
    TossSettlementGatewayAdapter(TossSettlementsClient client, TossPaymentsProperties properties, JsonMapper jsonMapper, Clock clock, Sleeper sleeper) {
        this.client = client;
        this.properties = properties;
        this.jsonMapper = jsonMapper;
        // 최소 단위 검증에 사용할 JSON 숫자의 값을 응답 트리부터 정확히 보존한다.
        this.settlementReader = jsonMapper.reader().with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
        this.clock = clock;
        this.sleeper = sleeper;
    }

    @Override
    public List<PgSettlementItem> fetchSettlements(LocalDate soldDate) {
        Objects.requireNonNull(soldDate, "soldDate");
        Instant deadline = clock.instant().plus(COLLECTION_DEADLINE);
        Map<String, PgSettlementItem> byTransactionKey = new LinkedHashMap<>();
        for (int page = 1; page <= MAX_PAGES; page++) {
            List<PgSettlementItem> items = parsePage(fetchPage(soldDate, page, deadline), soldDate, page);
            for (PgSettlementItem item : items) {
                PgSettlementItem previous = byTransactionKey.putIfAbsent(item.transactionKey(), item);
                if (previous != null && !previous.equals(item)) {
                    log.error("toss settlement violates contract. soldDate={}, page={}, type=DuplicateTransaction", soldDate, page);
                    throw new SettlementCollectionException(Failure.CONTRACT_VIOLATION);
                }
            }
            if (items.size() < PAGE_SIZE) {
                return List.copyOf(byTransactionKey.values());
            }
        }
        log.error("toss settlement violates contract. soldDate={}, type=PageLimit", soldDate);
        throw new SettlementCollectionException(Failure.CONTRACT_VIOLATION);
    }

    private byte[] fetchPage(LocalDate soldDate, int page, Instant deadline) {
        for (int retry = 0; ; retry++) {
            // 요청마다(첫 요청 · 429 재시도 · 다음 페이지) 보내기 전에 본다 — 이미 시작한 요청은 끊지 않는다(read timeout 이 끊는다)
            if (clock.instant().isAfter(deadline)) {
                log.error("toss settlement collection deadline exceeded. soldDate={}, page={}, retry={}, type=CollectionDeadline", soldDate, page, retry);
                throw new SettlementCollectionException(Failure.UNAVAILABLE);
            }
            try {
                return client.getSettlements(properties.basicAuthorization(), soldDate, soldDate, DATE_TYPE_SOLD_DATE, page, PAGE_SIZE);
            } catch (FeignException exception) {
                if (exception.status() == TOO_MANY_REQUESTS && retry < MAX_RATE_LIMIT_RETRIES) {
                    Duration wait = backoff(retry, exception);
                    log.warn("toss settlement rate limited. soldDate={}, page={}, retry={}, waitMillis={}", soldDate, page, retry + 1, wait.toMillis());
                    sleep(wait);
                    continue;
                }
                throw classify(exception, soldDate, page);
            }
        }
    }

    /**
     * 응답 한 페이지를 정산 도메인 거래로 바꾼다 — 토스 응답 해석은 이 메서드 한 곳이다.
     *
     * <p>항목 칸은 토스 공식 Settlement 객체를 따른다 — 수수료 합 = Σ {@code fees[].supplyAmount}(없으면 0), 지급 금액 = {@code payOutAmount}(없으면 0).
     * 둘 다 대사 판정에는 쓰지 않는다 — 수수료는 결제별 수수료 조회(#362)의 원천이라 켜기 전 해석 확인이 필요하다({@code payment-guide.md} §10 미확인 가정 5). 필수 칸(거래키 · 결제키 · 통화 · 금액 · 매출일)이 없거나, 매출일이 요청한 날이 아니거나, 소수 자릿수가 통화를 넘으면
     * 계약 위반이다 — 부분 결과를 저장하지 않는다.
     *
     * <p>실패 로그에는 값을 싣지 않는다 — 매출일 · 페이지 · 항목 순번(0부터) · 칸 이름 · 예외 클래스만. 예외 메시지는 결제키 · 금액 · 날짜 원문을 품을 수 있어 찍지 않는다.
     */
    // 미확인 가정 — 운영 켜기 전 고객사 · 토스 확인
    // 1) 최상위 모양: JSON 배열(정산 항목 목록)이고 page 는 1부터다. 마지막 페이지 = 받은 건수 < size. 래퍼 객체({"data": [...]} 등)면 이 메서드만 바꾼다.
    // 2) 취소 거래 표기: 항목에 cancel 객체가 있거나 amount 가 음수면 취소 거래다. amount 가 양수로 와도 취소면 음수로 정규화한다(부호와 무관하게 |amount| 로 다룬다).
    // 3) 매입 전(당일) 전액취소: 승인 · 취소가 정산 내역에서 아예 빠질 수 있다 — 빠지면 우리 원장과 PG 내역이 어긋나 불일치로 잡힐 수 있다(실제 환불은 정상).
    // 4) 즉시할인 · 프로모션 결제: amount 가 할인 뒤 금액일 수 있다 — 그러면 우리 결제 금액(할인 전)과 PG 정산 금액이 다르다. 대사 기준 금액 확인이 필요하다.
    List<PgSettlementItem> parsePage(byte[] body, LocalDate soldDate, int page) {
        JsonNode root;
        try {
            root = body == null ? null : settlementReader.readTree(body);
        } catch (JacksonException exception) {
            throw contractViolation(soldDate, "Json");
        }
        if (root == null || !root.isArray()) {
            throw contractViolation(soldDate, "Shape");
        }
        List<PgSettlementItem> items = new ArrayList<>(root.size());
        int index = 0;
        for (JsonNode node : root) {
            try {
                items.add(toItem(jsonMapper.treeToValue(node, TossSettlementResponse.class), soldDate));
            } catch (InvalidItemException exception) {
                throw invalidItem(soldDate, page, index, exception.field(), exception.causeType());
            } catch (JacksonException | IllegalArgumentException | ArithmeticException | DateTimeException exception) {
                throw invalidItem(soldDate, page, index, "(item)", exception.getClass().getSimpleName());
            }
            index++;
        }
        return items;
    }

    private static PgSettlementItem toItem(TossSettlementResponse raw, LocalDate soldDate) {
        if (raw == null) {
            throw new InvalidItemException("(item)", "NullItem");
        }
        String transactionKey = required(raw.transactionKey(), "transactionKey");
        String paymentKey = required(raw.paymentKey(), "paymentKey");
        CurrencyCode currency = parseField("currency", () -> CurrencyCode.valueOf(required(raw.currency(), "currency")));
        LocalDate itemSoldDate = parseField("soldDate", () -> {
            LocalDate parsed = LocalDate.parse(required(raw.soldDate(), "soldDate"));
            if (!parsed.equals(soldDate)) {
                throw new IllegalArgumentException("요청한 매출일의 거래가 아닙니다");
            }
            return parsed;
        });
        long rawAmount = parseField("amount", () -> minorUnits(required(raw.amount(), "amount"), currency));
        boolean canceled = (raw.cancel() != null && raw.cancel().isObject()) || rawAmount < 0;
        long amount = parseField("amount", () -> canceled ? Math.negateExact(Math.absExact(rawAmount)) : rawAmount);
        long fee = parseField("fees", () -> feeTotal(raw.fees(), currency));
        long payOut = parseField("payOutAmount", () -> raw.payOutAmount() == null ? 0L : minorUnits(raw.payOutAmount(), currency));
        LocalDate paidOutDate = parseField("paidOutDate", () -> raw.paidOutDate() == null ? null : LocalDate.parse(raw.paidOutDate()));
        Instant approvedAt = parseField("approvedAt", () -> raw.approvedAt() == null ? null : OffsetDateTime.parse(raw.approvedAt()).toInstant());
        return parseField("(item)", () -> new PgSettlementItem(transactionKey, paymentKey, raw.orderId(), itemSoldDate, paidOutDate, methodOf(raw.method()),
            amount, fee, payOut, currency, canceled, approvedAt));
    }

    private static long feeTotal(List<TossSettlementResponse.Fee> fees, CurrencyCode currency) {
        long total = 0;
        if (fees != null) {
            for (TossSettlementResponse.Fee item : fees) {
                if (item != null && item.supplyAmount() != null) {
                    total = Math.addExact(total, minorUnits(item.supplyAmount(), currency));
                }
            }
        }
        return total;
    }

    private static <T> T required(T value, String name) {
        if (value == null) {
            throw new InvalidItemException(name, "Missing");
        }
        return value;
    }

    /** 칸 하나를 해석한다. 실패하면 칸 이름과 예외 클래스만 든 {@link InvalidItemException} 으로 바꾼다 — 원인 예외(메시지에 값이 있다)는 잇지 않는다. */
    private static <T> T parseField(String field, Supplier<T> parser) {
        try {
            return parser.get();
        } catch (InvalidItemException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            throw new InvalidItemException(field, exception.getClass().getSimpleName());
        }
    }

    /** 통화의 주 단위 숫자 → 최소 단위 정수. 음수를 받는다(취소 · 환급). 자릿수가 넘치면 반올림하지 않고 실패한다 — 조용히 깎으면 대사가 어긋난다. */
    private static long minorUnits(BigDecimal value, CurrencyCode currency) {
        return value.scaleByPowerOfTen(currency.getFractionDigits()).longValueExact();
    }

    /** 토스 결제수단 표시명 → 정산 결제수단. 모르는 값은 OTHER, 없으면 null. */
    private static SettlementPaymentMethod methodOf(String method) {
        if (method == null || method.isBlank()) {
            return null;
        }
        return switch (method) {
            case "카드" -> SettlementPaymentMethod.CARD;
            case "간편결제" -> SettlementPaymentMethod.EASY_PAY;
            case "계좌이체" -> SettlementPaymentMethod.TRANSFER;
            case "가상계좌" -> SettlementPaymentMethod.VIRTUAL_ACCOUNT;
            case "휴대폰" -> SettlementPaymentMethod.MOBILE_PHONE;
            case String giftCertificate when giftCertificate.endsWith("상품권") -> SettlementPaymentMethod.GIFT_CERTIFICATE;
            default -> SettlementPaymentMethod.OTHER;
        };
    }

    /** 1s → 2s → 4s. {@code Retry-After}(초)가 있으면 그 값(상한 30s). */
    static Duration backoff(int retry, FeignException exception) {
        Duration retryAfter = retryAfter(exception);
        return retryAfter != null ? retryAfter : Duration.ofSeconds(1L << retry);
    }

    /**
     * {@code Retry-After} 의 초 값. 없거나 숫자가 아니면(HTTP 날짜 형식 포함) null. Feign 기본 ErrorDecoder 는 이 헤더가 있으면 원래 예외를 원인으로 품은
     * {@link RetryableException} 을 던지므로 헤더는 원인 쪽에서 읽는다.
     */
    static Duration retryAfter(FeignException exception) {
        Map<String, Collection<String>> headers = exception instanceof RetryableException && exception.getCause() instanceof FeignException original
            ? original.responseHeaders() : exception.responseHeaders();
        if (headers == null) {
            return null;
        }
        for (Map.Entry<String, Collection<String>> header : headers.entrySet()) {
            if (!RETRY_AFTER.equalsIgnoreCase(header.getKey()) || header.getValue() == null || header.getValue().isEmpty()) {
                continue;
            }
            String value = header.getValue().iterator().next();
            if (value == null || !value.strip().matches("\\d{1,9}")) {
                return null;
            }
            Duration seconds = Duration.ofSeconds(Long.parseLong(value.strip()));
            return seconds.compareTo(MAX_RETRY_AFTER) > 0 ? MAX_RETRY_AFTER : seconds;
        }
        return null;
    }

    private void sleep(Duration wait) {
        try {
            sleeper.sleep(wait);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new SettlementCollectionException(Failure.UNAVAILABLE);
        }
    }

    /** 원인 예외 · 응답 본문을 싣지 않는다 — Feign 메시지에 요청 URL · 본문이 들어 있다. */
    private static SettlementCollectionException classify(FeignException exception, LocalDate soldDate, int page) {
        int status = exception.status();
        if (status == TOO_MANY_REQUESTS) {
            log.warn("toss settlement rate limit exhausted. soldDate={}, page={}", soldDate, page);
            return new SettlementCollectionException(Failure.RATE_LIMITED);
        }
        if (status >= 400 && status < 500) {
            log.error("toss settlement rejected. soldDate={}, page={}, status={}", soldDate, page, status);
            return new SettlementCollectionException(Failure.REJECTED);
        }
        // 5xx · 타임아웃 · 연결 실패(IOException 은 status -1 의 RetryableException)
        log.warn("toss settlement unavailable. soldDate={}, page={}, status={}, type={}", soldDate, page, status, exception.getClass().getSimpleName());
        return new SettlementCollectionException(Failure.UNAVAILABLE);
    }

    private static SettlementCollectionException contractViolation(LocalDate soldDate, String type) {
        log.error("toss settlement violates contract. soldDate={}, type={}", soldDate, type);
        return new SettlementCollectionException(Failure.CONTRACT_VIOLATION);
    }

    /** 값은 싣지 않는다 — 결제키 · 금액 · 주문번호가 로그에 남지 않게 칸 이름 · 예외 클래스 · 위치만. */
    private static SettlementCollectionException invalidItem(LocalDate soldDate, int page, int index, String field, String causeType) {
        log.error("toss settlement violates contract. soldDate={}, page={}, index={}, field={}, type=Fields, cause={}", soldDate, page, index, field, causeType);
        return new SettlementCollectionException(Failure.CONTRACT_VIOLATION);
    }

    /** 항목 한 칸이 계약과 다르다. 칸 이름과 원인 예외 클래스 이름만 든다 — 값 · 원인 예외는 싣지 않는다. */
    private static final class InvalidItemException extends RuntimeException {

        private final String field;
        private final String causeType;

        InvalidItemException(String field, String causeType) {
            super("invalid settlement item field: " + field, null, false, false);
            this.field = field;
            this.causeType = causeType;
        }

        String field() {
            return field;
        }

        String causeType() {
            return causeType;
        }
    }

    /** 429 백오프 대기. 시험은 기록만 하는 구현을 넣는다. */
    @FunctionalInterface
    interface Sleeper {

        Sleeper THREAD = duration -> Thread.sleep(duration.toMillis());

        void sleep(Duration duration) throws InterruptedException;
    }
}
