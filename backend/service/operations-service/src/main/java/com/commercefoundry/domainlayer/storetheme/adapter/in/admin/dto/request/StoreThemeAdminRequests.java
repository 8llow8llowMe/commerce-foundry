package com.commercefoundry.domainlayer.storetheme.adapter.in.admin.dto.request;

import com.commercefoundry.domainlayer.storetheme.application.command.StoreThemeCommands;
import com.commercefoundry.domainlayer.storetheme.application.exception.StoreThemeErrorCode;
import com.commercefoundry.domainlayer.storetheme.application.exception.StoreThemeException;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.Map;
import tools.jackson.databind.JsonNode;

public final class StoreThemeAdminRequests {
    private StoreThemeAdminRequests() {
    }

    public record Draft(
        @Schema(type = "integer", format = "int64", minimum = "0") JsonNode expectedVersion,
        String colorPreset, Map<String, String> colors, Map<String, String> fontPresets
    ) {
        public StoreThemeCommands.Draft toCommand() {
            return new StoreThemeCommands.Draft(readVersion(expectedVersion), colorPreset, colors, fontPresets);
        }
    }

    public record Version(@Schema(type = "integer", format = "int64", minimum = "0") JsonNode expectedVersion) {
        public Long version() {
            return readVersion(expectedVersion);
        }
    }

    private static Long readVersion(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isIntegralNumber() || !node.canConvertToLong() || node.longValue() < 0) {
            throw new StoreThemeException(StoreThemeErrorCode.VERSION_OR_PAGE);
        }
        return node.longValue();
    }
}
