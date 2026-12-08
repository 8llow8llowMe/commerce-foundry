package com.commercefoundry.domainlayer.product.application.service.processor;

import com.commercefoundry.domainlayer.product.adapter.out.storage.ProductDetailImageStorageAdapter;
import com.commercefoundry.domainlayer.product.application.port.out.ProductDetailImageDraftPort;
import com.commercefoundry.global.media.MediaUrlPolicy;
import com.commercefoundry.storage.client.ObjectStorageClient;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabase;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;

/** Product의 패키지 내부 처리기를 합성 초안·승인 스냅숏에 연결한다. */
public final class ManagedRewriteDraftFixture implements ProductDetailImageDraftPort, AutoCloseable {

    private final EmbeddedDatabase db = new EmbeddedDatabaseBuilder().generateUniqueName(true).setType(EmbeddedDatabaseType.H2).build();
    private final JdbcTemplate jdbc = new JdbcTemplate(db);
    private final UUID id = UUID.randomUUID();
    private final Map<String, String> approvedKeys;
    private final ProductDetailImageDraftRewriteProcessor processor;
    private int saveAttempts;

    public ManagedRewriteDraftFixture(Snapshot initial, ObjectStorageClient client, String mediaBase) {
        approvedKeys = initial.approvedKeys();
        processor = new ProductDetailImageDraftRewriteProcessor(this, new ProductDetailImageStorageAdapter(client),
            new ProductDetailImageReferenceRewriter(MediaUrlPolicy.of(mediaBase)));
        jdbc.execute("create table draft (id uuid primary key, revision bigint not null, html varchar, html_en varchar)");
        jdbc.update("insert into draft values (?, ?, ?, ?)", id, initial.checkpoint(), initial.description().html(), initial.description().htmlEn());
    }

    public Rewrite rewrite(long checkpoint) {
        var outcome = processor.rewrite(id, checkpoint);
        return new Rewrite(outcome.checkpoint(), outcome.replacedReferences(), outcome.unresolvedReferences());
    }

    public Snapshot snapshot() {
        return find(id).orElseThrow();
    }

    public int saveAttempts() {
        return saveAttempts;
    }

    @Override
    public Optional<Snapshot> find(UUID draftId) {
        return jdbc.query("select revision, html, html_en from draft where id = ?",
            (row, index) -> new Snapshot(row.getLong("revision"), new Description(row.getString("html"), row.getString("html_en")), approvedKeys),
            draftId).stream().findFirst();
    }

    @Override
    public boolean saveIfCurrent(UUID draftId, Snapshot expected, Description updated, long nextCheckpoint) {
        saveAttempts++;
        return approvedKeys.equals(expected.approvedKeys()) && jdbc.update("""
            update draft set html = ?, html_en = ?, revision = ?
            where id = ? and revision = ? and html is not distinct from ? and html_en is not distinct from ?
            """, updated.html(), updated.htmlEn(), nextCheckpoint, draftId, expected.checkpoint(),
            expected.description().html(), expected.description().htmlEn()) == 1;
    }

    @Override
    public void close() {
        db.shutdown();
    }

    public record Rewrite(long checkpoint, int replaced, int unresolved) {
    }
}
