package com.commercefoundry.domainlayer.category.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.category.application.info.CategoryNodeInfo;
import com.commercefoundry.domainlayer.category.application.info.CategoryTreeInfo;
import com.commercefoundry.domainlayer.category.application.port.out.CategoryRepositoryPort;
import com.commercefoundry.domainlayer.category.domain.model.Category;
import com.commercefoundry.domainlayer.category.domain.model.CategoryNode;
import com.commercefoundry.domainlayer.category.domain.model.CategoryTree;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class CategoryProcessorTest {

    @Mock
    private CategoryRepositoryPort categoryRepositoryPort;

    @Mock
    private SnowflakeIdGenerator snowflakeIdGenerator;

    @InjectMocks
    private CategoryProcessor categoryProcessor;

    @Test
    @DisplayName("보이는 트리를 Info 로 바꾼다 — 숨긴 노드는 하위까지 빠지고 노출 순서 → 아이디 오름차순이다")
    void visibleTree() {
        given(categoryRepositoryPort.findAll()).willReturn(List.of(
            new Category(1, null, "상의", 2, true),
            new Category(2, null, "하의", 1, true),
            new Category(11, 1L, "저고리", 0, true),
            new Category(12, 1L, "숨김", 0, false),
            new Category(121, 12L, "숨김-하위", 0, true)
        ));

        CategoryTreeInfo tree = categoryProcessor.getVisibleTree();

        assertThat(tree.categories()).containsExactly(
            new CategoryNodeInfo(2, "하의", 1, List.of()),
            new CategoryNodeInfo(1, "상의", 2, List.of(new CategoryNodeInfo(11, "저고리", 0, List.of())))
        );
    }

    @Test
    @DisplayName("카테고리가 없으면 빈 트리다")
    void emptyTree() {
        given(categoryRepositoryPort.findAll()).willReturn(List.of());

        assertThat(categoryProcessor.getVisibleTree().categories()).isEmpty();
    }

    //  상의(1) ─ 저고리(11) ─ 숨김(111, 숨김) ─ 숨김-하위(1111)
    private static final List<Category> CHAIN = List.of(
        new Category(1, null, "상의", 0, true),
        new Category(11, 1L, "저고리", 0, true),
        new Category(111, 11L, "숨김", 0, false),
        new Category(1111, 111L, "숨김-하위", 0, true)
    );

    @Test
    @DisplayName("subtreeIdsOf 는 숨김과 무관하게 자기 자신과 모든 하위를 낸다 — 숨긴 하위에만 진열된 상품도 목록에 나온다")
    void subtreeIdsIncludeHidden() {
        given(categoryRepositoryPort.findAll()).willReturn(CHAIN);

        assertThat(categoryProcessor.subtreeIdsOf(11)).containsExactlyInAnyOrder(11L, 111L, 1111L);
    }

    @Test
    @DisplayName("subtreeIdsOf 는 숨긴 카테고리를 직접 줘도 그 하위를 낸다")
    void subtreeIdsOfHiddenCategory() {
        given(categoryRepositoryPort.findAll()).willReturn(CHAIN);

        assertThat(categoryProcessor.subtreeIdsOf(111)).containsExactlyInAnyOrder(111L, 1111L);
    }

    @Test
    @DisplayName("subtreeIdsOf 는 없는 아이디면 빈 집합이다")
    void subtreeIdsOfUnknown() {
        given(categoryRepositoryPort.findAll()).willReturn(CHAIN);

        assertThat(categoryProcessor.subtreeIdsOf(999)).isEmpty();
    }

    @Test
    @DisplayName("visiblePathOf 는 처음 숨긴 카테고리에서 끊는다 — 숨긴 카테고리 아래 하위 이름은 breadcrumb 에 나오지 않는다 (#164)")
    void visiblePathStopsAtHidden() {
        given(categoryRepositoryPort.findAll()).willReturn(CHAIN);

        assertThat(categoryProcessor.visiblePathOf(1111)).extracting(Category::id).containsExactly(1L, 11L);
    }

    @Test
    @DisplayName("visiblePathOf 는 모두 보이면 최상위부터 대상까지 전부다")
    void visiblePathAllVisible() {
        given(categoryRepositoryPort.findAll()).willReturn(CHAIN);

        assertThat(categoryProcessor.visiblePathOf(11)).extracting(Category::id).containsExactly(1L, 11L);
    }

    @Test
    @DisplayName("visiblePathOf 는 없는 아이디(대표 카테고리 데이터 오류)면 빈 목록이다")
    void visiblePathOfUnknown() {
        given(categoryRepositoryPort.findAll()).willReturn(CHAIN);

        assertThat(categoryProcessor.visiblePathOf(999)).isEmpty();
    }

    @Test
    @DisplayName("getAdminTree 는 숨긴 카테고리와 그 하위도 낸다")
    void adminTreeIncludesHidden() {
        given(categoryRepositoryPort.findAll()).willReturn(CHAIN);

        List<CategoryNode> roots = categoryProcessor.getAdminTree();

        assertThat(roots).extracting(node -> node.category().id()).containsExactly(1L);
        CategoryNode hidden = roots.getFirst().children().getFirst().children().getFirst();
        assertThat(hidden.category().id()).isEqualTo(111L);
        assertThat(hidden.children()).extracting(node -> node.category().id()).containsExactly(1111L);
    }

    @Test
    @DisplayName("getTreeForUpdate 는 잠그는 조회로 트리를 만든다 — 잠그지 않는 findAll 을 부르지 않는다")
    void treeForUpdateLocks() {
        given(categoryRepositoryPort.findAllForUpdate()).willReturn(CHAIN);

        CategoryTree tree = categoryProcessor.getTreeForUpdate();

        assertThat(tree.subtreeIds(1)).containsExactlyInAnyOrder(1L, 11L, 111L, 1111L);
        verify(categoryRepositoryPort, never()).findAll();
    }

    @Test
    @DisplayName("create 는 Snowflake 아이디를 발급해 INSERT 하고 만든 카테고리를 돌려준다")
    void create() {
        given(snowflakeIdGenerator.generateId()).willReturn(5001L);

        Category created = categoryProcessor.create(1L, "저고리", 2, false);

        Category expected = new Category(5001L, 1L, "저고리", 2, false);
        assertThat(created).isEqualTo(expected);
        verify(categoryRepositoryPort).insert(expected);
    }

    @Test
    @DisplayName("update 는 받은 값 전체로 기존 카테고리를 바꾼다 (상위 이동 포함)")
    void update() {
        Category updated = categoryProcessor.update(11L, null, "저고리(최상위)", 0, true);

        Category expected = new Category(11L, null, "저고리(최상위)", 0, true);
        assertThat(updated).isEqualTo(expected);
        verify(categoryRepositoryPort).update(expected);
        verifyNoInteractions(snowflakeIdGenerator);
    }

    @Test
    @DisplayName("delete 는 아이디로 지운다")
    void delete() {
        categoryProcessor.delete(11L);

        verify(categoryRepositoryPort).deleteById(11L);
    }

    @Test
    @DisplayName("rootPathsOf 는 빈 목록이면 쿼리 없이 빈 맵이다")
    void rootPathsOfEmpty() {
        assertThat(categoryProcessor.rootPathsOf(List.of())).isEmpty();
        verifyNoInteractions(categoryRepositoryPort);
    }

    @Test
    @DisplayName("rootPathsOf 는 최상위부터 자기까지 경로를 내고, 요청에 조상이 섞여 경로가 최상위에 닿아도 깊이 상한(3)을 넘으면 뺀다")
    void rootPathsOfDropsOverDepthEvenWhenRootReached() {
        //  4층(4) ─ 42 ─ 43 ─ 44 — 44 는 4층째라 쓰기 쪽이 막는 데이터다
        List<Category> rows = List.of(
            new Category(4, null, "4층", 0, true),
            new Category(42, 4L, "4층-2", 0, true),
            new Category(43, 42L, "4층-3", 0, true),
            new Category(44, 43L, "4층-4", 0, true)
        );
        given(categoryRepositoryPort.findAllByIds(Set.of(44L, 4L))).willReturn(List.of(rows.get(3), rows.get(0)));
        given(categoryRepositoryPort.findAllByIds(Set.of(43L))).willReturn(List.of(rows.get(2)));
        given(categoryRepositoryPort.findAllByIds(Set.of(42L))).willReturn(List.of(rows.get(1)));

        Map<Long, List<Category>> paths = categoryProcessor.rootPathsOf(List.of(44L, 4L, 44L));

        assertThat(paths).containsOnlyKeys(4L);
        assertThat(paths.get(4L)).containsExactly(rows.get(0));
    }

    @Test
    @DisplayName("rootPathsOf 는 3단계 경로를 최상위 → 자기 순으로 낸다")
    void rootPathsOfThreeLevels() {
        given(categoryRepositoryPort.findAllByIds(Set.of(111L))).willReturn(List.of(CHAIN.get(2)));
        given(categoryRepositoryPort.findAllByIds(Set.of(11L))).willReturn(List.of(CHAIN.get(1)));
        given(categoryRepositoryPort.findAllByIds(Set.of(1L))).willReturn(List.of(CHAIN.get(0)));

        assertThat(categoryProcessor.rootPathsOf(List.of(111L)).get(111L)).containsExactly(CHAIN.get(0), CHAIN.get(1), CHAIN.get(2));
    }
}
