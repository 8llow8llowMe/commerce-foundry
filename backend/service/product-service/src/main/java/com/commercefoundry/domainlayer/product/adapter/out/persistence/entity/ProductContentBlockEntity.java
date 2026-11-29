package com.commercefoundry.domainlayer.product.adapter.out.persistence.entity;

import com.commercefoundry.domainlayer.product.domain.model.ProductContentBlockType;
import com.commercefoundry.persistence.entity.BaseEntity;
import jakarta.persistence.CheckConstraint;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.springframework.data.domain.Persistable;

/**
 * 상품 상세 콘텐츠 블록 (#810). 교체는 상품의 행을 한 문장으로 지운 뒤 새로 넣는다(같은 트랜잭션, 아이디 재발급) — 고치는 UPDATE 가 없다.
 *
 * <ul>
 *   <li>{@code uk_product_content_block_product_id_display_order} — 상품 안의 노출 순서가 겹치지 않는다. 상품의 블록 조회는 이 키의 선두 칸을 탄다.</li>
 *   <li>{@code ck_product_content_block_fit_fields} — 착용 정보 칸은 FIT 에만 있고, FIT 이면 모델 키 · 착용 사이즈가 반드시 있다(도메인 규칙과 같다).</li>
 * </ul>
 * 본문은 정제한 HTML 이라 {@code text} 다. 요청 상한(5,000자)은 정제 전 길이라 저장 칸에는 길이 check 를 두지 않는다 — 정제가 문자를 이스케이프하면 길어질 수 있다.
 */
@Entity
@Table(
    name = "product_content_block",
    comment = "상품 상세 콘텐츠 블록 (제작 공정 · 소재 · 착용 정보)",
    uniqueConstraints = @UniqueConstraint(name = "uk_product_content_block_product_id_display_order", columnNames = {"product_id", "display_order"}),
    check = {
        @CheckConstraint(name = "ck_product_content_block_display_order_positive", constraint = "display_order >= 1"),
        @CheckConstraint(
            name = "ck_product_content_block_fit_fields",
            constraint = "(block_type = 'FIT' and fit_model_height_cm is not null and fit_worn_size is not null)"
                + " or (block_type <> 'FIT' and fit_model_height_cm is null and fit_worn_size is null and fit_note is null and fit_note_en is null)"
        ),
        @CheckConstraint(
            name = "ck_product_content_block_fit_model_height_range",
            constraint = "fit_model_height_cm is null or fit_model_height_cm between 100 and 250"
        )
    }
)
@Getter
@Builder
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public class ProductContentBlockEntity extends BaseEntity implements Persistable<Long> {

    @Id
    @Column(name = "id", comment = "콘텐츠 블록 아이디 (Snowflake). 교체마다 새로 발급한다")
    private Long id;

    @Column(name = "product_id", nullable = false, comment = "상품 아이디 (FK: product.id)")
    private Long productId;

    @Enumerated(EnumType.STRING)
    @Column(name = "block_type", nullable = false, length = 20, comment = "블록 유형 (CRAFT 제작 공정 / MATERIAL 소재 / FIT 착용 정보)")
    private ProductContentBlockType blockType;

    @Column(name = "display_order", nullable = false, comment = "상품 안의 노출 순서 (1 부터, 오름차순)")
    private int displayOrder;

    @Column(name = "title", nullable = false, length = 60, comment = "제목")
    private String title;

    @Column(name = "title_en", length = 60, comment = "영문 제목. 없으면 고객 영문 요청에 기본 제목 사용")
    private String titleEn;

    @JdbcTypeCode(SqlTypes.LONG32VARCHAR)
    @Column(name = "body_html", comment = "정제한 본문 HTML")
    private String bodyHtml;

    @JdbcTypeCode(SqlTypes.LONG32VARCHAR)
    @Column(name = "body_html_en", comment = "정제한 영문 본문 HTML. 없으면 고객 영문 요청에 기본 본문 사용")
    private String bodyHtmlEn;

    @Column(name = "fit_model_height_cm", comment = "FIT 모델 키 (cm, 100~250). FIT 이 아니면 null")
    private Integer fitModelHeightCm;

    @Column(name = "fit_worn_size", length = 20, comment = "FIT 모델 착용 사이즈 표시 문자열 (옵션 아이디가 아니다). FIT 이 아니면 null")
    private String fitWornSize;

    @Column(name = "fit_note", length = 200, comment = "FIT 착용 메모")
    private String fitNote;

    @Column(name = "fit_note_en", length = 200, comment = "FIT 영문 착용 메모. 없으면 고객 영문 요청에 기본 메모 사용")
    private String fitNoteEn;

    /** 생성 시각은 최초 INSERT 때 감사 리스너가 채운다 — 비어 있으면 아직 저장하지 않은 행이다(새 행은 persist). */
    @Override
    public boolean isNew() {
        return getCreatedAt() == null;
    }
}
