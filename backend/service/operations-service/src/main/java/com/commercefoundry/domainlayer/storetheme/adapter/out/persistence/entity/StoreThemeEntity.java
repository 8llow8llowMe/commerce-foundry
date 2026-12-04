package com.commercefoundry.domainlayer.storetheme.adapter.out.persistence.entity;

import com.commercefoundry.domainlayer.storetheme.domain.model.StoreTheme;
import jakarta.persistence.CheckConstraint;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.util.Map;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "store_theme", comment = "스토어 테마 단일 초안",
    check = @CheckConstraint(name = "ck_store_theme_singleton", constraint = "id = 1"))
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class StoreThemeEntity {
    public static final long SINGLETON_ID = 1L;

    @Id
    @Column(comment = "배포당 고정 아이디 (1)")
    private Long id;

    @Version
    @Column(nullable = false, comment = "낙관적 편집 버전")
    private Long version;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, comment = "검증된 초안 CSS 토큰")
    private Map<String, String> draftTokens;

    @Column(comment = "최신 게시 번호 (FK: store_theme_publication.revision, 미게시 null)")
    private Long publishedRevision;

    public static StoreThemeEntity create(StoreTheme theme) {
        var entity = new StoreThemeEntity();
        entity.id = SINGLETON_ID;
        entity.apply(theme);
        return entity;
    }

    public void apply(StoreTheme theme) {
        draftTokens = theme.draft();
        publishedRevision = theme.publishedRevision();
    }

    public StoreTheme toDomain() {
        return new StoreTheme(version, draftTokens, publishedRevision);
    }
}
