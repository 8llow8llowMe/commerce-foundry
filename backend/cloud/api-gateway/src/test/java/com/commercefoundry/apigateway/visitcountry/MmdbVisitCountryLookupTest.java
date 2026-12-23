package com.commercefoundry.apigateway.visitcountry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import com.commercefoundry.apigateway.properties.GatewayVisitCountryProperties;
import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.util.unit.DataSize;

/** GeoIP 파일의 적재 · 교체 · 만료 · 조회를 합성 MMDB 로 본다 (#226). 스레드를 만들고 끝내는 것은 {@code GatewayVisitCountryConfigTest} 가 보고, 주기 갱신 말고는 {@code refresh()} 를 직접 부른다. */
@ExtendWith(OutputCaptureExtension.class)
class MmdbVisitCountryLookupTest {

    private static final Instant BUILT = Instant.parse("2026-11-01T00:00:00Z");
    private static final Duration MAX_AGE = Duration.ofDays(45);
    private static final String PROBLEM_LOG = "visit country database problem";
    private static final String READY_LOG = "visit country database ready";
    private static final String LOOKUP_LOG = "visit country lookup failed";
    private static final String NARROW_LOG = "no sampled address has a record";

    @TempDir
    private Path directory;

    private final MutableClock clock = new MutableClock(BUILT.plus(Duration.ofDays(1)));
    private Path file;

    @BeforeEach
    void setUp() {
        file = directory.resolve("country.mmdb");
    }

    @Nested
    class Lookup {

        @ParameterizedTest
        @CsvSource({
            "198.51.100.7, KR", "203.0.113.200, US", "2001:db8:1::7, JP", "2001:db8:1:ffff::1, JP",
            // 적중하지 않는다
            "192.0.2.1,", "203.0.112.255,", "2001:db8:2::1,"
        })
        @DisplayName("IPv4 · IPv6 주소로 국가를 찾고, 데이터에 없으면 비어 있다")
        void findsCountry(String address, String expected) throws IOException {
            database().writeTo(file);

            MmdbVisitCountryLookup lookup = refreshed();

            assertThat(lookup.usable()).isTrue();
            assertThat(lookup.countryOf(address(address))).isEqualTo(Optional.ofNullable(expected));
        }

        @Test
        @DisplayName("IPv4 전용 파일에 IPv6 를 물으면 오류 없이 비어 있다")
        void ipv6AgainstIpv4OnlyDatabase(CapturedOutput output) throws IOException {
            SyntheticMmdb.ipv4Only(BUILT).country("198.51.100.0/24", "KR").writeTo(file);

            MmdbVisitCountryLookup lookup = refreshed();

            assertThat(lookup.countryOf(address("2001:db8:1::7"))).isEmpty();
            assertThat(lookup.countryOf(address("198.51.100.7"))).contains("KR");
            assertThat(output).doesNotContain(LOOKUP_LOG);
        }

        @Test
        @DisplayName("record-path 를 바꾸면 다른 모양의 레코드에서도 국가를 찾는다")
        void readsConfiguredRecordPath() throws IOException {
            SyntheticMmdb.dualStack(BUILT).record("198.51.100.0/24", Map.of("country_code", "KR")).writeTo(file);

            assertThat(refreshed("country_code").countryOf(address("198.51.100.7"))).contains("KR");
        }

        @Test
        @DisplayName("국가 자리가 없거나 문자열이 아닌 레코드는 비어 있다")
        void recordWithoutCountryIsEmpty() throws IOException {
            database().record("192.0.2.0/25", Map.of("continent", Map.of("code", "AS")))
                .record("192.0.2.128/25", Map.of("country", Map.of("iso_code", Map.of("nested", "KR"))))
                .writeTo(file);

            MmdbVisitCountryLookup lookup = refreshed();

            assertThat(lookup.countryOf(address("192.0.2.1"))).isEmpty();
            assertThat(lookup.countryOf(address("192.0.2.200"))).isEmpty();
        }

        @Test
        @DisplayName("조회 중 예외가 나도 비어 있을 뿐이고, 로그에는 주소 없이 클래스 이름만 한 줄 남는다")
        void lookupFailureIsUnknown(CapturedOutput output) throws IOException {
            // 203.0.113.0/24 의 "US" 문자열 자리를 파일 밖을 가리키는 포인터로 바꾼다 — 좁은 대역이라 적재 표본에는 들지 않는다
            byte[] bytes = database().bytes();
            bytes[indexOf(bytes, "BUS")] = 0x38;
            Files.write(file, bytes);
            MmdbVisitCountryLookup lookup = refreshed();

            assertThat(lookup.countryOf(address("198.51.100.7"))).contains("KR");
            assertThat(lookup.countryOf(address("203.0.113.7"))).isEmpty();
            assertThat(lookup.countryOf(address("203.0.113.8"))).isEmpty();

            assertThat(occurrences(output, LOOKUP_LOG)).isEqualTo(1);
            assertThat(output).contains("reason=InvalidDatabaseException").doesNotContain("203.0.113.").doesNotContain("198.51.100.");
        }
    }

    @Nested
    class BadFile {

        @Test
        @DisplayName("파일이 없으면 예외 없이 쓸 수 없는 상태이고, 나중에 생기면 재기동 없이 쓴다")
        void missingFileAppearsLater(CapturedOutput output) throws IOException {
            MmdbVisitCountryLookup lookup = refreshed();
            assertUnusable(lookup);
            assertThat(output).contains("status=MISSING");

            database().replace(file);
            lookup.refresh();

            assertThat(lookup.countryOf(address("198.51.100.7"))).contains("KR");
        }

        @ParameterizedTest
        @ValueSource(ints = {0, 1, 4096})
        @DisplayName("MMDB 가 아닌 파일은 손상으로 보고 쓰지 않는다")
        void garbageIsInvalid(int size, CapturedOutput output) throws IOException {
            byte[] garbage = new byte[size];
            Arrays.fill(garbage, (byte) 0x5A);
            Files.write(file, garbage);

            assertUnusable(refreshed());
            assertThat(output).contains("status=INVALID");
        }

        @Test
        @DisplayName("뒤가 잘린 파일 · 데이터가 깨진 파일은 쓰지 않는다")
        void truncatedOrBrokenIsInvalid(CapturedOutput output) throws IOException {
            byte[] bytes = database().bytes();
            Files.write(file, Arrays.copyOf(bytes, bytes.length / 2));
            assertUnusable(refreshed());

            // 트리와 메타데이터는 온전하고 데이터 구역의 레코드 하나만 깨졌다 — 다른 표본에서 국가를 찾아도 받지 않는다
            byte[] broken = SyntheticMmdb.dualStack(BUILT).country("0.0.0.0/1", "US").country("128.0.0.0/1", "KR").bytes();
            broken[indexOf(broken, "BKR")] = 0x38;
            Files.write(file, broken);
            assertUnusable(refreshed());

            assertThat(occurrences(output, "status=INVALID")).isEqualTo(2);
        }

        @Test
        @DisplayName("디렉터리면 읽을 수 없는 상태다")
        void directoryIsUnreadable(CapturedOutput output) throws IOException {
            Files.createDirectory(file);

            assertUnusable(refreshed());
            assertThat(output).contains("status=UNREADABLE");
        }

        @Test
        @DisplayName("크기 상한을 넘으면 읽지 않는다")
        void tooLargeFileIsNotRead(CapturedOutput output) throws IOException {
            database().writeTo(file);

            MmdbVisitCountryLookup lookup = lookup("country.iso_code", DataSize.ofBytes(Files.size(file) - 1));
            lookup.refresh();
            assertUnusable(lookup);
            assertThat(output).contains("status=TOO_LARGE");

            MmdbVisitCountryLookup exact = lookup("country.iso_code", DataSize.ofBytes(Files.size(file)));
            exact.refresh();
            assertThat(exact.usable()).isTrue();
        }

        @ParameterizedTest
        @CsvSource({
            "0.0.0.0/1, KR, country_code", "128.0.0.0/1, KR, country_code", "2000::/3, KR, country_code",
            // 자리는 맞지만 ISO 코드가 아니다
            "0.0.0.0/1, ZZ, country.iso_code"
        })
        @DisplayName("표본에 레코드는 있는데 record-path 에서 ISO 국가 코드를 한 건도 찾지 못하는 파일은 쓰지 않는다 — 조용히 전부 미확인이 되지 않게")
        void recordPathMismatchIsInvalid(String cidr, String code, String recordPath, CapturedOutput output) throws IOException {
            SyntheticMmdb.dualStack(BUILT).country(cidr, code).writeTo(file);

            assertUnusable(refreshed(recordPath));
            assertThat(output).contains("status=INVALID").contains("no country at record-path");
        }

        @Test
        @DisplayName("빌드 시각이 하루를 넘게 앞선 파일은 쓰지 않는다 — 하루까지는 시계 오차로 본다")
        void futureBuildTimeIsInvalid(CapturedOutput output) throws IOException {
            Instant skewLimit = clock.now.plus(Duration.ofDays(1));
            SyntheticMmdb.dualStack(skewLimit.plusSeconds(1)).country("198.51.100.0/24", "KR").writeTo(file);
            assertUnusable(refreshed());
            assertThat(output).contains("status=INVALID").contains("build time is in the future");

            SyntheticMmdb.dualStack(skewLimit).country("198.51.100.0/24", "KR").writeTo(file);
            assertThat(refreshed().countryOf(address("198.51.100.7"))).contains("KR");
        }

        @Test
        @DisplayName("두 자식이 같은 노드를 가리키는 사다리형 트리에도 기동이 멈추지 않는다")
        void ladderTreeDoesNotBlockStart() throws IOException {
            SyntheticMmdb.ladder(100, BUILT).writeTo(file);
            assertThat(Files.size(file)).isLessThan(1024);

            try (MmdbVisitCountryLookup lookup = lookup("country.iso_code", DataSize.ofMegabytes(1))) {
                assertTimeoutPreemptively(Duration.ofSeconds(5), lookup::start);

                assertThat(lookup.usable()).isTrue();
                assertThat(lookup.countryOf(address("198.51.100.7"))).isEmpty();
                assertThat(lookup.countryOf(address("2001:db8:1::7"))).isEmpty();
            }
        }
    }

    @Nested
    class Coverage {

        @Test
        @DisplayName("표본에 레코드가 하나도 없는 좁은 대역 파일은 받아들이되 WARN 으로 알린다")
        void narrowDatabaseIsAcceptedWithWarning(CapturedOutput output) throws IOException {
            database().writeTo(file);

            MmdbVisitCountryLookup lookup = refreshed();
            lookup.refresh();

            assertThat(lookup.countryOf(address("198.51.100.7"))).contains("KR");
            assertThat(output).contains("WARN").doesNotContain(PROBLEM_LOG);
            assertThat(occurrences(output, NARROW_LOG)).isEqualTo(1);
        }

        @ParameterizedTest
        @ValueSource(strings = {"0.0.0.0/1", "128.0.0.0/1", "2000::/3"})
        @DisplayName("표본은 IPv4 전 범위와 IPv6 를 함께 본다 — 어느 쪽에만 레코드가 있어도 좁은 파일로 알리지 않는다")
        void sampleCoversBothFamilies(String cidr, CapturedOutput output) throws IOException {
            SyntheticMmdb.dualStack(BUILT).country(cidr, "KR").writeTo(file);

            assertThat(refreshed().usable()).isTrue();
            assertThat(output).contains(READY_LOG).doesNotContain(NARROW_LOG);
        }
    }

    @Nested
    class Expiry {

        @Test
        @DisplayName("빌드 시각 + 최대 기간이 지난 파일은 쓰지 않는다")
        void expiredFileIsNotUsed(CapturedOutput output) throws IOException {
            database().writeTo(file);
            clock.now = BUILT.plus(MAX_AGE);

            assertUnusable(refreshed());
            assertThat(output).contains("status=EXPIRED");
        }

        @Test
        @DisplayName("쓰던 파일도 기간이 지난 순간부터 쓰지 않는다 — 갱신 주기를 기다리지 않는다")
        void databaseExpiresWhileInUse(CapturedOutput output) throws IOException {
            database().writeTo(file);
            clock.now = BUILT.plus(MAX_AGE).minusMillis(1);
            MmdbVisitCountryLookup lookup = refreshed();
            assertThat(lookup.countryOf(address("198.51.100.7"))).contains("KR");

            clock.now = BUILT.plus(MAX_AGE);

            assertUnusable(lookup);
            lookup.refresh();
            assertThat(output).contains("status=EXPIRED");
        }
    }

    @Nested
    class Replacement {

        @Test
        @DisplayName("이름을 바꿔 교체한 새 파일을 다음 확인에서 쓴다 — 시각과 크기가 같아도 알아본다")
        void renamedFileIsPickedUp() throws IOException {
            database().writeTo(file);
            MmdbVisitCountryLookup lookup = refreshed();
            FileTime modified = Files.getLastModifiedTime(file);
            long size = Files.size(file);

            SyntheticMmdb.dualStack(BUILT).country("198.51.100.0/24", "DE").country("203.0.113.0/24", "US").country("2001:db8:1::/48", "JP").replace(file);
            Files.setLastModifiedTime(file, modified);
            assertThat(Files.size(file)).isEqualTo(size);
            assertThat(lookup.countryOf(address("198.51.100.7"))).as("확인하기 전").contains("KR");
            lookup.refresh();

            assertThat(lookup.countryOf(address("198.51.100.7"))).contains("DE");
        }

        @ParameterizedTest
        @ValueSource(strings = {"garbage", "expired", "future", "missing", "too-large"})
        @DisplayName("새 파일이 불량이면 이전 것을 계속 쓰고, 다시 정상이 되면 바꾼다")
        void badReplacementKeepsPrevious(String kind, CapturedOutput output) throws IOException {
            database().writeTo(file);
            MmdbVisitCountryLookup lookup = lookup("country.iso_code", DataSize.ofKilobytes(4));
            lookup.refresh();

            switch (kind) {
                case "garbage" -> SyntheticMmdb.replace(file, new byte[100]);
                case "expired" -> SyntheticMmdb.dualStack(BUILT.minus(MAX_AGE)).country("198.51.100.0/24", "DE").replace(file);
                case "future" -> SyntheticMmdb.dualStack(clock.now.plus(Duration.ofDays(2))).country("198.51.100.0/24", "DE").replace(file);
                case "missing" -> Files.delete(file);
                default -> SyntheticMmdb.replace(file, new byte[5000]);
            }
            lookup.refresh();
            lookup.refresh();

            assertThat(lookup.countryOf(address("198.51.100.7"))).contains("KR");
            assertThat(occurrences(output, PROBLEM_LOG)).isEqualTo(1);
            assertThat(output).contains("previous database stays in use");

            SyntheticMmdb.dualStack(BUILT).country("198.51.100.0/24", "DE").replace(file);
            lookup.refresh();
            assertThat(lookup.countryOf(address("198.51.100.7"))).contains("DE");
        }

        @Test
        @DisplayName("불량으로 판정한 같은 파일은 다시 읽지 않는다 — 시각 · 크기 · 파일 번호가 그대로면 내용이 바뀌어도 읽지 않는다")
        void judgedFileIsNotReadAgain() throws IOException {
            byte[] good = database().bytes();
            Files.write(file, new byte[good.length]);
            FileTime modified = Files.getLastModifiedTime(file);
            MmdbVisitCountryLookup lookup = refreshed();

            Files.write(file, good, StandardOpenOption.WRITE);
            Files.setLastModifiedTime(file, modified);
            lookup.refresh();
            assertUnusable(lookup);

            Files.setLastModifiedTime(file, FileTime.from(modified.toInstant().plusSeconds(1)));
            lookup.refresh();
            assertThat(lookup.usable()).isTrue();
        }
    }

    @Nested
    class Logs {

        @Test
        @DisplayName("상태가 바뀔 때 한 줄, 나쁜 상태가 이어지면 1시간마다 한 줄만 남긴다")
        void logsOncePerStateAndHourly(CapturedOutput output) throws IOException {
            MmdbVisitCountryLookup lookup = refreshed();
            lookup.refresh();
            clock.advance(Duration.ofMinutes(59));
            lookup.refresh();
            assertThat(occurrences(output, PROBLEM_LOG)).isEqualTo(1);

            clock.advance(Duration.ofMinutes(1));
            lookup.refresh();
            lookup.refresh();
            assertThat(occurrences(output, PROBLEM_LOG)).as("1시간 뒤 다시 한 줄").isEqualTo(2);

            database().replace(file);
            lookup.refresh();
            clock.advance(Duration.ofHours(5));
            lookup.refresh();
            assertThat(occurrences(output, PROBLEM_LOG)).isEqualTo(2);
            assertThat(occurrences(output, READY_LOG)).as("정상 상태는 다시 알리지 않는다").isEqualTo(1);
        }
    }

    @Test
    @DisplayName("start 뒤에는 갱신 스레드가 주기마다 새 파일을 스스로 반영한다")
    void refreshThreadPicksUpReplacement() throws Exception {
        database().writeTo(file);
        try (MmdbVisitCountryLookup lookup = lookup("country.iso_code", DataSize.ofMegabytes(1), Duration.ofMillis(20))) {
            lookup.start();
            assertThat(lookup.countryOf(address("198.51.100.7"))).as("첫 적재는 start 가 끝나기 전에 마친다").contains("KR");

            SyntheticMmdb.dualStack(BUILT).country("198.51.100.0/24", "DE").replace(file);

            long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
            while (!lookup.countryOf(address("198.51.100.7")).equals(Optional.of("DE")) && System.nanoTime() < deadline) {
                Thread.sleep(20);
            }
            assertThat(lookup.countryOf(address("198.51.100.7"))).contains("DE");
        }
    }

    private static SyntheticMmdb database() {
        return SyntheticMmdb.dualStack(BUILT).country("198.51.100.0/24", "KR").country("203.0.113.0/24", "US").country("2001:db8:1::/48", "JP");
    }

    private MmdbVisitCountryLookup refreshed() {
        return refreshed("country.iso_code");
    }

    private MmdbVisitCountryLookup refreshed(String recordPath) {
        MmdbVisitCountryLookup lookup = lookup(recordPath, DataSize.ofMegabytes(1));
        lookup.refresh();
        return lookup;
    }

    private MmdbVisitCountryLookup lookup(String recordPath, DataSize maxFileSize) {
        return lookup(recordPath, maxFileSize, Duration.ofMinutes(5));
    }

    private MmdbVisitCountryLookup lookup(String recordPath, DataSize maxFileSize, Duration refreshInterval) {
        return new MmdbVisitCountryLookup(
            new GatewayVisitCountryProperties(true, file.toString(), MAX_AGE, refreshInterval, recordPath, maxFileSize), clock);
    }

    private static void assertUnusable(MmdbVisitCountryLookup lookup) throws UnknownHostException {
        assertThat(lookup.usable()).isFalse();
        assertThat(lookup.countryOf(address("198.51.100.7"))).isEmpty();
    }

    private static InetAddress address(String literal) throws UnknownHostException {
        return InetAddress.getByName(literal);
    }

    private static int occurrences(CapturedOutput output, String text) {
        return (int) Pattern.compile(Pattern.quote(text)).matcher(output.getAll()).results().count();
    }

    /** 길이 2 문자열의 제어 바이트(0x42 = 'B')부터 찾는다. */
    private static int indexOf(byte[] bytes, String text) {
        int index = new String(bytes, StandardCharsets.ISO_8859_1).indexOf(text);
        assertThat(index).isNotNegative();
        return index;
    }

    private static final class MutableClock extends Clock {

        private Instant now;

        private MutableClock(Instant now) {
            this.now = now;
        }

        private void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    }
}
