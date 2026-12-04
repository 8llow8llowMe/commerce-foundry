package com.commercefoundry.domainlayer.storetheme.domain.model;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

public final class StoreThemeTokens {
    private static final String COLOR_PREFIX = "--cf-color-";
    private static final String FONT_PREFIX = "--cf-font-";
    private static final Pattern HEX = Pattern.compile("#[0-9a-fA-F]{6}");
    private static final Set<String> COLOR_KEYS = Set.of(
        "--cf-color-bg", "--cf-color-fg", "--cf-color-muted", "--cf-color-muted-fg", "--cf-color-border",
        "--cf-color-primary", "--cf-color-primary-fg", "--cf-color-danger", "--cf-color-accent", "--cf-color-accent-fg"
    );
    private static final List<ContrastPair> CONTRAST_PAIRS = List.of(
        new ContrastPair("fg", "bg"), new ContrastPair("muted-fg", "bg"),
        new ContrastPair("fg", "muted"), new ContrastPair("muted-fg", "muted"),
        new ContrastPair("primary-fg", "primary"), new ContrastPair("accent-fg", "accent"),
        new ContrastPair("fg", "accent"), new ContrastPair("danger", "bg"),
        new ContrastPair("primary", "bg"), new ContrastPair("primary", "muted"), new ContrastPair("danger", "muted")
    );
    private static final Map<String, Map<String, String>> PALETTES = Map.of(
        "neutral", palette("#ffffff", "#1b1b1b", "#f0f0f0", "#505050", "#767676", "#252525", "#ffffff", "#a02020", "#e3e3e3", "#1b1b1b"),
        "navy", palette("#f8fafc", "#182438", "#eaf0f6", "#405168", "#65778e", "#173859", "#ffffff", "#9c2339", "#dce9ff", "#182438")
    );
    private static final Map<String, Map<String, String>> FONTS = Map.of(
        FONT_PREFIX + "sans", Map.of("system-sans", "system-ui, sans-serif", "arial", "Arial, sans-serif"),
        FONT_PREFIX + "display", Map.of("georgia", "Georgia, serif", "system-sans", "system-ui, sans-serif"),
        FONT_PREFIX + "serif", Map.of("system-serif", "serif", "georgia", "Georgia, serif")
    );

    private StoreThemeTokens() {
    }

    public static Map<String, Map<String, String>> palettes() {
        return PALETTES;
    }

    public static Map<String, Map<String, String>> fonts() {
        return FONTS;
    }

    public static Map<String, String> resolve(String colorPreset, Map<String, String> colors, Map<String, String> fontPresets) {
        if ((colorPreset == null) == (colors == null)) {
            throw new RuleViolation(Reason.COLORS, null);
        }

        Map<String, String> palette = colorPreset == null ? colors : PALETTES.get(colorPreset);
        if (palette == null || !palette.keySet().equals(COLOR_KEYS)) {
            throw new RuleViolation(Reason.COLORS, null);
        }
        Map<String, String> tokens = new LinkedHashMap<>();
        palette.forEach((key, value) -> {
            if (value == null || !HEX.matcher(value).matches()) {
                throw new RuleViolation(Reason.COLORS, key);
            }
            tokens.put(key, value.toLowerCase(Locale.ROOT));
        });
        for (ContrastPair pair : CONTRAST_PAIRS) {
            if (pair.ratio(tokens) < 4.5) {
                throw new RuleViolation(Reason.CONTRAST, COLOR_PREFIX + pair.foreground() + " / " + COLOR_PREFIX + pair.background());
            }
        }
        if (fontPresets != null) {
            fontPresets.forEach((key, preset) -> tokens.put(key, resolveFont(key, preset)));
        }
        return Map.copyOf(tokens);
    }

    private static String resolveFont(String key, String preset) {
        var choices = FONTS.get(key);
        if (choices == null || preset == null || !choices.containsKey(preset)) {
            throw new RuleViolation(Reason.FONTS, null);
        }
        return choices.get(preset);
    }

    private static Map<String, String> palette(String bg, String fg, String muted, String mutedFg, String border,
                                               String primary, String primaryFg, String danger, String accent, String accentFg) {
        return Map.of(
            COLOR_PREFIX + "bg", bg, COLOR_PREFIX + "fg", fg, COLOR_PREFIX + "muted", muted,
            COLOR_PREFIX + "muted-fg", mutedFg, COLOR_PREFIX + "border", border, COLOR_PREFIX + "primary", primary,
            COLOR_PREFIX + "primary-fg", primaryFg, COLOR_PREFIX + "danger", danger, COLOR_PREFIX + "accent", accent,
            COLOR_PREFIX + "accent-fg", accentFg
        );
    }

    private static double luminance(String hex) {
        int rgb = Integer.parseInt(hex.substring(1), 16);
        return 0.2126 * linear(rgb >> 16) + 0.7152 * linear((rgb >> 8) & 255) + 0.0722 * linear(rgb & 255);
    }

    private static double linear(int channel) {
        double srgb = channel / 255.0;
        return srgb <= 0.04045 ? srgb / 12.92 : Math.pow((srgb + 0.055) / 1.055, 2.4);
    }

    private record ContrastPair(String foreground, String background) {
        double ratio(Map<String, String> tokens) {
            double first = luminance(tokens.get(COLOR_PREFIX + foreground));
            double second = luminance(tokens.get(COLOR_PREFIX + background));
            return (Math.max(first, second) + 0.05) / (Math.min(first, second) + 0.05);
        }
    }

    public enum Reason { COLORS, CONTRAST, FONTS }

    public static final class RuleViolation extends RuntimeException {
        private final Reason reason;

        private RuleViolation(Reason reason, String tokens) {
            super(tokens);
            this.reason = reason;
        }

        public Reason reason() {
            return reason;
        }
    }
}
