package com.commercefoundry.domainlayer.storetheme.application.command;

import java.util.Map;

public final class StoreThemeCommands {
    private StoreThemeCommands() {
    }

    public record Draft(Long expectedVersion, String colorPreset, Map<String, String> colors, Map<String, String> fontPresets) {
    }
}
