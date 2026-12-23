package com.commercefoundry.domainlayer.migration.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(20)
class Cafe24ImageHostResolverTest {

    private static final String HOST = "images.example.com";

    @Test
    void returnsEveryAddressInOrder() throws IOException {
        var first = InetAddress.getByAddress(new byte[]{(byte) 151, 88, 44, 11});
        var second = InetAddress.getByAddress(new byte[]{(byte) 151, 88, 44, 12});
        var resolver = new Cafe24ImageHostResolver(Duration.ofSeconds(5), host -> new InetAddress[]{first, second});

        assertThat(resolver.resolve(HOST)).containsExactly(first, second);
    }

    @Test
    void stopsWaitingForAStuckLookupAndRecovers() throws Exception {
        var release = new CountDownLatch(1);
        var address = InetAddress.getByAddress(new byte[]{(byte) 151, 88, 44, 11});
        var resolver = new Cafe24ImageHostResolver(Duration.ofMillis(500), host -> {
            // JDK 해석처럼 중단 신호에 반응하지 않는다.
            while (true) {
                try {
                    release.await();
                    return new InetAddress[]{address};
                } catch (InterruptedException ignored) {
                    // 계속 기다린다.
                }
            }
        });

        long started = System.nanoTime();
        assertThatThrownBy(() -> resolver.resolve(HOST)).isInstanceOf(IOException.class).hasMessageNotContaining(HOST);
        // 앞의 해석이 스레드를 쥐고 있어도 다음 호출은 제한 시간만 기다린다.
        assertThatThrownBy(() -> resolver.resolve(HOST)).isInstanceOf(IOException.class);
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(5));

        release.countDown();
        assertThat(resolver.resolve(HOST)).containsExactly(address);
    }

    @Test
    void hidesTheHostAndCauseOfAFailedLookup() {
        var resolver = new Cafe24ImageHostResolver(Duration.ofSeconds(5), host -> {
            throw new UnknownHostException(host);
        });

        assertThatThrownBy(() -> resolver.resolve(HOST)).isInstanceOf(IOException.class).hasNoCause().hasMessageNotContaining(HOST);
    }
}
