package com.artemis.vcam.model

enum class CameraLensFilter(val label: String) {
    ALL("All cameras"),
    BACK("Back only"),
    FRONT("Front only");

    companion object {
        fun fromName(name: String?): CameraLensFilter =
            entries.firstOrNull { it.name == name } ?: ALL
    }
}
