package com.commercefoundry.domainlayer.migration.application.service.processor;

import static com.commercefoundry.domainlayer.migration.application.port.out.Cafe24ManagedImageStoragePort.MAX_IMAGE_BYTES;

import com.commercefoundry.storage.image.ImageFormat;
import java.io.IOException;
import java.io.InputStream;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** #678의 이미지 취득 검증 경계. 호스트와 원본 URL의 승인 목록은 신뢰된 호출자가 제공한다. */
final class Cafe24ManagedImageFetchValidator {

    static final int MAX_BODY_BYTES = MAX_IMAGE_BYTES;

    private static final String DNS_LABEL = "[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?";
    private static final Pattern DNS_HOST = Pattern.compile(DNS_LABEL + "(?:\\." + DNS_LABEL + ")+");
    private static final String BINARY_CONTENT_TYPE = "application/octet-stream";

    private final Set<String> approvedHosts;
    private final Set<String> approvedSources;
    private final Resolver resolver;
    private final Exchange exchange;

    Cafe24ManagedImageFetchValidator(Set<String> approvedHosts, Set<String> approvedSources, Resolver resolver, Exchange exchange) {
        this.approvedHosts = approvedHosts.stream().map(Cafe24ManagedImageFetchValidator::normalizeAllowedHost).collect(Collectors.toUnmodifiableSet());
        this.approvedSources = Set.copyOf(approvedSources);
        this.resolver = Objects.requireNonNull(resolver);
        this.exchange = Objects.requireNonNull(exchange);
    }

    ValidatedImage fetch(String source) {
        if (source == null || !approvedSources.contains(source)) {
            throw new Rejected(Reason.SOURCE_NOT_APPROVED);
        }
        URI uri = parseSource(source);
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        if (!approvedHosts.contains(host)) {
            throw new Rejected(Reason.HOST_NOT_ALLOWED);
        }
        List<InetAddress> addresses = resolveOnce(host);
        if (addresses.isEmpty() || addresses.stream().anyMatch(address -> !publicAddress(address))) {
            throw new Rejected(Reason.DESTINATION_NOT_ALLOWED);
        }
        String path = uri.getRawPath().isEmpty() ? "/" : uri.getRawPath();
        String target = uri.getRawQuery() == null ? path : path + "?" + uri.getRawQuery();
        return readImage(new PinnedRequest(host, addresses.getFirst(), target));
    }

    private static URI parseSource(String source) {
        URI uri;
        try {
            uri = URI.create(source);
        } catch (IllegalArgumentException exception) {
            throw new Rejected(Reason.INVALID_SOURCE_URL);
        }
        String host = uri.getHost();
        if (!"https".equalsIgnoreCase(uri.getScheme()) || host == null || uri.getRawUserInfo() != null || uri.getRawFragment() != null) {
            throw new Rejected(Reason.INVALID_SOURCE_URL);
        }
        String authority = uri.getRawAuthority();
        if (!authority.equalsIgnoreCase(host) && !authority.equalsIgnoreCase(host + ":443")) {
            throw new Rejected(Reason.INVALID_SOURCE_URL);
        }
        // 원래 호스트에 대한 경로·질의만 전송 경계로 넘길 수 있다.
        if (!dnsHost(host.toLowerCase(Locale.ROOT)) || uri.getRawPath().startsWith("//") || !source.equals(uri.toASCIIString())) {
            throw new Rejected(Reason.INVALID_SOURCE_URL);
        }
        return uri;
    }

    private static String normalizeAllowedHost(String host) {
        String normalized = Objects.requireNonNull(host).toLowerCase(Locale.ROOT);
        if (!dnsHost(normalized)) {
            throw new IllegalArgumentException("이관 이미지 호스트 설정은 정규 DNS 이름이어야 합니다.");
        }
        return normalized;
    }

    private static boolean dnsHost(String host) {
        if (host.length() > 253 || !DNS_HOST.matcher(host).matches()) {
            return false;
        }
        return host.substring(host.lastIndexOf('.') + 1).chars().anyMatch(value -> value >= 'a' && value <= 'z');
    }

    private List<InetAddress> resolveOnce(String host) {
        try {
            return List.copyOf(resolver.resolve(host));
        } catch (IOException | RuntimeException exception) {
            throw new Rejected(Reason.RESOLUTION_FAILED);
        }
    }

    private static boolean publicAddress(InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
            || address.isSiteLocalAddress() || address.isMulticastAddress()) {
            return false;
        }
        byte[] raw = address.getAddress();
        int first = Byte.toUnsignedInt(raw[0]);
        int second = Byte.toUnsignedInt(raw[1]);
        int third = Byte.toUnsignedInt(raw[2]);
        if (address instanceof Inet4Address) {
            // 공유 주소, 특수 목적, 문서·시험 및 예약 주소도 연결 대상에서 제외한다.
            return first != 0 && first < 224
                && !(first == 100 && second >= 64 && second <= 127)
                && !(first == 192 && second == 0 && (third == 0 || third == 2))
                && !(first == 192 && second == 88 && third == 99)
                && !(first == 198 && (second == 18 || second == 19))
                && !(first == 198 && second == 51 && third == 100)
                && !(first == 203 && second == 0 && third == 113);
        }
        if (address instanceof Inet6Address ipv6) {
            // 전역 유니캐스트 범위 중 특수 목적, 전환·문서 주소는 허용하지 않는다.
            return ipv6.getScopeId() == 0 && ipv6.getScopedInterface() == null
                && first >= 0x20 && first <= 0x3f
                && !(first == 0x20 && second == 0x01 && (third < 2 || (third == 0x0d && raw[3] == (byte) 0xb8)))
                && !(first == 0x20 && second == 0x02)
                && !(first == 0x3f && second == 0xff);
        }
        return false;
    }

    private ValidatedImage readImage(PinnedRequest request) {
        try (RawResponse response = exchange.get(request)) {
            if (response.status() >= 300 && response.status() < 400) {
                throw new Rejected(Reason.REDIRECT);
            }
            if (response.status() == 429 || response.status() >= 500) {
                throw new Rejected(Reason.RESPONSE_UNAVAILABLE);
            }
            if (response.status() != 200) {
                throw new Rejected(Reason.RESPONSE_STATUS);
            }
            Long length = response.contentLength();
            if (length != null && (length < 1 || length > MAX_BODY_BYTES)) {
                throw new Rejected(Reason.BODY_SIZE);
            }
            byte[] body = response.body().readNBytes(MAX_BODY_BYTES + 1);
            if (body.length < 1 || body.length > MAX_BODY_BYTES || (length != null && length != body.length)) {
                throw new Rejected(Reason.BODY_SIZE);
            }
            ImageFormat format = ImageFormat.detect(body).orElseThrow(() -> new Rejected(Reason.UNSUPPORTED_FORMAT));
            if (!compatibleContentType(response.contentType(), format)) {
                throw new Rejected(Reason.CONTENT_TYPE_MISMATCH);
            }
            return new ValidatedImage(body, format);
        } catch (Rejected rejection) {
            // 스트림 닫기 예외가 억제 예외로 붙어도 외부 원문을 상위 경계에 전달하지 않는다.
            throw new Rejected(rejection.reason());
        } catch (IOException | RuntimeException exception) {
            throw new Rejected(Reason.EXCHANGE_FAILED);
        }
    }

    private static boolean compatibleContentType(String declared, ImageFormat detected) {
        return declared == null || declared.isBlank() || BINARY_CONTENT_TYPE.equalsIgnoreCase(declared.strip())
            || ImageFormat.ofContentType(declared).filter(format -> format == detected).isPresent();
    }

    /** 지정한 호스트의 전체 A/AAAA 결과를 한 번에 반환하는 계약. */
    interface Resolver {
        List<InetAddress> resolve(String host) throws IOException;
    }

    /**
     * 지정한 주소와 443 포트로 직접 접속하고, 승인 호스트로 TLS 인증서·SNI와 Host를 처리하는 단일 HTTPS GET 계약.
     * requestTarget의 경로와 쿼리를 재해석 없이 전송하며, 주소 재해석, 리다이렉트, 프록시,
     * 자격 증명 전달 및 응답 자동 디코딩을 하지 않는다. 연결·읽기 시간 제한을 적용하고
     * 잘못된 응답 프레이밍을 거절하며, 응답 본문을 닫을 때 연결 자원도 해제한다.
     */
    interface Exchange {
        RawResponse get(PinnedRequest request) throws IOException;
    }

    static final class PinnedRequest {

        private final String host;
        private final InetAddress address;
        private final String requestTarget;

        private PinnedRequest(String host, InetAddress address, String requestTarget) {
            this.host = host;
            this.address = address;
            this.requestTarget = requestTarget;
        }

        String host() {
            return host;
        }

        InetAddress address() {
            return address;
        }

        String requestTarget() {
            return requestTarget;
        }

        @Override
        public String toString() {
            return "PinnedRequest[redacted]";
        }
    }

    record RawResponse(int status, Long contentLength, String contentType, InputStream body) implements AutoCloseable {

        RawResponse {
            Objects.requireNonNull(body);
        }

        @Override
        public void close() throws IOException {
            body.close();
        }

        @Override
        public String toString() {
            return "RawResponse[status=" + status + "]";
        }
    }

    static final class ValidatedImage {

        private final byte[] body;
        private final ImageFormat format;

        private ValidatedImage(byte[] body, ImageFormat format) {
            this.body = body;
            this.format = format;
        }

        byte[] body() {
            return body.clone();
        }

        ImageFormat format() {
            return format;
        }
    }

    enum Reason {
        SOURCE_NOT_APPROVED, INVALID_SOURCE_URL, HOST_NOT_ALLOWED, RESOLUTION_FAILED, DESTINATION_NOT_ALLOWED,
        REDIRECT, RESPONSE_UNAVAILABLE, RESPONSE_STATUS, BODY_SIZE, UNSUPPORTED_FORMAT, CONTENT_TYPE_MISMATCH, EXCHANGE_FAILED
    }

    static final class Rejected extends RuntimeException {

        private final Reason reason;

        private Rejected(Reason reason) {
            super(reason.name());
            this.reason = reason;
        }

        Reason reason() {
            return reason;
        }
    }
}
