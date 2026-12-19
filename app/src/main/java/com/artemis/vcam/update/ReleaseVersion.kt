package com.artemis.vcam.update

/** Compare stable GitHub tags numerically; ignore drafts' nonstandard tags and prereleases. */
internal object ReleaseVersion {
    private val stable = Regex("v?([0-9]+)\\.([0-9]+)\\.([0-9]+)")

    fun parse(value: String): List<Int>? {
        val parts = stable.matchEntire(value)?.groupValues?.drop(1) ?: return null
        return parts.map { it.toIntOrNull() ?: return null }
    }

    fun isNewer(tag: String, installed: String): Boolean? {
        val candidate = parse(tag) ?: return null
        val current = parse(installed) ?: return null
        for (i in current.indices) {
            if (candidate[i] != current[i]) return candidate[i] > current[i]
        }
        return false
    }
}
