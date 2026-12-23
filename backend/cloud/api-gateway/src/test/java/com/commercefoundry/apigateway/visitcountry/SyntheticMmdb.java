package com.commercefoundry.apigateway.visitcountry;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 시험용 MMDB 파일을 실행 중에 만든다 (#226). GeoIP 데이터 · 외부 시험 파일은 라이선스와 공개 저장소 규칙 때문에 커밋하지 않는다.
 * MaxMind DB 형식 2.0 중 시험에 필요한 만큼(24비트 레코드, 문자열 · 맵 · 부호 없는 정수)만 쓴다.
 * 주소는 문서용 대역이나, 적재 표본에 들게 할 때는 특정 주소를 가리키지 않는 {@code /1} · {@code /3} 대역만 넣는다.
 */
final class SyntheticMmdb {

    private static final byte[] METADATA_MARKER = {(byte) 0xAB, (byte) 0xCD, (byte) 0xEF, 'M', 'a', 'x', 'M', 'i', 'n', 'd', '.', 'c', 'o', 'm'};
    private static final int DATA_SEPARATOR = 16;
    private static final int RECORD_BITS = 24;
    private static final int TYPE_STRING = 2;
    private static final int TYPE_UINT16 = 5;
    private static final int TYPE_UINT32 = 6;
    private static final int TYPE_MAP = 7;
    private static final int TYPE_UINT64 = 9;

    private final int ipVersion;
    private final Instant buildTime;
    private final List<Node> nodes = new ArrayList<>(List.of(new Node()));
    private final ByteArrayOutputStream data = new ByteArrayOutputStream();

    private SyntheticMmdb(int ipVersion, Instant buildTime) {
        this.ipVersion = ipVersion;
        this.buildTime = buildTime;
    }

    /** IPv4 · IPv6 를 함께 담는 파일(IPv4 는 {@code ::/96} 아래). */
    static SyntheticMmdb dualStack(Instant buildTime) {
        return new SyntheticMmdb(6, buildTime);
    }

    static SyntheticMmdb ipv4Only(Instant buildTime) {
        return new SyntheticMmdb(4, buildTime);
    }

    /** 레코드 없이 모든 노드의 두 자식이 같은 다음 노드를 가리키는 트리. 노드는 {@code depth} 개지만 뿌리에서 내려가는 길은 2의 {@code depth} 제곱 가지다. */
    static SyntheticMmdb ladder(int depth, Instant buildTime) {
        SyntheticMmdb database = dualStack(buildTime);
        for (int index = 1; index < depth; index++) {
            Node next = new Node();
            next.index = index;
            Arrays.fill(database.nodes.getLast().child, next);
            database.nodes.add(next);
        }
        return database;
    }

    /** {@code {"country": {"iso_code": code}}} 레코드. */
    SyntheticMmdb country(String cidr, String code) {
        return record(cidr, Map.of("country", Map.of("iso_code", code)));
    }

    SyntheticMmdb record(String cidr, Map<String, ?> value) {
        String[] parts = cidr.split("/");
        byte[] address = addressBytes(parts[0]);
        int prefix = Integer.parseInt(parts[1]);
        if (ipVersion == 6 && address.length == 4) {
            byte[] embedded = new byte[16];
            System.arraycopy(address, 0, embedded, 12, 4);
            address = embedded;
            prefix += 96;
        }
        int offset = data.size();
        encode(data, value);
        Node node = nodes.getFirst();
        for (int bit = 0; bit < prefix - 1; bit++) {
            int side = bitAt(address, bit);
            if (node.child[side] == null) {
                node.child[side] = new Node();
                node.child[side].index = nodes.size();
                nodes.add(node.child[side]);
            }
            node = node.child[side];
        }
        node.dataOffset[bitAt(address, prefix - 1)] = offset;
        return this;
    }

    byte[] bytes() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (Node node : nodes) {
            for (int side = 0; side < 2; side++) {
                int value = node.child[side] != null ? node.child[side].index
                    : node.dataOffset[side] != null ? nodes.size() + DATA_SEPARATOR + node.dataOffset[side] : nodes.size();
                out.write(value >>> 16);
                out.write(value >>> 8);
                out.write(value);
            }
        }
        out.writeBytes(new byte[DATA_SEPARATOR]);
        out.writeBytes(data.toByteArray());
        out.writeBytes(METADATA_MARKER);
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("binary_format_major_version", new Unsigned(TYPE_UINT16, 2));
        metadata.put("binary_format_minor_version", new Unsigned(TYPE_UINT16, 0));
        metadata.put("build_epoch", new Unsigned(TYPE_UINT64, buildTime.getEpochSecond()));
        metadata.put("database_type", "Synthetic-Country");
        metadata.put("description", Map.of("en", "synthetic"));
        metadata.put("ip_version", new Unsigned(TYPE_UINT16, ipVersion));
        metadata.put("languages", List.of());
        metadata.put("node_count", new Unsigned(TYPE_UINT32, nodes.size()));
        metadata.put("record_size", new Unsigned(TYPE_UINT16, RECORD_BITS));
        encode(out, metadata);
        return out.toByteArray();
    }

    void writeTo(Path file) throws IOException {
        Files.write(file, bytes());
    }

    /** 배포에서 권하는 교체 방법 — 같은 디렉터리에 새 파일을 다 쓴 뒤 이름을 바꾼다. */
    void replace(Path file) throws IOException {
        replace(file, bytes());
    }

    static void replace(Path file, byte[] bytes) throws IOException {
        Path next = file.resolveSibling(file.getFileName() + ".next");
        Files.write(next, bytes);
        Files.move(next, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    private static void encode(ByteArrayOutputStream out, Object value) {
        switch (value) {
            case String text -> {
                byte[] utf8 = text.getBytes(StandardCharsets.UTF_8);
                control(out, TYPE_STRING, utf8.length);
                out.writeBytes(utf8);
            }
            case Unsigned number -> {
                byte[] bytes = number.value() == 0 ? new byte[0] : BigInteger.valueOf(number.value()).toByteArray();
                int sign = bytes.length > 0 && bytes[0] == 0 ? 1 : 0;
                control(out, number.type(), bytes.length - sign);
                out.write(bytes, sign, bytes.length - sign);
            }
            case Map<?, ?> map -> {
                control(out, TYPE_MAP, map.size());
                map.forEach((key, entry) -> {
                    encode(out, key);
                    encode(out, entry);
                });
            }
            case List<?> list -> {
                control(out, 11, list.size());
                list.forEach(entry -> encode(out, entry));
            }
            default -> throw new IllegalArgumentException("지원하지 않는 형식: " + value.getClass());
        }
    }

    /** 형식 번호가 7 을 넘으면 둘째 바이트에 적는다. 길이는 28 이하만 쓴다. */
    private static void control(ByteArrayOutputStream out, int type, int size) {
        if (size > 28) {
            throw new IllegalArgumentException("시험용 값이 너무 길다: " + size);
        }
        if (type <= TYPE_MAP) {
            out.write(type << 5 | size);
        } else {
            out.write(size);
            out.write(type - TYPE_MAP);
        }
    }

    private static int bitAt(byte[] address, int bit) {
        return address[bit / Byte.SIZE] >> (Byte.SIZE - 1 - bit % Byte.SIZE) & 1;
    }

    private static byte[] addressBytes(String literal) {
        try {
            return InetAddress.getByName(literal).getAddress();
        } catch (IOException e) {
            throw new IllegalArgumentException(literal, e);
        }
    }

    private static final class Node {
        private final Node[] child = new Node[2];
        private final Integer[] dataOffset = new Integer[2];
        private int index;
    }

    private record Unsigned(int type, long value) {
    }
}
