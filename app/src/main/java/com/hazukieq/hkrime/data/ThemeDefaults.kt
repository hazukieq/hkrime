package com.hazukieq.hkrime.data

import com.hazukieq.hkrime.ui.theme.ThemeMetrics

/**
 * System-level defaults for behavior, baseline dimensions (derived from [ThemeMetrics]), and fallback colors.
 */
object ThemeDefaults {

    /**
     * System-level defaults for behavior and baseline dimensions.
     * Geometry & typography dimensions are derived from [ThemeMetrics] as the single source of truth.
     */
    @JvmStatic
    fun systemStyleDefaults(): Map<String, Any> {
        val m = ThemeMetrics()
        return linkedMapOf(
            // Behavior & system
            "locale" to "zh_CN",
            "auto_caps" to false,
            "reset_ascii_mode" to true,
            "proximity_correction" to true,
            "vertical_correction" to -5,
            "background_dim_amount" to 0.5,
            "root_background" to "keyboard_back_color",
            "color_scheme" to "default",
            "horizontal" to true,
            "enter_label_mode" to 0,
            "enter_labels" to linkedMapOf(
                "go" to "前往",
                "done" to "完成",
                "next" to "下个",
                "pre" to "上个",
                "search" to "搜索",
                "send" to "发送",
                "default" to "Enter",
            ),
            // Baseline keyboard dimensions (single source of truth: ThemeMetrics)
            "keyboard_height" to m.heightPortrait,
            "keyboard_height_land" to m.heightLandscape,
            "key_width" to 10.0,
            "key_height" to 48,
            "horizontal_gap" to m.gapX,
            "vertical_gap" to m.gapY,
            "round_corner" to m.cornerRadius,
            "key_text_size" to m.keyTextSize,
            "key_long_text_size" to m.longTextSize,
            "symbol_text_size" to m.symbolTextSize,
            "key_press_offset_x" to 2,
            "key_press_offset_y" to 2,
            // Baseline candidate dimensions (single source of truth: ThemeMetrics)
            "candidate_view_height" to m.candidateHeight,
            "candidate_text_size" to m.candidateTextSize,
            "candidate_padding" to m.candidatePadding,
            "candidate_spacing" to m.candidateSpacing.toDouble(),
            "comment_text_size" to m.commentTextSize,
            "comment_height" to m.commentHeight,
            "comment_on_top" to m.commentOnTop,
            // Default layout ID per standard keyboard type
            "keyboard_defaults" to linkedMapOf(
                KeyboardLayoutResolver.TYPE_12KEY to "hakka_12key",
                KeyboardLayoutResolver.TYPE_QWERTY to "letter",
                KeyboardLayoutResolver.TYPE_9KEY to "pinyin_9key",
                KeyboardLayoutResolver.TYPE_WUBI to "wubi_qwerty",
                KeyboardLayoutResolver.TYPE_STROKE to "stroke_9key",
                KeyboardLayoutResolver.TYPE_BOPOMOFO to "bopomofo_kbd",
            ),
        )
    }

    /**
     * Built-in safety-net color fallback chain used only if `fallback_colors.yaml` is missing.
     */
    @JvmStatic
    fun defaultFallbackColors(): Map<String, String> = linkedMapOf(
        "keyboard_back_color" to "back_color",
        "root_background" to "keyboard_back_color",
        "border_color" to "keyboard_back_color",
        "key_border_color" to "border_color",
        "candidate_separator_color" to "border_color",
        "shadow_color" to "border_color",
        "candidate_background" to "back_color",
        "text_back_color" to "back_color",
        "hilited_back_color" to "back_color",
        "hilited_candidate_back_color" to "back_color",
        "key_back_color" to "back_color",
        "long_text_back_color" to "key_back_color",
        "key_symbol_color" to "key_text_color",
        "off_key_back_color" to "border_color",
        "off_key_text_color" to "key_text_color",
        "on_key_back_color" to "hilited_key_back_color",
        "on_key_text_color" to "hilited_key_text_color",
        "hilited_key_symbol_color" to "hilited_key_text_color",
        "hilited_off_key_back_color" to "hilited_key_back_color",
        "hilited_on_key_back_color" to "hilited_key_back_color",
        "hilited_off_key_text_color" to "hilited_key_text_color",
        "hilited_on_key_text_color" to "hilited_key_text_color",
        "preview_back_color" to "key_back_color",
        "preview_text_color" to "key_text_color",
        "candidate_text_color" to "key_text_color",
        "comment_text_color" to "key_symbol_color",
        "text_color" to "comment_text_color",
        "label_color" to "comment_text_color",
        "hilited_comment_text_color" to "comment_text_color",
        "hilited_candidate_text_color" to "hilited_key_back_color",
        "hilited_text_color" to "hilited_candidate_text_color",
        "hilited_label_color" to "hilited_candidate_text_color",
    )
}
