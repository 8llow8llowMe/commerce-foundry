package com.commercefoundry.domainlayer.product.application.service.processor;

import com.commercefoundry.domainlayer.product.application.port.out.ProductDetailImageDraftPort;
import com.commercefoundry.domainlayer.product.application.port.out.ProductDetailImageDraftPort.Description;
import com.commercefoundry.domainlayer.product.application.port.out.ProductDetailImageDraftPort.Snapshot;
import com.commercefoundry.domainlayer.product.application.port.out.ProductDetailImageStoragePort;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductDetailImageReferenceRewriter.ApprovedImage;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductDetailImageReferenceRewriter.Result;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

/** 관리 이미지 확인을 끝낸 뒤 한 번의 조건부 저장으로 초안과 체크포인트를 확정한다. */
final class ProductDetailImageDraftRewriteProcessor {

    private final ProductDetailImageDraftPort drafts;
    private final ProductDetailImageStoragePort storage;
    private final ProductDetailImageReferenceRewriter rewriter;

    ProductDetailImageDraftRewriteProcessor(ProductDetailImageDraftPort drafts, ProductDetailImageStoragePort storage,
        ProductDetailImageReferenceRewriter rewriter) {
        this.drafts = drafts;
        this.storage = storage;
        this.rewriter = rewriter;
    }

    Outcome rewrite(UUID draftId, long expectedCheckpoint) {
        Snapshot current = load(draftId);
        if (current.checkpoint() != expectedCheckpoint) {
            throw new Rejected(Reason.CHECKPOINT_CHANGED);
        }
        Map<String, ApprovedImage> confirmed = new HashMap<>();
        Function<String, ApprovedImage> approvedImageFor = source -> {
            String key = current.approvedKeys().get(source);
            return key == null ? null : confirmed.computeIfAbsent(key, this::confirm);
        };
        Result ko = rewrite(current.description().html(), approvedImageFor);
        Result en = rewrite(current.description().htmlEn(), approvedImageFor);
        int replaced = ko.replacedReferences() + en.replacedReferences();
        int unresolved = ko.unresolvedReferences() + en.unresolvedReferences();
        if (replaced == 0) {
            return new Outcome(expectedCheckpoint, 0, unresolved);
        }
        long nextCheckpoint = Math.incrementExact(expectedCheckpoint);
        if (!save(draftId, current, new Description(ko.html(), en.html()), nextCheckpoint)) {
            throw new Rejected(Reason.CHECKPOINT_CHANGED);
        }
        return new Outcome(nextCheckpoint, replaced, unresolved);
    }

    private Snapshot load(UUID draftId) {
        Optional<Snapshot> current;
        try {
            current = drafts.find(draftId);
        } catch (RuntimeException failure) {
            throw new Rejected(Reason.DRAFT_LOOKUP_FAILED);
        }
        return current.orElseThrow(() -> new Rejected(Reason.DRAFT_NOT_FOUND));
    }

    private ApprovedImage confirm(String key) {
        Optional<String> url;
        try {
            url = storage.confirm(key);
        } catch (RuntimeException failure) {
            throw new Rejected(Reason.IMAGE_UNCONFIRMED);
        }
        return url.map(publicUrl -> new ApprovedImage(key, publicUrl)).orElseThrow(() -> new Rejected(Reason.IMAGE_UNCONFIRMED));
    }

    private Result rewrite(String html, Function<String, ApprovedImage> approvedImageFor) {
        try {
            return rewriter.rewriteUsing(html, approvedImageFor);
        } catch (IllegalArgumentException failure) {
            throw new Rejected(Reason.REWRITE_REJECTED);
        }
    }

    private boolean save(UUID draftId, Snapshot current, Description updated, long nextCheckpoint) {
        try {
            return drafts.saveIfCurrent(draftId, current, updated, nextCheckpoint);
        } catch (RuntimeException failure) {
            throw new Rejected(Reason.SAVE_FAILED);
        }
    }

    record Outcome(long checkpoint, int replacedReferences, int unresolvedReferences) {
    }

    enum Reason {
        DRAFT_NOT_FOUND, DRAFT_LOOKUP_FAILED, CHECKPOINT_CHANGED, IMAGE_UNCONFIRMED, REWRITE_REJECTED, SAVE_FAILED
    }

    static final class Rejected extends RuntimeException {

        private final Reason reason;

        private Rejected(Reason reason) {
            super(reason.name());
            this.reason = reason;
        }

        Reason reason() {
            return reason;
        }
    }
}
