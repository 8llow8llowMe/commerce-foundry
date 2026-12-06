package com.commercefoundry.support;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 테스트 전용 TCP 중계. 서명에 포함되는 HTTP Host, 경로, 쿼리와 본문을 그대로 전달한다. */
public final class LoopbackTcpRelay implements AutoCloseable {

    private static final String LOOPBACK = "127.0.0.1";
    private static final int CONNECT_TIMEOUT_MILLIS = 5_000;

    private final InetSocketAddress upstream;
    private final ServerSocket listener;
    private final ExecutorService tasks = Executors.newVirtualThreadPerTaskExecutor();
    private final Set<Socket> sockets = new HashSet<>();

    public LoopbackTcpRelay(String upstreamHost, int upstreamPort) throws IOException {
        upstream = new InetSocketAddress(upstreamHost, upstreamPort);
        listener = new ServerSocket(0, 0, InetAddress.getByName(LOOPBACK));
        tasks.execute(this::acceptConnections);
    }

    public String endpoint() {
        return "http://" + LOOPBACK + ":" + listener.getLocalPort();
    }

    private void acceptConnections() {
        try {
            while (!listener.isClosed()) {
                Socket client = listener.accept();
                synchronized (sockets) {
                    if (listener.isClosed()) {
                        client.close();
                        return;
                    }
                    Socket target = new Socket();
                    sockets.add(client);
                    sockets.add(target);
                    tasks.execute(() -> forward(client, target));
                }
            }
        } catch (IOException failure) {
            if (!listener.isClosed()) {
                throw new UncheckedIOException("테스트 TCP 중계가 연결을 받지 못했습니다.", failure);
            }
        }
    }

    private void forward(Socket client, Socket target) {
        try (client; target) {
            target.connect(upstream, CONNECT_TIMEOUT_MILLIS);
            Thread responses = Thread.startVirtualThread(() -> transfer(target, client));
            transfer(client, target);
            responses.join();
        } catch (IOException failure) {
            if (!listener.isClosed()) {
                throw new UncheckedIOException("테스트 TCP 중계가 MinIO에 연결하지 못했습니다.", failure);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } finally {
            synchronized (sockets) {
                sockets.remove(client);
                sockets.remove(target);
            }
        }
    }

    private static void transfer(Socket source, Socket destination) {
        try {
            source.getInputStream().transferTo(destination.getOutputStream());
            destination.shutdownOutput();
        } catch (IOException disconnected) {
            // 한 방향이 끊기면 반대편에서 읽기를 기다리는 작업도 끝낸다.
            closeSocket(source);
            closeSocket(destination);
        }
    }

    private static void closeSocket(Socket socket) {
        try {
            socket.close();
        } catch (IOException ignored) {
            // 나머지 연결의 종료는 계속 시도한다.
        }
    }

    @Override
    public void close() throws IOException {
        try {
            listener.close();
        } finally {
            synchronized (sockets) {
                sockets.forEach(LoopbackTcpRelay::closeSocket);
            }
            tasks.close();
        }
    }
}
