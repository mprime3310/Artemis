package com.artemis.vcam.shim.model

enum class AspectRatioPreset(
    val label: String,
    val ratio: Float?
) {
    ORIGINAL("Original", null),
    CAMERA_FRAME("Camera frame", null),
    RATIO_1_1("1:1", 1f),
    RATIO_4_3("4:3", 4f / 3f),
    RATIO_3_4("3:4", 3f / 4f),
    RATIO_16_9("16:9", 16f / 9f),
    RATIO_9_16("9:16", 9f / 16f);

    companion object {
        fun fromName(name: String?): AspectRatioPreset =
            entries.firstOrNull { it.name == name } ?: CAMERA_FRAME
    }
}
