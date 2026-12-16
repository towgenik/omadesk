package dev.omadesk.touchpad

/**
 * Pure policy for startup orientation and the initial deck modes in portrait/landscape.
 * Kept free of Android types so it is covered by JVM unit tests.
 */
internal object TouchpadDefaults {
    enum class LaunchOrientation { AUTO, LANDSCAPE, PORTRAIT }

    fun launchOrientation(pref: Int): LaunchOrientation = when (pref) {
        1 -> LaunchOrientation.LANDSCAPE
        2 -> LaunchOrientation.PORTRAIT
        else -> LaunchOrientation.AUTO
    }

    /** Portrait has no landscape keyboard and Game rotates to landscape, so both fall back to Pad. */
    fun normalizePortraitIndex(index: Int): Int {
        val mode = DeckMode.entries.getOrNull(index) ?: return DeckMode.PAD.ordinal
        return when (mode) {
            DeckMode.KB, DeckMode.GAME -> DeckMode.PAD.ordinal
            else -> mode.ordinal
        }
    }

    fun defaultMode(isLandscape: Boolean, landscapeIndex: Int, portraitIndex: Int): DeckMode =
        if (isLandscape) {
            DeckMode.entries.getOrNull(landscapeIndex) ?: DeckMode.KB
        } else {
            DeckMode.entries.getOrNull(normalizePortraitIndex(portraitIndex)) ?: DeckMode.PAD
        }
}
