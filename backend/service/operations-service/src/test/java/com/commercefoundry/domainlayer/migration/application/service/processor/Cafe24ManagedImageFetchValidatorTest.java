package com.commercefoundry.domainlayer.migration.application.service.processor;

import static com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ManagedImageFetchValidator.MAX_BODY_BYTES;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ManagedImageFetchValidator.Exchange;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ManagedImageFetchValidator.PinnedRequest;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ManagedImageFetchValidator.RawResponse;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ManagedImageFetchValidator.Reason;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ManagedImageFetchValidator.Rejected;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ManagedImageFetchValidator.Resolver;
import com.commercefoundry.storage.image.ImageFormat;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

class Cafe24ManagedImageFetchValidatorTest {

    private static final String HOST = "catalog-images.test";
    private static final String SOURCE = "https://CATALOG-IMAGES.test:443/size%20table?version=fixture";
    private static final byte[] JPEG = HexFormat.of().parseHex("ffd8ff01");
    private static final byte[] PNG = HexFormat.of().parseHex("89504e470d0a1a0a01");
    private static final byte[] WEBP = HexFormat.of().parseHex("524946460400000057454250");

    private final Resolver resolver = mock(Resolver.class);
    private final Exchange exchange = mock(Exchange.class);
    private final InetAddress approvedAddress = address("97582c0b");
    private final Cafe24ManagedImageFetchValidator validator = forSource(SOURCE);

    @BeforeEach
    void resolveTheApprovedHostToASyntheticAddress() throws Exception {
        when(resolver.resolve(HOST)).thenReturn(List.of(approvedAddress));
    }

    @Test
    void sendsOnlyTheApprovedHostValidatedAddressAndRawRequestTarget() throws Exception {
        var body = body(200, (long) PNG.length, "image/png", PNG);
        when(resolver.resolve(HOST)).thenReturn(List.of(approvedAddress, address("26001234000000000000000000000021")));

        var image = validator.fetch(SOURCE);

        var target = ArgumentCaptor.forClass(PinnedRequest.class);
        verify(resolver).resolve(HOST);
        verify(exchange).get(target.capture());
        verifyNoMoreInteractions(resolver, exchange);
        assertThat(target.getValue().host()).isEqualTo(HOST);
        assertThat(target.getValue().address()).isSameAs(approvedAddress);
        assertThat(target.getValue().requestTarget()).isEqualTo("/size%20table?version=fixture");
        assertThat(target.getValue().toString()).doesNotContain("fixture");
        assertThat(image.format()).isEqualTo(ImageFormat.PNG);
        assertThat(image.body()).containsExactly(PNG);
        image.body()[0] = 0;
        assertThat(image.body()).containsExactly(PNG);
        assertThat(body.closed).isTrue();
    }

    @Test
    void approvingAHostDoesNotApproveEverySourceOnIt() {
        rejected(() -> validator.fetch("https://catalog-images.test/other"), Reason.SOURCE_NOT_APPROVED);

        verifyNoInteractions(resolver, exchange);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "http://catalog-images.test/chart",
        "https://catalog-images.test:444/chart",
        "https://operator@catalog-images.test/chart",
        "https://catalog-images.test/chart#fragment",
        "https://catalog-images.test/chart with spaces",
        "https://192.0.2.11/chart"
    })
    void rejectsAnIneligibleUrlEvenIfTheSourceWasApproved(String source) {
        rejected(() -> forSource(source).fetch(source), Reason.INVALID_SOURCE_URL);

        verifyNoInteractions(resolver, exchange);
    }

    @ParameterizedTest
    @ValueSource(strings = {"other-images.test", "sub.catalog-images.test"})
    void rejectsAnApprovedSourceOnAHostOutsideTheExactAllowlist(String host) {
        String source = "https://" + host + "/chart";
        rejected(() -> forSource(source).fetch(source), Reason.HOST_NOT_ALLOWED);

        verifyNoInteractions(resolver, exchange);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "00000000", "7f000001", "0a000001", "ac100001", "c0a80001", "a9fea9fe", "646464c8",
        "c000020b", "c6120001", "e0000001", "ffffffff",
        "00000000000000000000000000000001", "fe800000000000000000000000000001",
        "fd000000000000000000000000000001", "20010db8000000000000000000000001"
    })
    void rejectsTheEntireResolutionIfAnyDestinationIsNonPublic(String blockedAddress) throws Exception {
        when(resolver.resolve(HOST)).thenReturn(List.of(approvedAddress, address(blockedAddress)));

        rejected(() -> validator.fetch(SOURCE), Reason.DESTINATION_NOT_ALLOWED);

        verify(resolver).resolve(HOST);
        verifyNoMoreInteractions(resolver);
        verifyNoInteractions(exchange);
    }

    @Test
    void rejectsAnEmptyResolutionWithoutAnExchange() throws Exception {
        when(resolver.resolve(HOST)).thenReturn(List.of());

        rejected(() -> validator.fetch(SOURCE), Reason.DESTINATION_NOT_ALLOWED);

        verifyNoInteractions(exchange);
    }

    @Test
    void resolutionFailureHasNoSourceDiagnosticOrFallback() throws Exception {
        when(resolver.resolve(HOST)).thenThrow(new IOException("synthetic resolver detail"));

        rejected(() -> validator.fetch(SOURCE), Reason.RESOLUTION_FAILED);

        verify(resolver).resolve(HOST);
        verifyNoMoreInteractions(resolver);
        verifyNoInteractions(exchange);
    }

    @ParameterizedTest
    @ValueSource(ints = {301, 302, 307, 308})
    void rejectsRedirectWithoutReadingOrExchangingAgain(int status) throws Exception {
        var body = body(status, null, "image/png", PNG);

        rejected(() -> validator.fetch(SOURCE), Reason.REDIRECT);

        verify(resolver).resolve(HOST);
        verify(exchange).get(any());
        verifyNoMoreInteractions(resolver, exchange);
        assertThat(body.available()).isEqualTo(PNG.length);
        assertThat(body.closed).isTrue();
    }

    @ParameterizedTest
    @ValueSource(ints = {204, 206, 404, 429, 500, 503})
    void rejectsNonCompleteResponsesWithoutReadingTheBody(int status) throws Exception {
        var body = body(status, null, "image/png", PNG);

        rejected(() -> validator.fetch(SOURCE), status == 429 || status >= 500 ? Reason.RESPONSE_UNAVAILABLE : Reason.RESPONSE_STATUS);

        assertThat(body.available()).isEqualTo(PNG.length);
        assertThat(body.closed).isTrue();
    }

    @Test
    void rejectsDeclaredOversizeBeforeReadingAndClosesTheBody() throws Exception {
        var body = body(200, (long) MAX_BODY_BYTES + 1, "image/png", PNG);

        rejected(() -> validator.fetch(SOURCE), Reason.BODY_SIZE);

        assertThat(body.available()).isEqualTo(PNG.length);
        assertThat(body.closed).isTrue();
    }

    @Test
    void allowsTheExactBodyLimitEvenWithoutADeclaredLength() throws Exception {
        var body = body(200, null, "image/png", Arrays.copyOf(PNG, MAX_BODY_BYTES));

        assertThat(validator.fetch(SOURCE).body()).hasSize(MAX_BODY_BYTES);
        assertThat(body.closed).isTrue();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void capsReadsWithAnAbsentOrUnderstatedLength(boolean declared) throws Exception {
        var body = body(200, declared ? 8L : null, "image/png", Arrays.copyOf(PNG, MAX_BODY_BYTES + 6));

        rejected(() -> validator.fetch(SOURCE), Reason.BODY_SIZE);

        assertThat(body.available()).isEqualTo(5);
        assertThat(body.closed).isTrue();
    }

    @Test
    void rejectsATruncatedBodyEvenIfItsPrefixIsRecognized() throws Exception {
        var body = body(200, (long) PNG.length + 1, "image/png", PNG);

        rejected(() -> validator.fetch(SOURCE), Reason.BODY_SIZE);

        assertThat(body.closed).isTrue();
    }

    @ParameterizedTest
    @MethodSource("approvedImages")
    void detectsOnlyTheSupportedFormatsFromBytes(byte[] bytes, ImageFormat format, String contentType) throws Exception {
        var body = body(200, null, contentType, bytes);

        assertThat(validator.fetch(SOURCE).format()).isEqualTo(format);
        assertThat(body.closed).isTrue();
    }

    private static Stream<Arguments> approvedImages() {
        return Stream.of(
            Arguments.of(JPEG, ImageFormat.JPEG, "application/octet-stream"),
            Arguments.of(PNG, ImageFormat.PNG, "image/png"),
            Arguments.of(WEBP, ImageFormat.WEBP, null)
        );
    }

    @Test
    void rejectsAFalseImageDeclarationAndClosesTheBody() throws Exception {
        var body = body(200, null, "image/png", HexFormat.of().parseHex("474946383961"));

        rejected(() -> validator.fetch(SOURCE), Reason.UNSUPPORTED_FORMAT);

        assertThat(body.closed).isTrue();
    }

    @Test
    void rejectsRecognizedBytesWhenTheDeclaredImageFormatDiffers() throws Exception {
        var body = body(200, null, "image/png", JPEG);

        rejected(() -> validator.fetch(SOURCE), Reason.CONTENT_TYPE_MISMATCH);

        assertThat(body.closed).isTrue();
    }

    @Test
    void hidesTheUpstreamFailureAndDoesNotRetry() throws Exception {
        when(exchange.get(any())).thenThrow(new IOException("synthetic upstream detail"));

        rejected(() -> validator.fetch(SOURCE), Reason.EXCHANGE_FAILED);

        verify(resolver).resolve(HOST);
        verify(exchange).get(any());
        verifyNoMoreInteractions(resolver, exchange);
    }

    @Test
    void closesTheBodyWhenReadingFailsAndHidesTheUpstreamError() throws Exception {
        var body = mock(InputStream.class);
        when(body.readNBytes(MAX_BODY_BYTES + 1)).thenThrow(new IOException("synthetic read detail"));
        when(exchange.get(any())).thenReturn(new RawResponse(200, null, "image/png", body));

        rejected(() -> validator.fetch(SOURCE), Reason.EXCHANGE_FAILED);

        verify(body).close();
    }

    @Test
    void redirectReasonSurvivesAndHidesTheCloseFailure() throws Exception {
        var body = mock(InputStream.class);
        doThrow(new IOException("synthetic close detail")).when(body).close();
        when(exchange.get(any())).thenReturn(new RawResponse(302, null, "image/png", body));

        rejected(() -> validator.fetch(SOURCE), Reason.REDIRECT);

        verify(body).close();
        verifyNoMoreInteractions(body);
    }

    private Cafe24ManagedImageFetchValidator forSource(String source) {
        return new Cafe24ManagedImageFetchValidator(Set.of(HOST), Set.of(source), resolver, exchange);
    }

    private TrackedBody body(int status, Long length, String contentType, byte[] bytes) throws Exception {
        var body = new TrackedBody(bytes);
        when(exchange.get(any())).thenReturn(new RawResponse(status, length, contentType, body));
        return body;
    }

    private static InetAddress address(String hex) {
        try {
            return InetAddress.getByAddress(HexFormat.of().parseHex(hex));
        } catch (IOException reason) {
            throw new AssertionError(reason);
        }
    }

    private static void rejected(Runnable action, Reason reason) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(Rejected.class, failure -> {
            assertThat(failure.reason()).isEqualTo(reason);
            assertThat(failure.getMessage()).isEqualTo(reason.name());
            assertThat(failure.getCause()).isNull();
            assertThat(failure.getSuppressed()).isEmpty();
        });
    }

    private static final class TrackedBody extends ByteArrayInputStream {

        private boolean closed;

        private TrackedBody(byte[] bytes) {
            super(bytes);
        }

        @Override
        public void close() {
            closed = true;
        }
    }
}
