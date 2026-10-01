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
) {
    val wantsArtwork: Boolean
        get() = artFormat != ArtFormat.NONE && artWidth > 0 && artHeight > 0 && maxArtBytes > 0
}
