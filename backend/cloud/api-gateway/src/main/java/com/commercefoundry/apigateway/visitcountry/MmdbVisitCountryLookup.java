package com.commercefoundry.apigateway.visitcountry;

import com.commercefoundry.apigateway.properties.GatewayVisitCountryProperties;
import com.maxmind.db.InvalidDatabaseException;
import com.maxmind.db.Reader;
import java.io.IOException;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import lombok.extern.slf4j.Slf4j;

/**
 * MMDB 파일을 메모리에 올려 국가를 찾는다 ({@code visit-analytics.md} "국가 코드의 신뢰 경계", #226).
 *
 * <ul>
 *   <li><b>파일 상태가 나빠도 기동 · 요청을 막지 않는다.</b> 없음 · 읽기 불가 · 손상 · 크기 초과 · 만료 · 조회 예외는 모두 국가 미확인이다. 헬스에도 넣지 않고 로그로만 알린다.</li>
 *   <li><b>파일을 메모리로 읽는다({@link Reader.FileMode#MEMORY}).</b> 메모리 맵은 쓰지 않는다 — 쓰는 중인 파일을 배포 쪽이 제자리에서 줄이면 접근한 스레드가 JVM 오류로 죽는다.</li>
 *   <li><b>파일 확인 · 적재는 기동 스레드(첫 적재)와 전용 데몬 스레드에서만 한다.</b> 요청 스레드(이벤트 루프)는 {@link #active} 만 읽는다.</li>
 *   <li><b>바뀐 파일은 검증을 통과해야 바꾼다.</b> 새 파일이 불량이면 이전 것을 만료까지 그대로 쓰고, 판정이 끝난 같은 파일은 다시 읽지 않는다.</li>
 *   <li>이전 {@link Reader} 는 닫지 않고 참조만 버린다 — 닫으면 그 순간 조회 중인 요청이 예외를 받는다. 메모리만 쓰므로 닫지 않아 남는 자원은 없다.</li>
 * </ul>
 *
 * <p>라이브러리 예외의 메시지에는 조회한 주소가 들어간다. 그래서 <b>예외는 클래스 이름만 남기고</b> 주소 · 국가 코드는 남기지 않는다.
 */
@Slf4j
public final class MmdbVisitCountryLookup implements VisitCountryLookup, AutoCloseable {

    static final String THREAD_NAME = "visit-country-refresh";
    /** 상태가 그대로 나쁠 때 다시 알리는 간격. */
    static final Duration REMINDER_INTERVAL = Duration.ofHours(1);
    /** 빌드 시각이 지금보다 이만큼 넘게 앞선 파일은 받지 않는다. 만료를 빌드 시각으로 세므로 미래 시각이면 그만큼 늦게 만료된다. */
    static final Duration MAX_CLOCK_SKEW = Duration.ofDays(1);
    /**
     * 적재할 때 조회해 보는 주소 수. 파일의 네트워크를 순회하지 않는다 — 두 자식이 같은 노드를 가리키는 트리는 1KB 가 안 되는 파일로도 순회가 끝나지 않는다.
     * 주소 하나의 조회는 트리 깊이(128)와 라이브러리의 레코드 크기 상한으로 끝나므로 비용이 이 수로 묶인다.
     */
    private static final int IPV4_SAMPLES = 768;
    private static final int IPV6_SAMPLES = 256;

    private static final int IPV4_ONLY = 4;
    private static final int IPV6_BYTES = 16;

    private final Path databaseFile;
    private final List<String> recordKeys;
    private final Duration maxDatabaseAge;
    private final Duration refreshInterval;
    private final long maxFileBytes;
    private final Clock clock;

    private final AtomicReference<ActiveDatabase> active = new AtomicReference<>();
    private final AtomicLong nextLookupWarnAtMillis = new AtomicLong(Long.MIN_VALUE);

    // 아래는 기동 스레드가 먼저 쓰고 그 뒤 갱신 스레드만 쓴다 — 예약(schedule)이 둘 사이의 순서를 보장한다
    private FileSignature judgedSignature;
    private FileCheck judgedCheck;
    private ReportedState reported;
    private Instant nextReminderAt;
    private ScheduledExecutorService scheduler;

    public MmdbVisitCountryLookup(GatewayVisitCountryProperties properties, Clock clock) {
        this.databaseFile = properties.databaseFile();
        this.recordKeys = properties.recordKeys();
        this.maxDatabaseAge = properties.maxDatabaseAge();
        this.refreshInterval = properties.refreshInterval();
        this.maxFileBytes = properties.maxFileSize().toBytes();
        this.clock = clock;
    }

    /** 첫 적재를 부른 스레드에서 끝내고 갱신 스레드를 시작한다. */
    public void start() {
        refresh();
        scheduler = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name(THREAD_NAME).factory());
        scheduler.scheduleWithFixedDelay(this::refresh, refreshInterval.toMillis(), refreshInterval.toMillis(), TimeUnit.MILLISECONDS);
    }

    @Override
    public void close() {
        if (scheduler != null) {
            scheduler.shutdownNow();
        }
    }

    @Override
    public boolean usable() {
        return isFresh(active.get());
    }

    @Override
    public Optional<String> countryOf(InetAddress address) {
        ActiveDatabase database = active.get();
        if (!isFresh(database)) {
            return Optional.empty();
        }
        // IPv4 전용 파일에 IPv6 를 물으면 라이브러리가 예외를 던진다. 정상 방문이므로 오류로 다루지 않는다
        if (address instanceof Inet6Address && database.reader().getMetadata().ipVersion() == IPV4_ONLY) {
            return Optional.empty();
        }
        try {
            return countryIn(database.reader().get(address, Map.class));
        } catch (IOException | RuntimeException | StackOverflowError failure) {
            warnLookupFailure(failure);
            return Optional.empty();
        }
    }

    /** 파일을 보고 바뀌었으면 새로 읽는다. 기동 스레드와 갱신 스레드에서만 부른다. 예외를 던지지 않는다 — 던지면 주기 실행이 멈춘다. */
    void refresh() {
        FileCheck check;
        try {
            check = check();
        } catch (RuntimeException unexpected) {
            check = FileCheck.of(FileStatus.UNREADABLE, unexpected);
        }
        // 종료하면서 끊긴 읽기는 파일 문제가 아니므로 알리지 않는다
        if (scheduler == null || !scheduler.isShutdown()) {
            report(check);
        }
    }

    private FileCheck check() {
        FileSignature signature;
        try {
            BasicFileAttributes attributes = Files.readAttributes(databaseFile, BasicFileAttributes.class);
            if (!attributes.isRegularFile()) {
                return FileCheck.of(FileStatus.UNREADABLE);
            }
            signature = new FileSignature(attributes.lastModifiedTime(), attributes.size(), attributes.fileKey());
        } catch (NoSuchFileException missing) {
            return FileCheck.of(FileStatus.MISSING);
        } catch (IOException unreadable) {
            return FileCheck.of(FileStatus.UNREADABLE, unreadable);
        }
        if (signature.equals(judgedSignature)) {
            return judgedCheck;
        }
        FileCheck check = load(signature.size());
        // 읽기 오류(권한 · 읽는 중 교체)는 파일 내용의 판정이 아니다 — 서명이 같아도 다음 주기에 다시 읽는다
        if (check.status() != FileStatus.UNREADABLE) {
            judgedSignature = signature;
            judgedCheck = check;
        }
        return check;
    }

    /** 검증을 통과한 파일만 {@link #active} 에 넣는다. 통과하지 못하면 이전 것이 그대로 남는다. */
    private FileCheck load(long size) {
        if (size > maxFileBytes) {
            return FileCheck.of(FileStatus.TOO_LARGE);
        }
        try {
            Reader reader = new Reader(databaseFile.toFile(), Reader.FileMode.MEMORY);
            Instant builtAt = reader.getMetadata().buildTime();
            if (builtAt.isAfter(clock.instant().plus(MAX_CLOCK_SKEW))) {
                return new FileCheck(FileStatus.INVALID, "build time is in the future");
            }
            ActiveDatabase database = new ActiveDatabase(reader, builtAt.plus(maxDatabaseAge));
            if (!isFresh(database)) {
                return FileCheck.of(FileStatus.EXPIRED);
            }
            FileCheck sampled = checkSample(reader);
            if (sampled.status() == FileStatus.READY) {
                active.set(database);
            }
            return sampled;
        } catch (InvalidDatabaseException invalid) {
            return FileCheck.of(FileStatus.INVALID, invalid);
        } catch (IOException unreadable) {
            return FileCheck.of(FileStatus.UNREADABLE, unreadable);
        } catch (RuntimeException | StackOverflowError invalid) {
            // 깨진 파일은 라이브러리의 런타임 예외나, 자기를 가리키는 레코드의 끝없는 재귀로도 드러난다
            return FileCheck.of(FileStatus.INVALID, invalid);
        }
    }

    /**
     * 표본 주소를 모두 조회해 본다. 하나라도 예외가 나면 깨진 파일이다(부른 쪽이 불량으로 바꾼다).
     * 레코드는 있는데 국가가 한 건도 없으면 {@code record-path} 가 이 파일과 맞지 않는 것이다 — 그대로 쓰면 오류 없이 모든 유입이 미확인이 되므로 불량으로 본다.
     * 레코드가 아예 없으면 좁은 대역만 담은 파일일 수 있어 받아들이고 로그로 알린다.
     */
    private FileCheck checkSample(Reader reader) throws IOException {
        boolean anyRecord = false;
        boolean anyCountry = false;
        for (InetAddress address : sampleAddresses(reader.getMetadata().ipVersion())) {
            Map<?, ?> found = reader.get(address, Map.class);
            anyRecord |= found != null;
            anyCountry |= countryIn(found).filter(IsoCountryCodes::contains).isPresent();
        }
        if (!anyRecord) {
            return FileCheck.NO_SAMPLED_RECORD;
        }
        return anyCountry ? FileCheck.of(FileStatus.READY) : new FileCheck(FileStatus.INVALID, "no country at record-path");
    }

    /**
     * IPv4 전 범위와 IPv6 전역 유니캐스트({@code 2000::/3})를 같은 크기로 나눈 구간의 가운데 주소들. 같은 파일의 판정이 실행마다 같도록 난수를 쓰지 않는다.
     * IPv4 전용 파일에 IPv6 를 물으면 라이브러리가 예외를 던지므로 넣지 않는다.
     */
    private static List<InetAddress> sampleAddresses(int ipVersion) throws UnknownHostException {
        List<InetAddress> addresses = new ArrayList<>(IPV4_SAMPLES + IPV6_SAMPLES);
        for (int index = 0; index < IPV4_SAMPLES; index++) {
            int middle = (int) (((2L * index + 1) << (Integer.SIZE - 1)) / IPV4_SAMPLES);
            addresses.add(InetAddress.getByAddress(ByteBuffer.allocate(Integer.BYTES).putInt(middle).array()));
        }
        if (ipVersion != IPV4_ONLY) {
            for (int index = 0; index < IPV6_SAMPLES; index++) {
                // 앞 3비트(001) 다음 8비트가 구간 번호이고, 그 아래 첫 비트를 세우면 구간의 가운데다
                int firstGroup = 0x2000 | index << 5 | 0x10;
                addresses.add(InetAddress.getByAddress(ByteBuffer.allocate(IPV6_BYTES).putShort((short) firstGroup).array()));
            }
        }
        return addresses;
    }

    private Optional<String> countryIn(Object data) {
        Object value = data;
        for (String key : recordKeys) {
            if (!(value instanceof Map<?, ?> fields)) {
                return Optional.empty();
            }
            value = fields.get(key);
        }
        return value instanceof String code ? Optional.of(code) : Optional.empty();
    }

    private boolean isFresh(ActiveDatabase database) {
        return database != null && clock.instant().isBefore(database.expiresAt());
    }

    /** 상태가 바뀔 때 한 줄, 나쁜 상태가 이어지면 {@link #REMINDER_INTERVAL} 마다 한 줄. */
    private void report(FileCheck check) {
        ActiveDatabase database = active.get();
        boolean usable = isFresh(database);
        // 파일은 그대로인데 시간이 지나 만료된 경우다
        FileCheck current = check.status() == FileStatus.READY && !usable ? FileCheck.of(FileStatus.EXPIRED) : check;
        ReportedState state = new ReportedState(current, usable, database == null ? null : database.expiresAt());
        Instant now = clock.instant();
        if (state.equals(reported) && (current.status() == FileStatus.READY || now.isBefore(nextReminderAt))) {
            return;
        }
        reported = state;
        nextReminderAt = now.plus(REMINDER_INTERVAL);
        if (current.equals(FileCheck.NO_SAMPLED_RECORD)) {
            log.warn("visit country database ready, but {} - it covers few addresses. expiresAt={}", current.reason(), state.expiresAt());
        } else if (current.status() == FileStatus.READY) {
            log.info("visit country database ready. expiresAt={}", state.expiresAt());
        } else {
            log.warn("visit country database problem. status={}, reason={}, {}, expiresAt={}, nextWarnIn={}", current.status(), current.reason(),
                usable ? "previous database stays in use" : "every visit country is unknown", state.expiresAt(), REMINDER_INTERVAL);
        }
    }

    /** 요청마다 쌓이지 않게 간격마다 한 줄만 남긴다. 예외 메시지에는 방문자 주소가 들어 있어 클래스 이름만 쓴다. */
    private void warnLookupFailure(Throwable failure) {
        long now = clock.millis();
        long next = nextLookupWarnAtMillis.get();
        if (now >= next && nextLookupWarnAtMillis.compareAndSet(next, now + REMINDER_INTERVAL.toMillis())) {
            log.warn("visit country lookup failed, country is unknown. reason={}, nextWarnIn={}", failure.getClass().getSimpleName(), REMINDER_INTERVAL);
        }
    }

    private enum FileStatus {
        READY, MISSING, UNREADABLE, TOO_LARGE, INVALID, EXPIRED
    }

    /** 파일 한 번 확인한 결과. {@code reason} 은 로그용이고 예외 메시지를 싣지 않는다. */
    private record FileCheck(FileStatus status, String reason) {

        /** 받아들이지만 좁은 대역만 담은 파일로 보인다. */
        static final FileCheck NO_SAMPLED_RECORD = new FileCheck(FileStatus.READY, "no sampled address has a record");

        static FileCheck of(FileStatus status) {
            return new FileCheck(status, "-");
        }

        static FileCheck of(FileStatus status, Throwable failure) {
            return new FileCheck(status, failure.getClass().getSimpleName());
        }
    }

    /** 같은 파일인지 가르는 값. 이름 바꾸기로 교체하면 시각 · 크기가 같아도 {@code fileKey}(inode)가 달라진다. */
    private record FileSignature(FileTime modifiedAt, long size, Object fileKey) {
    }

    private record ActiveDatabase(Reader reader, Instant expiresAt) {
    }

    private record ReportedState(FileCheck check, boolean usable, Instant expiresAt) {
    }
}
