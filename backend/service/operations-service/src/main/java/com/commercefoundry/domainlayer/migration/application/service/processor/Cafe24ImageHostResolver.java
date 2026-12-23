package com.commercefoundry.domainlayer.migration.application.service.processor;

import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ManagedImageFetchValidator.Resolver;
import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 시스템 해석기의 전체 A/AAAA 결과를 제한 시간 안에 받는다. 주소 허용 여부는 {@link Cafe24ManagedImageFetchValidator} 가 판정한다.
 *
 * <p>JDK 의 이름 해석은 중단할 수 없어 전용 스레드 하나에서 돌리고 기다리는 쪽만 끊는다. 앞선 해석이 멈춰 있으면 뒤의 해석도 제한 시간에 실패한다.
 */
final class Cafe24ImageHostResolver implements Resolver {

    private static final Duration IDLE = Duration.ofSeconds(10);

    private final Duration timeout;
    private final Lookup lookup;
    private final ExecutorService executor;

    Cafe24ImageHostResolver(Duration timeout) {
        this(timeout, InetAddress::getAllByName);
    }

    Cafe24ImageHostResolver(Duration timeout, Lookup lookup) {
        this.timeout = Objects.requireNonNull(timeout);
        this.lookup = Objects.requireNonNull(lookup);
        // 데몬 스레드이고 쉬면 사라진다. 멈춘 해석이 종료를 막지 않고, 해석할 일이 없으면 스레드도 없다.
        var single = new ThreadPoolExecutor(1, 1, IDLE.toMillis(), TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>(),
            Thread.ofPlatform().name("cafe24-image-dns").daemon().factory());
        single.allowCoreThreadTimeOut(true);
        this.executor = single;
    }

    @Override
    public List<InetAddress> resolve(String host) throws IOException {
        Future<InetAddress[]> pending = executor.submit(() -> lookup.all(host));
        try {
            return List.of(pending.get(timeout.toMillis(), TimeUnit.MILLISECONDS));
        } catch (TimeoutException exception) {
            throw new IOException("이미지 호스트를 제한 시간 안에 해석하지 못했습니다.");
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IOException("이미지 호스트 해석이 중단됐습니다.");
        } catch (ExecutionException exception) {
            throw new IOException("이미지 호스트를 해석하지 못했습니다.");
        } finally {
            // 끝난 해석에는 영향이 없다. 기다리기를 그만둔 해석이 아직 시작 전이면 건너뛰게 한다.
            pending.cancel(true);
        }
    }

    @FunctionalInterface
    interface Lookup {

        InetAddress[] all(String host) throws UnknownHostException;
    }
}
