package com.commercefoundry.domainlayer.reorderexplanation.application.service.processor;

import com.commercefoundry.ai.masking.PiiMasker;
import com.commercefoundry.domainlayer.reorderexplanation.application.command.PrepareReorderExplanationInputCommand;
import com.commercefoundry.domainlayer.reorderexplanation.application.command.PrepareReorderExplanationInputCommand.Facts;
import com.commercefoundry.domainlayer.reorderexplanation.application.exception.ReorderExplanationInputConflictException;
import com.commercefoundry.domainlayer.reorderexplanation.application.port.out.ReorderExplanationInputPort;
import com.commercefoundry.domainlayer.reorderexplanation.domain.model.ReorderExplanationInput;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
@RequiredArgsConstructor
public class ReorderExplanationInputProcessor {

    private static final int PRODUCT_NAME_MAX_LENGTH = 255;
    private static final Pattern CONTROLS = Pattern.compile("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]");
    private static final PiiMasker MASKER = new PiiMasker(Map.of());
    // Facts 선언 순서와 불확실성 코드의 정렬이 입력 해시의 바이트 순서를 고정한다.
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final ReorderExplanationInputPort inputPort;
    private final Clock clock;

    public Optional<ReorderExplanationInput> replay(PrepareReorderExplanationInputCommand command) {
        return inputPort.find(command.key()).map(input -> {
            if (input.requestedByMemberId() != command.requestedByMemberId()) {
                throw new ReorderExplanationInputConflictException();
            }
            return input;
        });
    }

    public ReorderExplanationInput capture(PrepareReorderExplanationInputCommand command) {
        Facts facts = command.facts();
        var uncertainties = facts.uncertainties().stream().distinct().sorted(Comparator.comparing(Enum::name)).toList();
        var sanitized = new Facts(maskProductName(facts.productName()), facts.salesWindowDays(), facts.effectiveDays(),
            facts.netSoldQuantity(), facts.recentSoldQuantity(), facts.previousSoldQuantity(), facts.availableQuantity(),
            facts.leadTimeDays(), facts.incomingQuantity(), uncertainties);
        String json = JSON.writeValueAsString(sanitized);
        return new ReorderExplanationInput(command.key(), command.requestedByMemberId(), json, sha256(json),
            clock.instant().truncatedTo(ChronoUnit.MICROS));
    }

    public void insert(ReorderExplanationInput input) {
        inputPort.insert(input);
    }

    private static String maskProductName(String productName) {
        if (productName == null || productName.length() > PRODUCT_NAME_MAX_LENGTH) {
            throw new IllegalArgumentException("설명 입력의 상품명이 올바르지 않습니다.");
        }
        String clean = CONTROLS.matcher(productName).replaceAll("");
        String masked = MASKER.mask(clean, List.of()).strip();
        if (masked.isBlank() || masked.length() > PRODUCT_NAME_MAX_LENGTH) {
            throw new IllegalArgumentException("설명 입력의 상품명이 올바르지 않습니다.");
        }
        return masked;
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256을 사용할 수 없습니다.", exception);
        }
    }
}
