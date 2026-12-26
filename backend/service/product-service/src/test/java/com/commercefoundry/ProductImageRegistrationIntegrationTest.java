package com.commercefoundry;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.commercefoundry.domainlayer.category.adapter.out.persistence.entity.CategoryEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.ProductImageEntity;
import com.commercefoundry.domainlayer.product.application.command.ProductCreateCommand;
import com.commercefoundry.domainlayer.product.application.port.in.ProductAdminUseCase;
import com.commercefoundry.domainlayer.product.application.port.out.ProductImageStoragePort;
import com.commercefoundry.domainlayer.product.application.port.out.ProductImageRepositoryPort;
import com.commercefoundry.domainlayer.product.domain.model.*;
import com.commercefoundry.shared.commerce.*;
import jakarta.persistence.EntityManager;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 실제 DB 커밋/롤백과 프록시 경계. 저장소 I/O 는 DB 트랜잭션을 잡지 않는다. */
@SpringBootTest
@ActiveProfiles("test")
class ProductImageRegistrationIntegrationTest {
    @Autowired ProductAdminUseCase useCase;
    @Autowired EntityManager em;
    @Autowired PlatformTransactionManager transactions;
    @MockitoBean ProductImageStoragePort storage;
    @MockitoSpyBean ProductImageRepositoryPort images;

    /** 값이 있으면 다음 JDBC commit 을 실제로 끝낸 뒤 이 SQLState 로 실패시킨다 — 커밋은 됐고 응답만 잃은 상태다. */
    static final AtomicReference<String> LOSE_NEXT_COMMIT_RESPONSE = new AtomicReference<>();

    @TestConfiguration
    static class LostCommitResponse {
        @Bean
        static BeanPostProcessor lostCommitResponseDataSource() {
            return new BeanPostProcessor() {
                @Override
                public Object postProcessAfterInitialization(Object bean, String name) {
                    return bean instanceof DataSource source ? new DelegatingDataSource(source) {
                        @Override
                        public Connection getConnection() throws SQLException {
                            return losingCommitResponse(super.getConnection());
                        }
                    } : bean;
                }
            };
        }

        private static Connection losingCommitResponse(Connection target) {
            return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[] {Connection.class}, (proxy, method, args) -> {
                try {
                    Object result = method.invoke(target, args);
                    String sqlState = method.getName().equals("commit") ? LOSE_NEXT_COMMIT_RESPONSE.getAndSet(null) : null;
                    if (sqlState != null) {
                        throw new SQLException("commit response lost", sqlState);
                    }
                    return result;
                } catch (InvocationTargetException exception) {
                    throw exception.getTargetException();
                }
            });
        }
    }

    @AfterEach
    void clearLostCommitResponse() {
        LOSE_NEXT_COMMIT_RESPONSE.set(null);
    }

    private ProductCreateCommand command(long category) {
        return ProductCreateCommand.builder().name("이미지 등록 검증").categoryId(category).categoryIds(List.of())
            .saleStatus(SaleStatus.ON_SALE).salePrice(Money.of(1000, CurrencyCode.KRW)).optionGroups(List.of())
            .skus(List.of(new ProductCreateCommand.Sku(List.of(), Money.of(0, CurrencyCode.KRW), SaleStatus.ON_SALE, null, null,
                new ProductCreateCommand.InitialStock(true, 3))))
            .createdByMemberId(99).images(List.of(new ProductCreateCommand.Image(
                ProductImageUploadKey.issue(99, ProductImageFormat.PNG).value(), ImageType.THUMBNAIL, "대표"))).build();
    }

    private void uploaded() {
        when(storage.attach(any(), anyString())).thenAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return "https://media.example.com/" + call.getArgument(1);
        });
    }

    @Test
    void commitsImageAndInitialStockTogetherAndKeepsImageAfterResponse() {
        long category = 9100101;
        var tx = new TransactionTemplate(transactions);
        tx.executeWithoutResult(status -> em.persist(CategoryEntity.builder().id(category).name("첨부 검증").build()));
        uploaded();
        var response = useCase.create(command(category));
        long productId = Long.parseLong(response.product().productId());
        tx.executeWithoutResult(status -> {
            var result = em.createQuery("select i from ProductImageEntity i where i.productId = :id", ProductImageEntity.class)
                .setParameter("id", productId).getSingleResult();
            assertThat(result.getStorageKey()).startsWith("products/" + productId + "/");
            assertThat(result.getWidth()).isNull();
            assertThat(response.product().images()).hasSize(1);
            assertThat(em.createQuery("select count(s) from StockEntity s where s.availableQuantity = 3", Long.class).getSingleResult()).isPositive();
        });
        verify(storage, never()).delete(anyString());
    }

    /**
     * 커밋은 끝났는데 응답만 잃으면(연결 끊김 08006, 시간 초과 57014) 등록된 상품의 이미지를 지우지 않는다 (#1921).
     * "다시 시도"인 PRODUCT_045 로도 답하지 않는다 — 운영자가 같은 상품을 두 번 등록하게 된다.
     */
    @ParameterizedTest
    @ValueSource(strings = {"08006", "57014"})
    void lostCommitResponseKeepsRegisteredImageAndIsNotReportedAsRetryable(String sqlState) {
        long category = 9100103 + Long.parseLong(sqlState);
        var tx = new TransactionTemplate(transactions);
        tx.executeWithoutResult(status -> em.persist(CategoryEntity.builder().id(category).name("응답 유실 검증").build()));
        uploaded();
        doAnswer(call -> {
            Object inserted = call.callRealMethod();
            LOSE_NEXT_COMMIT_RESPONSE.set(sqlState);
            return inserted;
        }).when(images).insertAll(anyList());

        assertThatThrownBy(() -> useCase.create(command(category))).isInstanceOf(DataAccessException.class);

        assertThat(LOSE_NEXT_COMMIT_RESPONSE).hasNullValue();
        var keys = tx.execute(status -> em.createQuery("select i.storageKey from ProductImageEntity i where i.productId in "
            + "(select p.id from ProductEntity p where p.categoryId = :category)", String.class).setParameter("category", category).getResultList());
        assertThat(keys).hasSize(1);
        verify(storage, never()).delete(anyString());
    }

    @Test
    void rollsBackProductAndChildrenBeforeDeletingOnlyCopiedTarget() {
        long category = 9100102;
        var tx = new TransactionTemplate(transactions);
        tx.executeWithoutResult(status -> em.persist(CategoryEntity.builder().id(category).name("롤백 검증").build()));
        uploaded();
        var failure = new IllegalStateException("image persistence failed");
        doAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            assertThat(TransactionSynchronizationManager.hasResource(em.getEntityManagerFactory())).isFalse();
            return null;
        }).when(storage).delete(anyString());
        doThrow(failure).when(images).insertAll(anyList());
        long before = tx.execute(status -> em.createQuery("select count(p) from ProductEntity p", Long.class).getSingleResult());
        assertThatThrownBy(() -> useCase.create(command(category))).isSameAs(failure);
        verify(storage).delete(startsWith("products/"));
        long after = tx.execute(status -> em.createQuery("select count(p) from ProductEntity p", Long.class).getSingleResult());
        assertThat(after).isEqualTo(before);
    }
}
