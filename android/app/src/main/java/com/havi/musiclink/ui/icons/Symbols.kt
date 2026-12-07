package com.havi.musiclink.ui.icons

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/**
 * SF Symbols-style glyphs drawn for Music Link (the real SF Symbols may not be redistributed).
 *
 * Designed on a 24 × 24 grid with rounded joins and caps, filled where the SF original is a
 * `.fill` variant. Tint them with [com.havi.musiclink.ui.components.SymbolIcon]; the colour baked
 * in here is irrelevant.
 *
 * Generated from the vetted path data in the design scratch files; edit the paths, not the
 * builder calls.
 */
object Symbols {

    /** `play.fill` */
    val PlayFill: ImageVector by lazy {
        symbol("play.fill") {
            fill(
                "M6.5,6 Q6.5,3.6 8.55,4.85 L18.15,10.75 Q20.2,12 18.15,13.25 L8.55,19.15 Q6.5,20.4 6.5,18 Z",
            )
        }
    }

    /** `pause.fill` */
    val PauseFill: ImageVector by lazy {
        symbol("pause.fill") {
            fill(
                "M6.9,4 H8.5 A1.4,1.4 0 0 1 9.9,5.4 V18.6 A1.4,1.4 0 0 1 8.5,20 H6.9 A1.4,1.4 0 0 1 5.5,18.6 V5.4 " +
                "A1.4,1.4 0 0 1 6.9,4 Z M15.5,4 H17.1 A1.4,1.4 0 0 1 18.5,5.4 V18.6 A1.4,1.4 0 0 1 17.1,20 H15.5 " +
                "A1.4,1.4 0 0 1 14.1,18.6 V5.4 A1.4,1.4 0 0 1 15.5,4 Z",
            )
        }
    }

    /** `forward.fill` */
    val ForwardFill: ImageVector by lazy {
        symbol("forward.fill") {
            fill(
                "M1.6,7.3 Q1.6,5.6 3.04,6.5 L10.36,11.1 Q11.8,12 10.36,12.9 L3.04,17.5 Q1.6,18.4 1.6,16.7 Z " +
                "M11.6,7.3 Q11.6,5.6 13.06,6.48 L20.74,11.12 Q22.2,12 20.74,12.88 L13.06,17.52 Q11.6,18.4 " +
                "11.6,16.7 Z",
            )
        }
    }

    /** `backward.fill` */
    val BackwardFill: ImageVector by lazy {
        symbol("backward.fill") {
            fill(
                "M22.4,7.3 Q22.4,5.6 20.96,6.5 L13.64,11.1 Q12.2,12 13.64,12.9 L20.96,17.5 Q22.4,18.4 22.4,16.7 Z " +
                "M12.4,7.3 Q12.4,5.6 10.94,6.48 L3.26,11.12 Q1.8,12 3.26,12.88 L10.94,17.52 Q12.4,18.4 12.4,16.7 " +
                "Z",
            )
        }
    }

    /** `playpause.fill` */
    val PlayPauseFill: ImageVector by lazy {
        symbol("playpause.fill") {
            fill(
                "M2.2,7.1 Q2.2,5.5 3.54,6.37 L10.86,11.13 Q12.2,12 10.86,12.87 L3.54,17.63 Q2.2,18.5 2.2,16.9 Z " +
                "M15.2,5.5 H15.9 A1,1 0 0 1 16.9,6.5 V17.5 A1,1 0 0 1 15.9,18.5 H15.2 A1,1 0 0 1 14.2,17.5 V6.5 " +
                "A1,1 0 0 1 15.2,5.5 Z M20.3,5.5 H21 A1,1 0 0 1 22,6.5 V17.5 A1,1 0 0 1 21,18.5 H20.3 A1,1 0 0 1 " +
                "19.3,17.5 V6.5 A1,1 0 0 1 20.3,5.5 Z",
            )
        }
    }

    /** `play.circle.fill` */
    val PlayCircleFill: ImageVector by lazy {
        symbol("play.circle.fill") {
            fill(
                "M1.5,12 A10.5,10.5 0 1 1 22.5,12 A10.5,10.5 0 1 1 1.5,12 Z M9.6,8.7 Q9.6,7.4 10.69,8.11 " +
                "L15.51,11.29 Q16.6,12 15.51,12.71 L10.69,15.89 Q9.6,16.6 9.6,15.3 Z",
                evenOdd = true,
            )
        }
    }

    /** `music.note` */
    val MusicNote: ImageVector by lazy {
        symbol("music.note") {
            fill(
                "M12.22,15.94 L12.33,16.31 L12.38,16.71 L12.37,17.11 L12.29,17.53 L12.15,17.93 L11.95,18.33 " +
                "L11.69,18.72 L11.38,19.08 L11.02,19.41 L10.62,19.71 L10.19,19.97 L9.72,20.18 L9.24,20.35 " +
                "L8.75,20.46 L8.25,20.53 L7.77,20.54 L7.29,20.5 L6.84,20.4 L6.42,20.25 L6.03,20.06 L5.69,19.81 " +
                "L5.4,19.53 L5.16,19.21 L4.98,18.86 L4.87,18.49 L4.82,18.09 L4.83,17.69 L4.91,17.27 L5.05,16.87 " +
                "L5.25,16.47 L5.51,16.08 L5.82,15.72 L6.18,15.39 L6.58,15.09 L7.01,14.83 L7.48,14.62 L7.96,14.45 " +
                "L8.45,14.34 L8.95,14.27 L9.43,14.26 L9.91,14.3 L10.36,14.4 L10.78,14.55 L11.17,14.74 " +
                "L11.51,14.99 L11.8,15.27 L12.04,15.59 Z",
            )
            fill(
                "M11.2,4.2 H12 A0.6,0.6 0 0 1 12.6,4.8 V17 A0.6,0.6 0 0 1 12,17.6 H11.2 A0.6,0.6 0 0 1 10.6,17 " +
                "V4.8 A0.6,0.6 0 0 1 11.2,4.2 Z",
            )
            fill(
                "M10.95,4.03 Q10.6,3.2 11.46,3.45 L18.04,5.35 Q18.9,5.6 18.9,6.5 L18.9,8.7 Q18.9,9.6 18.03,9.37 " +
                "L13.47,8.13 Q12.6,7.9 12.25,7.07 Z",
            )
        }
    }

    /** `antenna.radiowaves.left.and.right` */
    val AntennaRadiowaves: ImageVector by lazy {
        symbol("antenna.radiowaves.left.and.right") {
            fill(
                "M9.9,10.4 A2.1,2.1 0 1 1 14.1,10.4 A2.1,2.1 0 1 1 9.9,10.4 Z",
            )
            stroke(
                "M12,12.4 L12,20.6",
                width = 2.1f,
            )
            stroke(
                "M16.41,6.95 A5.6,5.6 0 0 1 16.41,13.85",
                width = 2.0f,
            )
            stroke(
                "M19.35,4.23 A9.6,9.6 0 0 1 19.35,16.57",
                width = 2.0f,
            )
            stroke(
                "M7.59,13.85 A5.6,5.6 0 0 1 7.59,6.95",
                width = 2.0f,
            )
            stroke(
                "M4.65,16.57 A9.6,9.6 0 0 1 4.65,4.23",
                width = 2.0f,
            )
        }
    }

    /** `gearshape.fill` */
    val GearshapeFill: ImageVector by lazy {
        symbol("gearshape.fill") {
            fill(
                "M22.6,12 L22.59,12.35 L22.58,12.69 L22.55,13.04 L22.51,13.38 L21.41,13.55 L19.91,13.57 " +
                "L19.79,13.82 L19.73,14.07 L19.66,14.32 L19.58,14.57 L19.49,14.82 L19.39,15.06 L19.29,15.3 " +
                "L19.17,15.54 L19.06,15.77 L18.93,16 L18.79,16.22 L18.7,16.48 L19.75,17.56 L20.41,18.45 " +
                "L20.19,18.72 L19.97,18.99 L19.74,19.25 L19.5,19.5 L19.25,19.74 L18.99,19.97 L18.72,20.19 " +
                "L18.45,20.41 L17.56,19.75 L16.48,18.7 L16.22,18.79 L16,18.93 L15.77,19.06 L15.54,19.17 " +
                "L15.3,19.29 L15.06,19.39 L14.82,19.49 L14.57,19.58 L14.32,19.66 L14.07,19.73 L13.82,19.79 " +
                "L13.57,19.91 L13.55,21.41 L13.38,22.51 L13.04,22.55 L12.69,22.58 L12.35,22.59 L12,22.6 " +
                "L11.65,22.59 L11.31,22.58 L10.96,22.55 L10.62,22.51 L10.45,21.41 L10.43,19.91 L10.18,19.79 " +
                "L9.93,19.73 L9.68,19.66 L9.43,19.58 L9.18,19.49 L8.94,19.39 L8.7,19.29 L8.46,19.17 L8.23,19.06 " +
                "L8,18.93 L7.78,18.79 L7.52,18.7 L6.44,19.75 L5.55,20.41 L5.28,20.19 L5.01,19.97 L4.75,19.74 " +
                "L4.5,19.5 L4.26,19.25 L4.03,18.99 L3.81,18.72 L3.59,18.45 L4.25,17.56 L5.3,16.48 L5.21,16.22 " +
                "L5.07,16 L4.94,15.77 L4.83,15.54 L4.71,15.3 L4.61,15.06 L4.51,14.82 L4.42,14.57 L4.34,14.32 " +
                "L4.27,14.07 L4.21,13.82 L4.09,13.57 L2.59,13.55 L1.49,13.38 L1.45,13.04 L1.42,12.69 L1.41,12.35 " +
                "L1.4,12 L1.41,11.65 L1.42,11.31 L1.45,10.96 L1.49,10.62 L2.59,10.45 L4.09,10.43 L4.21,10.18 " +
                "L4.27,9.93 L4.34,9.68 L4.42,9.43 L4.51,9.18 L4.61,8.94 L4.71,8.7 L4.83,8.46 L4.94,8.23 L5.07,8 " +
                "L5.21,7.78 L5.3,7.52 L4.25,6.44 L3.59,5.55 L3.81,5.28 L4.03,5.01 L4.26,4.75 L4.5,4.5 L4.75,4.26 " +
                "L5.01,4.03 L5.28,3.81 L5.55,3.59 L6.44,4.25 L7.52,5.3 L7.78,5.21 L8,5.07 L8.23,4.94 L8.46,4.83 " +
                "L8.7,4.71 L8.94,4.61 L9.18,4.51 L9.43,4.42 L9.68,4.34 L9.93,4.27 L10.18,4.21 L10.43,4.09 " +
                "L10.45,2.59 L10.62,1.49 L10.96,1.45 L11.31,1.42 L11.65,1.41 L12,1.4 L12.35,1.41 L12.69,1.42 " +
                "L13.04,1.45 L13.38,1.49 L13.55,2.59 L13.57,4.09 L13.82,4.21 L14.07,4.27 L14.32,4.34 L14.57,4.42 " +
                "L14.82,4.51 L15.06,4.61 L15.3,4.71 L15.54,4.83 L15.77,4.94 L16,5.07 L16.22,5.21 L16.48,5.3 " +
                "L17.56,4.25 L18.45,3.59 L18.72,3.81 L18.99,4.03 L19.25,4.26 L19.5,4.5 L19.74,4.75 L19.97,5.01 " +
                "L20.19,5.28 L20.41,5.55 L19.75,6.44 L18.7,7.52 L18.79,7.78 L18.93,8 L19.06,8.23 L19.17,8.46 " +
                "L19.29,8.7 L19.39,8.94 L19.49,9.18 L19.58,9.43 L19.66,9.68 L19.73,9.93 L19.79,10.18 L19.91,10.43 " +
                "L21.41,10.45 L22.51,10.62 L22.55,10.96 L22.58,11.31 L22.59,11.65 Z M8.6,12 A3.4,3.4 0 1 1 " +
                "15.4,12 A3.4,3.4 0 1 1 8.6,12 Z",
                evenOdd = true,
            )
        }
    }

    /** `chevron.right` */
    val ChevronRight: ImageVector by lazy {
        symbol("chevron.right", autoMirror = true) {
            stroke(
                "M8.6,4.6 L16,12 L8.6,19.4",
                width = 2.5f,
            )
        }
    }

    /** `chevron.left` */
    val ChevronLeft: ImageVector by lazy {
        symbol("chevron.left", autoMirror = true) {
            stroke(
                "M15.4,4.6 L8,12 L15.4,19.4",
                width = 2.5f,
            )
        }
    }

    /** `checkmark` */
    val Checkmark: ImageVector by lazy {
        symbol("checkmark") {
            stroke(
                "M4.2,12.8 L9.4,18 L19.8,6",
                width = 2.5f,
            )
        }
    }

    /** `xmark` */
    val Xmark: ImageVector by lazy {
        symbol("xmark") {
            stroke(
                "M6,6 L18,18 M18,6 L6,18",
                width = 2.3f,
            )
        }
    }

    /** `bluetooth` */
    val Bluetooth: ImageVector by lazy {
        symbol("bluetooth") {
            stroke(
                "M6.6,7.4 L17,16.4 L12,20.9 L12,3.1 L17,7.6 L6.6,16.6",
                width = 2.0f,
            )
        }
    }

    /** `bell.fill` */
    val BellFill: ImageVector by lazy {
        symbol("bell.fill") {
            fill(
                "M12,3.6 C8.3,3.6 6,6.4 6,10 L6,13.7 L4.5,16 C4,16.9 4.4,17.4 5.3,17.4 L18.7,17.4 C19.6,17.4 " +
                "20,16.9 19.5,16 L18,13.7 L18,10 C18,6.4 15.7,3.6 12,3.6 Z",
            )
            fill(
                "M10.5,3.4 A1.5,1.5 0 1 1 13.5,3.4 A1.5,1.5 0 1 1 10.5,3.4 Z",
            )
            fill(
                "M9.3,18.6 L14.7,18.6 A2.7,2.7 0 0 1 9.3,18.6 Z",
            )
        }
    }

    /** `battery.100` */
    val Battery100: ImageVector by lazy {
        symbol("battery.100") {
            stroke(
                "M5.4,7 H16.2 A3,3 0 0 1 19.2,10 V14 A3,3 0 0 1 16.2,17 H5.4 A3,3 0 0 1 2.4,14 V10 A3,3 0 0 1 " +
                "5.4,7 Z",
                width = 1.6f,
            )
            fill(
                "M5.8,9 H15.8 A1.4,1.4 0 0 1 17.2,10.4 V13.6 A1.4,1.4 0 0 1 15.8,15 H5.8 A1.4,1.4 0 0 1 4.4,13.6 " +
                "V10.4 A1.4,1.4 0 0 1 5.8,9 Z",
            )
            fill(
                "M21.15,10.2 H21.15 A0.75,0.75 0 0 1 21.9,10.95 V13.05 A0.75,0.75 0 0 1 21.15,13.8 H21.15 " +
                "A0.75,0.75 0 0 1 20.4,13.05 V10.95 A0.75,0.75 0 0 1 21.15,10.2 Z",
            )
        }
    }

    /** `info.circle` */
    val InfoCircle: ImageVector by lazy {
        symbol("info.circle") {
            stroke(
                "M2.6,12 A9.4,9.4 0 1 1 21.4,12 A9.4,9.4 0 1 1 2.6,12 Z",
                width = 1.8f,
            )
            fill(
                "M10.65,7.7 A1.35,1.35 0 1 1 13.35,7.7 A1.35,1.35 0 1 1 10.65,7.7 Z",
            )
            fill(
                "M11.95,10.3 H12.05 A1,1 0 0 1 13.05,11.3 V16.3 A1,1 0 0 1 12.05,17.3 H11.95 A1,1 0 0 1 " +
                "10.95,16.3 V11.3 A1,1 0 0 1 11.95,10.3 Z",
            )
        }
    }

    /** `xmark.circle.fill` */
    val XmarkCircleFill: ImageVector by lazy {
        symbol("xmark.circle.fill") {
            fill(
                "M1.5,12 A10.5,10.5 0 1 1 22.5,12 A10.5,10.5 0 1 1 1.5,12 Z M13.99,8.38 Q14.72,7.65 15.45,8.38 " +
                "L15.62,8.55 Q16.35,9.28 15.62,10.01 L13.63,12 L15.62,13.99 Q16.35,14.72 15.62,15.45 L15.45,15.62 " +
                "Q14.72,16.35 13.99,15.62 L12,13.63 L10.01,15.62 Q9.28,16.35 8.55,15.62 L8.38,15.45 Q7.65,14.72 " +
                "8.38,13.99 L10.37,12 L8.38,10.01 Q7.65,9.28 8.38,8.55 L8.55,8.38 Q9.28,7.65 10.01,8.38 L12,10.37 " +
                "Z",
                evenOdd = true,
            )
        }
    }

    /** `cpu` */
    val Cpu: ImageVector by lazy {
        symbol("cpu") {
            fill(
                "M8.4,6 H15.6 A2.4,2.4 0 0 1 18,8.4 V15.6 A2.4,2.4 0 0 1 15.6,18 H8.4 A2.4,2.4 0 0 1 6,15.6 V8.4 " +
                "A2.4,2.4 0 0 1 8.4,6 Z M9.8,8.8 H14.2 A1,1 0 0 1 15.2,9.8 V14.2 A1,1 0 0 1 14.2,15.2 H9.8 A1,1 0 " +
                "0 1 8.8,14.2 V9.8 A1,1 0 0 1 9.8,8.8 Z",
                evenOdd = true,
            )
            fill(
                "M11,10.4 H13 A0.6,0.6 0 0 1 13.6,11 V13 A0.6,0.6 0 0 1 13,13.6 H11 A0.6,0.6 0 0 1 10.4,13 V11 " +
                "A0.6,0.6 0 0 1 11,10.4 Z",
            )
            fill(
                "M8.6,2.6 H8.6 A0.75,0.75 0 0 1 9.35,3.35 V5.65 A0.75,0.75 0 0 1 8.6,6.4 H8.6 A0.75,0.75 0 0 1 " +
                "7.85,5.65 V3.35 A0.75,0.75 0 0 1 8.6,2.6 Z",
            )
            fill(
                "M8.6,17.6 H8.6 A0.75,0.75 0 0 1 9.35,18.35 V20.65 A0.75,0.75 0 0 1 8.6,21.4 H8.6 A0.75,0.75 0 0 " +
                "1 7.85,20.65 V18.35 A0.75,0.75 0 0 1 8.6,17.6 Z",
            )
            fill(
                "M3.35,7.85 H5.65 A0.75,0.75 0 0 1 6.4,8.6 V8.6 A0.75,0.75 0 0 1 5.65,9.35 H3.35 A0.75,0.75 0 0 1 " +
                "2.6,8.6 V8.6 A0.75,0.75 0 0 1 3.35,7.85 Z",
            )
            fill(
                "M18.35,7.85 H20.65 A0.75,0.75 0 0 1 21.4,8.6 V8.6 A0.75,0.75 0 0 1 20.65,9.35 H18.35 A0.75,0.75 " +
                "0 0 1 17.6,8.6 V8.6 A0.75,0.75 0 0 1 18.35,7.85 Z",
            )
            fill(
                "M12,2.6 H12 A0.75,0.75 0 0 1 12.75,3.35 V5.65 A0.75,0.75 0 0 1 12,6.4 H12 A0.75,0.75 0 0 1 " +
                "11.25,5.65 V3.35 A0.75,0.75 0 0 1 12,2.6 Z",
            )
            fill(
                "M12,17.6 H12 A0.75,0.75 0 0 1 12.75,18.35 V20.65 A0.75,0.75 0 0 1 12,21.4 H12 A0.75,0.75 0 0 1 " +
                "11.25,20.65 V18.35 A0.75,0.75 0 0 1 12,17.6 Z",
            )
            fill(
                "M3.35,11.25 H5.65 A0.75,0.75 0 0 1 6.4,12 V12 A0.75,0.75 0 0 1 5.65,12.75 H3.35 A0.75,0.75 0 0 1 " +
                "2.6,12 V12 A0.75,0.75 0 0 1 3.35,11.25 Z",
            )
            fill(
                "M18.35,11.25 H20.65 A0.75,0.75 0 0 1 21.4,12 V12 A0.75,0.75 0 0 1 20.65,12.75 H18.35 A0.75,0.75 " +
                "0 0 1 17.6,12 V12 A0.75,0.75 0 0 1 18.35,11.25 Z",
            )
            fill(
                "M15.4,2.6 H15.4 A0.75,0.75 0 0 1 16.15,3.35 V5.65 A0.75,0.75 0 0 1 15.4,6.4 H15.4 A0.75,0.75 0 0 " +
                "1 14.65,5.65 V3.35 A0.75,0.75 0 0 1 15.4,2.6 Z",
            )
            fill(
                "M15.4,17.6 H15.4 A0.75,0.75 0 0 1 16.15,18.35 V20.65 A0.75,0.75 0 0 1 15.4,21.4 H15.4 A0.75,0.75 " +
                "0 0 1 14.65,20.65 V18.35 A0.75,0.75 0 0 1 15.4,17.6 Z",
            )
            fill(
                "M3.35,14.65 H5.65 A0.75,0.75 0 0 1 6.4,15.4 V15.4 A0.75,0.75 0 0 1 5.65,16.15 H3.35 A0.75,0.75 0 " +
                "0 1 2.6,15.4 V15.4 A0.75,0.75 0 0 1 3.35,14.65 Z",
            )
            fill(
                "M18.35,14.65 H20.65 A0.75,0.75 0 0 1 21.4,15.4 V15.4 A0.75,0.75 0 0 1 20.65,16.15 H18.35 " +
                "A0.75,0.75 0 0 1 17.6,15.4 V15.4 A0.75,0.75 0 0 1 18.35,14.65 Z",
            )
        }
    }

    /** `photo` */
    val Photo: ImageVector by lazy {
        symbol("photo") {
            stroke(
                "M5.8,4.4 H18.2 A3.2,3.2 0 0 1 21.4,7.6 V16.4 A3.2,3.2 0 0 1 18.2,19.6 H5.8 A3.2,3.2 0 0 1 " +
                "2.6,16.4 V7.6 A3.2,3.2 0 0 1 5.8,4.4 Z",
                width = 1.8f,
            )
            fill(
                "M6.3,9.6 A1.9,1.9 0 1 1 10.1,9.6 A1.9,1.9 0 1 1 6.3,9.6 Z",
            )
            fill(
                "M5.2,17.9 Q4.3,17.9 4.92,17.25 L8.78,13.25 Q9.4,12.6 10.05,13.23 L11.95,15.07 Q12.6,15.7 " +
                "13.24,15.06 L14.96,13.34 Q15.6,12.7 16.22,13.35 L19.08,16.35 Q19.7,17 19.7,17.45 L19.7,17.45 " +
                "Q19.7,17.9 18.8,17.9 Z",
            )
        }
    }

    /** `waveform` */
    val Waveform: ImageVector by lazy {
        symbol("waveform") {
            stroke(
                "M3,9.75 L3,14.25 M6.5,7.5 L6.5,16.5 M10,4 L10,20 M13.5,6.5 L13.5,17.5 M17,4.75 L17,19.25 M20.5,9 " +
                "L20.5,15",
                width = 2.1f,
            )
        }
    }

    /** `arrow.clockwise` */
    val ArrowClockwise: ImageVector by lazy {
        symbol("arrow.clockwise") {
            stroke(
                "M18.71,9.43 A7.6,7.6 0 1 1 11.47,5.42",
                width = 2.1f,
            )
            fill(
                "M10.4,2.8 Q10.4,1.9 11.16,2.38 L15.24,4.92 Q16,5.4 15.24,5.88 L11.16,8.42 Q10.4,8.9 10.4,8 Z",
            )
        }
    }

    /** `power` */
    val Power: ImageVector by lazy {
        symbol("power") {
            stroke(
                "M16.47,6.61 A7.8,7.8 0 1 1 7.53,6.61",
                width = 2.2f,
            )
            stroke(
                "M12,3 L12,11.4",
                width = 2.2f,
            )
        }
    }

    /** `exclamationmark.triangle.fill` */
    val ExclamationTriangleFill: ImageVector by lazy {
        symbol("exclamationmark.triangle.fill") {
            fill(
                "M10.7,4.85 Q12,2.6 13.3,4.85 L21.1,18.35 Q22.4,20.6 19.8,20.6 L4.2,20.6 Q1.6,20.6 2.9,18.35 Z " +
                "M12,8.2 H12 A1.05,1.05 0 0 1 13.05,9.25 V13.55 A1.05,1.05 0 0 1 12,14.6 H12 A1.05,1.05 0 0 1 " +
                "10.95,13.55 V9.25 A1.05,1.05 0 0 1 12,8.2 Z M10.7,17.3 A1.3,1.3 0 1 1 13.3,17.3 A1.3,1.3 0 1 1 " +
                "10.7,17.3 Z",
                evenOdd = true,
            )
        }
    }

    /** `moon.fill` */
    val MoonFill: ImageVector by lazy {
        symbol("moon.fill") {
            fill(
                "M10.8,4 A8.6,8.6 0 1 0 19.38,14.53 A7,7 0 0 1 10.8,4 Z",
            )
        }
    }

    /** `sun.max.fill` */
    val SunMaxFill: ImageVector by lazy {
        symbol("sun.max.fill") {
            fill("M7.7,12 A4.3,4.3 0 1 1 16.3,12 A4.3,4.3 0 1 1 7.7,12 Z")
            stroke(
                "M19.3,12 L21.6,12 M17.16,17.16 L18.79,18.79 M12,19.3 L12,21.6 M6.84,17.16 L5.21,18.79 " +
                    "M4.7,12 L2.4,12 M6.84,6.84 L5.21,5.21 M12,4.7 L12,2.4 M17.16,6.84 L18.79,5.21",
                width = 2f,
            )
        }
    }

    /** `sun.min.fill` */
    val SunMinFill: ImageVector by lazy {
        symbol("sun.min.fill") {
            fill("M8.6,12 A3.4,3.4 0 1 1 15.4,12 A3.4,3.4 0 1 1 8.6,12 Z")
            stroke(
                "M18.2,12 L18.9,12 M16.38,16.38 L16.88,16.88 M12,18.2 L12,18.9 M7.62,16.38 L7.12,16.88 " +
                    "M5.8,12 L5.1,12 M7.62,7.62 L7.12,7.12 M12,5.8 L12,5.1 M16.38,7.62 L16.88,7.12",
                width = 2f,
            )
        }
    }

    /** `display` */
    val Display: ImageVector by lazy {
        symbol("display") {
            stroke("M5,4 H19 A2,2 0 0 1 21,6 V14 A2,2 0 0 1 19,16 H5 A2,2 0 0 1 3,14 V6 A2,2 0 0 1 5,4 Z", width = 1.9f)
            stroke("M12,16 L12,20 M8.5,20 L15.5,20", width = 1.9f)
        }
    }

    /** `square.grid.2x2.fill`: the Library tab. */
    val SquareGrid2x2Fill: ImageVector by lazy {
        symbol("square.grid.2x2.fill") {
            fill(
                "M5.2,3 H9 A2.2,2.2 0 0 1 11.2,5.2 V9 A2.2,2.2 0 0 1 9,11.2 H5.2 A2.2,2.2 0 0 1 3,9 V5.2 A2.2,2.2 0 0 1 5.2,3 Z" +
                    "M15,3 H18.8 A2.2,2.2 0 0 1 21,5.2 V9 A2.2,2.2 0 0 1 18.8,11.2 H15 A2.2,2.2 0 0 1 12.8,9 V5.2 A2.2,2.2 0 0 1 15,3 Z" +
                    "M5.2,12.8 H9 A2.2,2.2 0 0 1 11.2,15 V18.8 A2.2,2.2 0 0 1 9,21 H5.2 A2.2,2.2 0 0 1 3,18.8 V15 A2.2,2.2 0 0 1 5.2,12.8 Z" +
                    "M15,12.8 H18.8 A2.2,2.2 0 0 1 21,15 V18.8 A2.2,2.2 0 0 1 18.8,21 H15 A2.2,2.2 0 0 1 12.8,18.8 V15 A2.2,2.2 0 0 1 15,12.8 Z",
            )
        }
    }

    /** `quote.bubble.fill`-style lyrics glyph: speech bubble with text lines. */
    val LyricsBubble: ImageVector by lazy {
        symbol("text.bubble.fill") {
            fill(
                "M6,3.5 H18 A3,3 0 0 1 21,6.5 V14 A3,3 0 0 1 18,17 H11 L6.8,20.4 Q6,21 6,20 V17 " +
                    "A3,3 0 0 1 3,14 V6.5 A3,3 0 0 1 6,3.5 Z M7,8 V9.6 H17 V8 Z M7,11.2 V12.8 H14 V11.2 Z",
                evenOdd = true,
            )
        }
    }

    /**
     * The Music Link app-icon glyph (eighth note broadcasting radio waves) on the 108 × 108
     * adaptive-icon grid; matches `res/drawable/ic_launcher_foreground.xml`.
     */
    val AppGlyph: ImageVector by lazy {
        symbol("musiclink.glyph", viewport = 108f) {
            fill(
                "M55.86,59.83 L56.04,60.36 L56.15,60.91 L56.19,61.48 L56.16,62.06 L56.06,62.65 L55.89,63.23 " +
                "L55.66,63.81 L55.36,64.38 L55,64.93 L54.59,65.45 L54.12,65.95 L53.6,66.42 L53.04,66.85 " +
                "L52.43,67.24 L51.8,67.59 L51.14,67.88 L50.45,68.13 L49.76,68.32 L49.05,68.46 L48.35,68.54 " +
                "L47.65,68.57 L46.96,68.53 L46.3,68.44 L45.66,68.3 L45.05,68.1 L44.48,67.84 L43.96,67.54 " +
                "L43.48,67.18 L43.05,66.79 L42.69,66.35 L42.38,65.88 L42.14,65.37 L41.96,64.84 L41.85,64.29 " +
                "L41.81,63.72 L41.84,63.14 L41.94,62.55 L42.11,61.97 L42.34,61.39 L42.64,60.82 L43,60.27 " +
                "L43.41,59.75 L43.88,59.25 L44.4,58.78 L44.96,58.35 L45.57,57.96 L46.2,57.61 L46.86,57.32 " +
                "L47.55,57.07 L48.24,56.88 L48.95,56.74 L49.65,56.66 L50.35,56.63 L51.04,56.67 L51.7,56.76 " +
                "L52.34,56.9 L52.95,57.1 L53.52,57.36 L54.04,57.66 L54.52,58.02 L54.95,58.41 L55.31,58.85 " +
                "L55.62,59.32 Z M54.1,39 H55.7 A1,1 0 0 1 56.7,40 V62 A1,1 0 0 1 55.7,63 H54.1 A1,1 0 0 1 53.1,62 " +
                "V40 A1,1 0 0 1 54.1,39 Z M53.72,38.47 Q53.1,37.1 54.52,37.58 L63.18,40.52 Q64.6,41 64.6,42.5 " +
                "L64.6,46.1 Q64.6,47.6 63.17,47.15 L58.13,45.55 Q56.7,45.1 56.08,43.73 Z",
            )
            stroke(
                "M68.64,40.65 A17.6,17.6 0 0 1 68.64,61.35 M74.1,35.61 A25,25 0 0 1 74.1,66.39 M40.16,61.35 " +
                "A17.6,17.6 0 0 1 40.16,40.65 M34.7,66.39 A25,25 0 0 1 34.7,35.61",
                width = 3.7f,
            )
        }
    }
}

/** [autoMirror]: flip horizontally in right-to-left layouts (directional glyphs like chevrons). */
private fun symbol(
    name: String,
    viewport: Float = 24f,
    autoMirror: Boolean = false,
    block: SymbolScope.() -> Unit,
): ImageVector {
    val builder = ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = viewport,
        viewportHeight = viewport,
        autoMirror = autoMirror,
    )
    SymbolScope(builder).block()
    return builder.build()
}

private class SymbolScope(private val builder: ImageVector.Builder) {
    fun fill(pathData: String, evenOdd: Boolean = false) {
        builder.addPath(
            pathData = addPathNodes(pathData),
            pathFillType = if (evenOdd) PathFillType.EvenOdd else PathFillType.NonZero,
            fill = SolidColor(Color.Black),
        )
    }

    fun stroke(pathData: String, width: Float) {
        builder.addPath(
            pathData = addPathNodes(pathData),
            stroke = SolidColor(Color.Black),
            strokeLineWidth = width,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        )
    }
}
