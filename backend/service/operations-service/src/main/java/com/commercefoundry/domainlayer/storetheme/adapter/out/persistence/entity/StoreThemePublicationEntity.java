package com.commercefoundry.domainlayer.storetheme.adapter.out.persistence.entity;

import com.commercefoundry.domainlayer.storetheme.domain.model.StoreTheme.Publication;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Map;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Immutable
@Table(name = "store_theme_publication", comment = "불변 스토어 테마 게시 이력")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class StoreThemePublicationEntity {
    @Id
    @Column(comment = "스토어 테마 게시 번호")
    private Long revision;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, comment = "게시 당시 검증된 CSS 토큰")
    private Map<String, String> tokens;

    @Column(nullable = false, comment = "게시한 운영자 아이디 (외부 FK: auth-service member.id)")
    private Long publishedBy;

    @Column(nullable = false, comment = "게시 시각")
    private Instant publishedAt;

    public static StoreThemePublicationEntity create(Publication publication) {
        var entity = new StoreThemePublicationEntity();
        entity.revision = publication.revision();
        entity.tokens = publication.tokens();
        entity.publishedBy = publication.publishedBy();
        entity.publishedAt = publication.publishedAt();
        return entity;
    }

    public Publication toDomain() {
        return new Publication(revision, tokens, publishedBy, publishedAt);
    }
}
