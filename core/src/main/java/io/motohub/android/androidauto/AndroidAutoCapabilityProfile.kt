// SPDX-License-Identifier: AGPL-3.0-only
// Trimmed port of MOTO-HUB's AndroidAutoCapabilityProfile for the Kove TFT AA MVP:
// one fixed 800x480 landscape head-unit profile, no learned-geometry or screen-margin logic.
package io.motohub.android.androidauto

data class DisplayGeometry(val width: Int, val height: Int) {
    init {
        require(width > 0 && height > 0) { "Display geometry must be positive" }
    }
}

enum class AndroidAutoVideoPreset(
    val source: DisplayGeometry,
    val densityDpi: Int,
    val autoSelectable: Boolean = true
) {
    LANDSCAPE_800X480(DisplayGeometry(800, 480), 160),
    LANDSCAPE_1280X720(DisplayGeometry(1280, 720), 160),
    LANDSCAPE_1920X1080(DisplayGeometry(1920, 1080), 240, autoSelectable = false),
    LANDSCAPE_2560X1440(DisplayGeometry(2560, 1440), 320, autoSelectable = false),
    LANDSCAPE_3840X2160(DisplayGeometry(3840, 2160), 480, autoSelectable = false),
    PORTRAIT_720X1280(DisplayGeometry(720, 1280), 240),
    PORTRAIT_1080X1920(DisplayGeometry(1080, 1920), 240),
    PORTRAIT_1440X2560(DisplayGeometry(1440, 2560), 320, autoSelectable = false),
    PORTRAIT_2160X3840(DisplayGeometry(2160, 3840), 480, autoSelectable = false);

    val isPortrait: Boolean get() = source.height > source.width
}

enum class AndroidAutoCapabilitySource {
    FALLBACK,
    SAVED_TBOX_GEOMETRY,
    USER_OVERRIDE
}

data class AndroidAutoCapabilityProfile(
    val videoPreset: AndroidAutoVideoPreset,
    val source: AndroidAutoCapabilitySource,
    val target: DisplayGeometry?,
    val reason: String,
    val touchEnabled: Boolean = true,
    val densityOverride: Int? = null
) {
    val video: DisplayGeometry get() = videoPreset.source
    val densityDpi: Int get() = densityOverride ?: videoPreset.densityDpi
    val touchSurface: DisplayGeometry get() = video
    val marginWidth: Int get() = 0
    val marginHeight: Int get() = 0
}

object AndroidAutoCapabilityProfiles {
    fun fallback(
        reason: String = "Kove 525X 800x480 head-unit profile.",
        touchEnabled: Boolean = true,
        preset: AndroidAutoVideoPreset = AndroidAutoVideoPreset.LANDSCAPE_800X480,
        densityOverride: Int? = null
    ) = AndroidAutoCapabilityProfile(
        videoPreset = preset,
        source = AndroidAutoCapabilitySource.FALLBACK,
        target = null,
        reason = reason,
        touchEnabled = touchEnabled,
        densityOverride = densityOverride
    )
}
