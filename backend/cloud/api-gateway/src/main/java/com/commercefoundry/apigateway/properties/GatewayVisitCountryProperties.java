package com.commercefoundry.apigateway.properties;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.util.unit.DataSize;

/**
 * 방문 분석 유입의 국가를 게이트웨이가 판정할지와 GeoIP(MMDB) 파일 규칙 ({@code visit-analytics.md} "국가 코드의 신뢰 경계", #226).
 *
 * <p><b>설정 형식이 틀리면 기동하지 않고, 파일 상태가 나쁘면 기동한다.</b> 켰는데 경로가 비었거나 · {@code ${...}} 가 풀리지 않았거나 · 상대 경로이거나 ·
 * 기간 · 크기가 0 이하면 기동을 거부한다. 파일이 없거나 · 읽을 수 없거나 · 손상됐거나 · 너무 크거나 · 만료됐으면 국가 미확인으로만 두고 기동은 유지한다 —
 * 국가 판정은 부가 기능이라 데이터 파일 문제가 게이트웨이 장애가 되지 않게 한다. 꺼져 있으면(기본) 나머지 값을 보지 않는다.
 *
 * @param enabled         국가를 판정해 하류에 {@code X-Visit-Country} 를 실을지. 기본 끔. 꺼져 있어도 외부가 보낸 같은 이름 헤더는 지운다
 * @param databasePath    MMDB 파일의 절대 경로. 켤 때만 필수. 데이터 파일은 저장소 · 이미지에 넣지 않고 배포 호스트에서 읽기 전용으로 마운트한다
 * @param maxDatabaseAge  빌드 시각부터 쓸 수 있는 기간. 기본 45일. 지나면 국가 미확인이다 — 갱신이 멈춘 채 낡은 판정이 쌓이지 않게
 * @param refreshInterval 파일이 바뀌었는지 보는 간격. 기본 5분. 바뀌면 재기동 없이 새 파일로 바꾼다
 * @param recordPath      레코드 안에서 국가 코드가 있는 자리(점으로 구분). 기본 {@code country.iso_code}. 공급자마다 모양이 달라 설정으로 둔다
 * @param maxFileSize     파일 크기 상한. 기본 32MB. 파일 전체를 힙에 올리므로 잘못 넣은 큰 파일이 메모리를 채우지 않게 한다
 */
@ConfigurationProperties(prefix = "gateway.visit-country")
public record GatewayVisitCountryProperties(
    @DefaultValue("false") boolean enabled,
    String databasePath,
    @DefaultValue("45d") Duration maxDatabaseAge,
    @DefaultValue("5m") Duration refreshInterval,
    @DefaultValue("country.iso_code") String recordPath,
    @DefaultValue("32MB") DataSize maxFileSize
) {

    public GatewayVisitCountryProperties {
        databasePath = databasePath == null ? "" : databasePath.strip();
        // 켤 때만 본다 — 끈 기본값에서는 경로 없이 뜬다
        if (enabled) {
            requireAbsolutePath(databasePath);
            requirePositive("max-database-age", maxDatabaseAge);
            requirePositive("refresh-interval", refreshInterval);
            if (recordPath == null || Arrays.stream(recordPath.split("\\.", -1)).anyMatch(String::isBlank)) {
                throw new IllegalArgumentException("gateway.visit-country.record-path 는 점으로 구분한 이름이어야 합니다: " + recordPath);
            }
            if (maxFileSize == null || maxFileSize.toBytes() <= 0) {
                throw new IllegalArgumentException("gateway.visit-country.max-file-size 는 0 보다 커야 합니다: " + maxFileSize);
            }
        }
    }

    /** MMDB 파일 경로. 켰을 때만 부른다. */
    public Path databaseFile() {
        return Path.of(databasePath);
    }

    /** 국가 코드까지 내려가는 이름들. 켰을 때만 부른다. */
    public List<String> recordKeys() {
        return List.of(recordPath.split("\\."));
    }

    private static void requireAbsolutePath(String databasePath) {
        if (databasePath.isEmpty() || databasePath.contains("${")) {
            throw new IllegalArgumentException("gateway.visit-country.database-path(GATEWAY_VISIT_COUNTRY_DATABASE_PATH)가 비었거나 풀리지 않았습니다.");
        }
        boolean absolute;
        try {
            absolute = Path.of(databasePath).isAbsolute();
        } catch (InvalidPathException invalid) {
            absolute = false;
        }
        if (!absolute) {
            throw new IllegalArgumentException("gateway.visit-country.database-path(GATEWAY_VISIT_COUNTRY_DATABASE_PATH)는 절대 경로여야 합니다: " + databasePath);
        }
    }

    private static void requirePositive(String name, Duration value) {
        if (value == null || value.isNegative() || value.isZero()) {
            throw new IllegalArgumentException("gateway.visit-country." + name + " 은 0 보다 커야 합니다: " + value);
        }
    }
}
