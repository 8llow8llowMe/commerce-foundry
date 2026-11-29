package com.commercefoundry.domainlayer.settlement.adapter.out.persistence;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.function.Function;
import java.util.function.ToIntFunction;

/**
 * 키 목록을 {@value #SIZE} 개씩 나눠 IN 절 한 문장씩 보낸다 — 하루 거래가 늘어도 바인드 파라미터 상한(PostgreSQL 32767)을 넘지 않게. 조각마다 한 번이라 건별 조회(N+1)가 아니다.
 * 빈 목록이면 한 문장도 보내지 않는다. 정산 어댑터 전용이다 — 공용 유틸로 올리려면 persistence-core 를 바꿔야 해서 이 패키지에 둔다.
 */
final class InClauseChunks {

    static final int SIZE = 500;

    private InClauseChunks() {
    }

    /** 조각마다 조회하고 결과를 이어 붙인다. 조각 순서는 {@code keys} 의 순회 순서다. */
    static <K, V> List<V> query(Collection<K> keys, Function<List<K>, List<V>> query) {
        List<K> list = List.copyOf(keys);
        List<V> result = new ArrayList<>();
        for (int from = 0; from < list.size(); from += SIZE) {
            result.addAll(query.apply(list.subList(from, Math.min(list.size(), from + SIZE))));
        }
        return result;
    }

    /** 조각마다 쓰기(bulk DELETE · UPDATE) 한 문장을 보내고 영향 행 수를 더한다. */
    static <K> int execute(Collection<K> keys, ToIntFunction<List<K>> statement) {
        List<K> list = List.copyOf(keys);
        int affected = 0;
        for (int from = 0; from < list.size(); from += SIZE) {
            affected += statement.applyAsInt(list.subList(from, Math.min(list.size(), from + SIZE)));
        }
        return affected;
    }
}
