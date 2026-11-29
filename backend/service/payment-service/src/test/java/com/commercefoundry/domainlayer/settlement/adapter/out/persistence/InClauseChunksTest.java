package com.commercefoundry.domainlayer.settlement.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** IN 절 조각 경계(500) — 조각마다 한 문장, 키를 빠뜨리거나 겹치지 않는다. */
class InClauseChunksTest {

    @Test
    @DisplayName("500 개는 한 문장, 501 개는 500 + 1, 1001 개는 500 + 500 + 1 — 순서를 지키고 빠뜨리지 않는다")
    void splitsAtChunkBoundary() {
        assertThat(chunkSizes(InClauseChunks.SIZE)).containsExactly(500);
        assertThat(chunkSizes(InClauseChunks.SIZE + 1)).containsExactly(500, 1);
        assertThat(chunkSizes(InClauseChunks.SIZE * 2 + 1)).containsExactly(500, 500, 1);

        List<Integer> keys = IntStream.range(0, InClauseChunks.SIZE * 2 + 1).boxed().toList();
        assertThat(InClauseChunks.query(keys, chunk -> chunk)).containsExactlyElementsOf(keys);
    }

    @Test
    @DisplayName("쓰기는 조각마다 영향 행 수를 더한다")
    void executeSumsAffectedRows() {
        List<Integer> keys = IntStream.range(0, InClauseChunks.SIZE + 7).boxed().toList();

        assertThat(InClauseChunks.execute(keys, List::size)).isEqualTo(InClauseChunks.SIZE + 7);
    }

    @Test
    @DisplayName("빈 목록이면 한 문장도 보내지 않는다")
    void emptyKeysSendNothing() {
        List<List<String>> calls = new ArrayList<>();

        assertThat(InClauseChunks.query(List.<String>of(), chunk -> {
            calls.add(chunk);
            return List.of();
        })).isEmpty();
        assertThat(InClauseChunks.execute(List.<String>of(), chunk -> {
            calls.add(chunk);
            return 1;
        })).isZero();
        assertThat(calls).isEmpty();
    }

    private static List<Integer> chunkSizes(int keyCount) {
        List<Integer> sizes = new ArrayList<>();
        InClauseChunks.query(IntStream.range(0, keyCount).boxed().toList(), chunk -> {
            sizes.add(chunk.size());
            return List.of();
        });
        return sizes;
    }
}
