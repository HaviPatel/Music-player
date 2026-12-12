package com.havi.musiclink.core.model

// Pure Kotlin (no android.* imports): shared with the protocol package and its JVM tests.

/** Artwork encodings an ESP32 can ask for (INFO.artFormat, see docs/PROTOCOL.md §4). */
enum class ArtFormat(val wire: Int) {
    NONE(0),
    JPEG(1),
    RGB565(2);

    companion object {
        fun fromWire(value: Int): ArtFormat = entries.firstOrNull { it.wire == value } ?: NONE
    }
}

/** Parsed INFO characteristic — what the connected ESP32 wants from us. */
data class DeviceInfo(
    val protocolVersion: Int,
    val artFormat: ArtFormat,
    val artWidth: Int,
    val artHeight: Int,
    val maxArtBytes: Int,
    val hasDisplay: Boolean,
    val hasControls: Boolean,
    /** 1–100, or 0 when the phone should decide. */
    val jpegQuality: Int,
    val firmwareName: String,
    /** INFO features bit2: understands SET_DISPLAY / sends DISPLAY_STATE (PROTOCOL.md §9.2). */
    val supportsDisplaySettings: Boolean = false,
    /** INFO features bit3 + maxLyricsBytes > 0: accepts lyrics (§9.3). */
    val supportsLyrics: Boolean = false,
    /** INFO trailing field: budget for all lyric line texts together, in bytes. */
    val maxLyricsBytes: Int = 0,
    /** INFO features bit4 (v1.2 §10): can hand over to its Wi-Fi updater (UPDATE_MODE). */
    val supportsUpdateMode: Boolean = false,
    /** INFO trailing field (v1.2 §10.1): the exact program build, e.g. "nowplaying-c3@1.2.0+3f2a1b0"; "" = unknown. */
    val buildId: String = "",
    /** INFO features bit5 (v1.3 §11): keeps shows (SHOW_*) and plays the screensaver. */
    val supportsShows: Boolean = false,
    /** INFO features bit6 (v1.4 §12): has the Eyes screen (mode 2) and wants each song's TEMPO. */
    val supportsEyes: Boolean = false,
    /** INFO features bit7 (v1.5 §13): wants COVER_COLORS and LYRICS_MOODS. */
    val supportsColors: Boolean = false,
    /** INFO features2 bit0 (v1.6 §14): POWER_OFF switches it off (it comes back on with its own button). */
    val supportsPowerOff: Boolean = false,
    /** INFO features2 bit1 (v1.6 §14): takes LINE_ART_* (the phone draws the full-screen lyric lines). */
    val supportsDrawnLyrics: Boolean = false,
    /** INFO features2 bit2 (v1.9 §17): picture mode (mode 3), SET_PICTURE, the picture in SHOWS. */
    val supportsPictures: Boolean = false,
    /** INFO features2 bit3 (v1.9 §17): offers only Album (mode 0) and Picture (mode 3). */
    val twoModes: Boolean = false,
    /** INFO features2 bit4 (v1.10 §18): moves parts of the cover (COVER_MOTION). */
    val supportsCoverMotion: Boolean = false,
    /** INFO trailing field (v1.6): bytes of each of the device's three line pictures. */
    val lineArtBytes: Int = 0,
    /** INFO trailing fields (v1.6): the screen at rotation 0 (rotations 1 and 3 swap them). */
    val screenWidth: Int = 0,
    val screenHeight: Int = 0,
) {
    /** The device takes drawn lyrics and said how big its slots and screen are. */
    val canDrawLyrics: Boolean
        get() = supportsDrawnLyrics && supportsLyrics && lineArtBytes > 0 && screenWidth > 0 && screenHeight > 0

    /** Picture mode needs the show storage too (the picture lives there). */
    val canShowPictures: Boolean get() = supportsPictures && supportsShows

    /** The display modes this device offers, in the order the app shows them. */
    val displayModes: List<DisplayMode>
        get() = when {
            twoModes -> listOfNotNull(DisplayMode.NOW_PLAYING, DisplayMode.PICTURE.takeIf { canShowPictures })
            else -> listOfNotNull(
                DisplayMode.NOW_PLAYING,
                DisplayMode.LYRICS,
                DisplayMode.EYES.takeIf { supportsEyes },
                DisplayMode.PICTURE.takeIf { canShowPictures },
            )
        }

    val wantsArtwork: Boolean
        get() = artFormat != ArtFormat.NONE && artWidth > 0 && artHeight > 0 && maxArtBytes > 0
}

/** What the ESP32 screen shows (PROTOCOL.md §9.2 `mode`). */
enum class DisplayMode(val wire: Int) {
    NOW_PLAYING(0),
    LYRICS(1),

    /** v1.4 §12: eyes that live with the music (only on devices with [DeviceInfo.supportsEyes]). */
    EYES(2),

    /** v1.9 §17: a picture or GIF from the phone, or song art (only with [DeviceInfo.supportsPictures]). */
    PICTURE(3);

    companion object {
        fun fromWire(value: Int): DisplayMode = entries.firstOrNull { it.wire == value } ?: NOW_PLAYING
    }
}

/**
 * The ESP32 screen's settings (PROTOCOL.md §9.2). The device stores them and is the source of
 * truth; the app edits them via SET_DISPLAY and mirrors DISPLAY_STATE.
 */
data class DisplaySettings(
    /** Backlight 0..255. */
    val brightness: Int = 170,
    /** 0.5..2.0, 1 = unchanged. */
    val contrast: Float = 1.10f,
    /** 0..0.3. */
    val blackLevel: Float = 0.03f,
    /** 0.5..2.0, >1 darker midtones. */
    val gamma: Float = 1.05f,
    /** 0..2.0, 0 = black and white. */
    val saturation: Float = 1.10f,
    /** 0 portrait, 1 landscape, 2 portrait flipped, 3 landscape flipped. */
    val rotation: Int = 0,
    val mode: DisplayMode = DisplayMode.NOW_PLAYING,
    /** Landscape now-playing shows lyrics beside the cover. */
    val landscapeLyrics: Boolean = true,
    val showProgress: Boolean = false,
)
