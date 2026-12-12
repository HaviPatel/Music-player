package com.havi.musiclink.core.pictures

import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * The things a song art picture is built from: small pixel sprites (a moon, a couple, a guitar...)
 * that the AI picks and places for each part of the song, so every song gets its own pictures
 * rather than one of a few ready-made scenes. Each thing has a place it belongs (the sky, the
 * ground, floating) and a small loop of movement.
 *
 * Sprites are drawn as text: one character per pixel ('.' = see-through), colours from [COLOURS],
 * with 'A' and 'a' standing for the part's accent colour (and a darker shade of it).
 */
object PixelThings {
    enum class Where { SKY, GROUND, FLOAT }

    enum class Motion { NONE, BOB, SWAY, DRIFT, FLAP, FLICKER, PULSE, TWINKLE, BLINK }

    class Sprite(val name: String, val where: Where, val motion: Motion, val rows: List<String>, val alt: List<String>? = null) {
        val w = (rows + alt.orEmpty()).maxOf { it.length }
        val h = maxOf(rows.size, alt?.size ?: 0)
    }

    /** A thing in a picture: [sprite] at [slot] (null = the composer picks), [big] = twice the size. */
    data class Thing(val name: String, val slot: Slot? = null, val big: Boolean = false)

    /** Which layer a slot is in: the sky (behind the ground), the ground, or the air in front. */
    enum class Kind { SKY, GROUND, AIR }

    /**
     * Where a thing stands. Sky and air spots give the thing's centre; ground spots its feet.
     * [fx], [fy]: fractions of the picture's width and height.
     */
    enum class Slot(val wire: String, val fx: Float, val fy: Float, val kind: Kind) {
        SKY_LEFT("sky_left", 0.24f, 0.2f, Kind.SKY),
        SKY("sky", 0.5f, 0.16f, Kind.SKY),
        SKY_RIGHT("sky_right", 0.76f, 0.2f, Kind.SKY),
        AIR_LEFT("air_left", 0.27f, 0.44f, Kind.AIR),
        AIR("air", 0.5f, 0.42f, Kind.AIR),
        AIR_RIGHT("air_right", 0.73f, 0.44f, Kind.AIR),
        LEFT("left", 0.2f, 0.74f, Kind.GROUND),
        CENTER("center", 0.5f, 0.75f, Kind.GROUND),
        RIGHT("right", 0.8f, 0.74f, Kind.GROUND),
        FRONT("front", 0.5f, 0.94f, Kind.GROUND);

        companion object {
            fun of(word: String): Slot? {
                val k = word.trim().lowercase().removePrefix("the ").trim().replace(' ', '_').replace('-', '_')
                return entries.firstOrNull { it.wire == k } ?: when (k) {
                    "centre", "ground", "bottom_center" -> CENTER
                    "middle", "floating", "above", "mid", "in_air", "air_center", "air_centre" -> AIR
                    "top", "up", "sky_center", "sky_centre", "top_center" -> SKY
                    "top_left", "upper_left" -> SKY_LEFT
                    "top_right", "upper_right" -> SKY_RIGHT
                    "bottom", "foreground", "near", "bottom_front" -> FRONT
                    "bottom_left", "ground_left" -> LEFT
                    "bottom_right", "ground_right" -> RIGHT
                    else -> null
                }
            }
        }
    }

    /** A thing with its spot worked out ([index]: its place in the list, for small offsets). */
    data class Placed(val sprite: Sprite, val slot: Slot, val big: Boolean, val index: Int)

    /** Things drawn one size up anyway (they're backdrops, small would look lost). */
    val BIG_BY_NATURE = setOf("mountain", "city", "rainbow", "house", "lighthouse")

    const val MAX_THINGS = 5

    /**
     * Gives each thing a spot: its own when it named one that's free, else the next free spot of
     * its kind (sky things in the sky, ground things on the ground, the rest in the air). Unknown
     * names are dropped; [seed] varies the order a little so parts don't all look alike.
     */
    fun place(things: List<Thing>, seed: Int): List<Placed> {
        val used = HashSet<Slot>()
        val out = ArrayList<Placed>()
        val known = things.mapNotNull { th -> sprite(th.name)?.let { th to it } }.take(MAX_THINGS).withIndex().toList()
        val groundCount = known.count { (_, p) -> (p.first.slot?.kind ?: kindOf(p.second)) == Kind.GROUND }
        val skyOrder = if (seed % 2 == 0) listOf(Slot.SKY_RIGHT, Slot.SKY_LEFT, Slot.SKY) else listOf(Slot.SKY_LEFT, Slot.SKY_RIGHT, Slot.SKY)
        val groundOrder = when (groundCount) {
            1 -> listOf(Slot.CENTER, Slot.LEFT, Slot.RIGHT, Slot.FRONT)
            2 -> if (seed % 2 == 0) listOf(Slot.LEFT, Slot.RIGHT, Slot.CENTER, Slot.FRONT) else listOf(Slot.CENTER, Slot.RIGHT, Slot.LEFT, Slot.FRONT)
            else -> listOf(Slot.LEFT, Slot.CENTER, Slot.RIGHT, Slot.FRONT)
        }
        val airOrder = listOf(Slot.AIR, Slot.AIR_LEFT, Slot.AIR_RIGHT)
        // the ones that named a spot go first, so the others fill around them
        for ((pass, list) in listOf(known.filter { it.value.first.slot != null }, known.filter { it.value.first.slot == null }).withIndex()) {
            for ((index, pair) in list) {
                val (th, sp) = pair
                val kind = th.slot?.kind ?: kindOf(sp)
                val order = when (kind) {
                    Kind.SKY -> skyOrder
                    Kind.GROUND -> groundOrder
                    Kind.AIR -> airOrder
                }
                val slot = th.slot?.takeIf { pass == 0 && it !in used } ?: order.firstOrNull { it !in used } ?: continue
                used += slot
                out += Placed(sp, slot, th.big, index)
            }
        }
        return out.sortedBy { it.index }
    }

    private fun kindOf(sp: Sprite): Kind = when (sp.where) {
        Where.SKY -> Kind.SKY
        Where.GROUND -> Kind.GROUND
        Where.FLOAT -> Kind.AIR
    }

    enum class Ground(val wire: String) {
        GRASS("grass"), HILLS("hills"), SAND("sand"), WATER("water"), STREET("street"),
        SNOW("snow"), FLOOR("floor"), ROOFTOP("rooftop"), NONE("none");

        companion object {
            fun of(word: String): Ground? {
                val k = word.trim().lowercase().replace(' ', '_')
                return entries.firstOrNull { it.wire == k } ?: when (k) {
                    "beach" -> SAND
                    "sea", "ocean", "river", "lake" -> WATER
                    "road", "city", "city_street" -> STREET
                    "field", "meadow", "garden", "park" -> GRASS
                    "mountains", "hill" -> HILLS
                    "room", "stage", "inside", "indoors" -> FLOOR
                    "space", "sky", "nothing" -> NONE
                    else -> null
                }
            }
        }
    }

    enum class Accent(val wire: String, val rgb: Int) {
        RED("red", 0xe8364f), PINK("pink", 0xff7eb6), ORANGE("orange", 0xff8a3d), GOLD("gold", 0xffc93c),
        GREEN("green", 0x52c76a), TEAL("teal", 0x2ec4b6), BLUE("blue", 0x4a90e2), PURPLE("purple", 0x9b6bff),
        WHITE("white", 0xf2f2f7);

        companion object {
            fun of(word: String): Accent? = entries.firstOrNull { it.wire == word.trim().lowercase() } ?: when (word.trim().lowercase()) {
                "yellow" -> GOLD
                "violet" -> PURPLE
                "cyan", "aqua" -> TEAL
                "rose", "magenta" -> PINK
                else -> null
            }
        }
    }

    private val COLOURS = mapOf(
        'K' to 0x1a1222, 'X' to 0x0c0a10, 'W' to 0xffffff, 'w' to 0xd8dce6, 'g' to 0x8a90a0, 'd' to 0x4a4f5c,
        'Y' to 0xffd65a, 'y' to 0xfff1a8, 'O' to 0xff8a3d, 'R' to 0xe8364f, 'r' to 0x9e1c33, 'P' to 0xff8fb5,
        'G' to 0x5cc85c, 'L' to 0x2e7d32, 'B' to 0x4a90e2, 'b' to 0x2a4f8f, 'C' to 0x9fe0ff, 'N' to 0x8b5a2b,
        'n' to 0x5a3a1c, 'S' to 0xf2c09a, 's' to 0xc98e6a, 'V' to 0x9b6bff, 'T' to 0x2ec4b6,
    )

    val SPRITES: List<Sprite> = listOf(
        Sprite("moon", Where.SKY, Motion.PULSE, listOf(
            "....yyyy....", "..yyyyy.....", ".yyyyy......", ".yyyy.......", "yyyyy.......", "yyyyy.......",
            "yyyyy.......", "yyyyy.......", ".yyyyy......", ".yyyyyy.....", "..yyyyyyy...", "....yyyy....",
        )),
        Sprite("full_moon", Where.SKY, Motion.PULSE, listOf(
            "....yyyy....", "..yyyyyyyy..", ".yyyywyyyyy.", ".yywwyyyyyy.", "yyyyyyyyywyy", "yyyyyyyyyyyy",
            "yyywyyyyyyyy", "yyyyyyywwyyy", ".yyyyyyywyy.", ".yyyyyyyyyy.", "..yyyyyyyy..", "....yyyy....",
        )),
        Sprite("sun", Where.SKY, Motion.PULSE, listOf(
            "......Y......", "..Y...Y...Y..", "...Y.....Y...", "....OOOOO....", "...OYYYYYO...", "Y.OYYYYYYYO.Y",
            "..OYYYYYYYO..", "..OYYYYYYYO..", "...OYYYYYO...", "....OOOOO....", "...Y.....Y...", "..Y...Y...Y..", "......Y......",
        )),
        Sprite("star", Where.SKY, Motion.TWINKLE, listOf(
            "....Y....", "....Y....", "...YYY...", "YYYYyYYYY", ".YYyyyYY.", "..YYYYY..", "..YY.YY..", ".YY...YY.",
        )),
        Sprite("planet", Where.SKY, Motion.BOB, listOf(
            "...........WW", ".....AAAA.WW.", "...AAAAAAWW..", "..AAaAAAWWA..", ".WWAAAAWWAA..", "WWAAaaWWAAA..",
            ".WAAAWWAaAA..", "..AAWWAAAAA..", "..WWAAAAAA...", ".WW..AAAA....", "WW...........",
        )),
        Sprite("cloud", Where.SKY, Motion.DRIFT, listOf(
            ".....wwww.......", "...wwWWWWw......", "..wWWWWWWWww....", ".wWWWWWWWWWWww..", "wWWWWWWWWWWWWWw.",
            "wwwwwwwwwwwwwwww",
        )),
        Sprite("rainbow", Where.SKY, Motion.NONE, listOf(
            ".....RRRRRR.....", "...RROOOOOORR...", "..ROOYYYYYYOOR..", ".ROYYGGGGGGYYOR.", ".OYGGBBBBBBGGYO.",
            "ROYGBBVVVVBBGYOR", "OYGBV......VBGYO", "YGBV........VBGY", "GBV..........VBG",
        )),
        Sprite("birds", Where.SKY, Motion.FLAP, listOf(
            "K...K.......", ".K.K....K.K.", "..K......K..", "............", "....K...K...", ".....K.K....", "......K.....",
        ), alt = listOf(
            "............", "KKKKK.......", "........KKK.", "..K......K..", "............", "....KKKKK....", "......K.....",
        )),
        Sprite("kite", Where.SKY, Motion.SWAY, listOf(
            "...A...", "..AAa..", ".AAAaa.", "AAAAaaa", ".aaaAA.", "..aaA..", "...a...", "...K...", "....K..", "...K...", "..K....",
        )),
        Sprite("balloon", Where.FLOAT, Motion.BOB, listOf(
            "..AAAA..", ".AWAAAA.", "AWAAAAAa", "AAAAAAAa", "AAAAAAaa", ".AAAAaa.", "..AAaa..", "...aa...", "....K...", "...K....", "....K...", "...K....",
        )),
        Sprite("butterfly", Where.FLOAT, Motion.FLAP, listOf(
            "AA.....AA", "AAA...AAA", "AaAAKAAaA", ".AAAKAAA.", "..AAKAA..", ".AaAKAaA.", ".AA.K.AA.",
        ), alt = listOf(
            ".........", "..A...A..", "..AA.AA..", "..AAKAA..", "..aAKAa..", "..A.K.A..", ".........",
        )),
        Sprite("comet", Where.SKY, Motion.DRIFT, listOf(
            "..........WW", "........wWWW", "......wwWWW.", "....gwwWW...", "..ggww......", "gg..........",
        )),
        Sprite("airplane", Where.SKY, Motion.DRIFT, listOf(
            ".....W.......", ".....WW......", "W....WWW.....", "WWWWWWWWWWWw.", "WWWWWWWWWWWWg", ".....WWW.....", ".....WW......", ".....W.......",
        )),
        Sprite("tree", Where.GROUND, Motion.SWAY, listOf(
            "....LLLLL....", "..LLGGGGGLL..", ".LGGGGLGGGGL.", "LGGGLGGGGLGGL", "LGGGGGGGGGGGL", ".LGGLGGGGGGL.",
            "..LLGGGLGLL..", "....LLLLL....", "......N......", "......N......", ".....nN......", "......N......", "......Nn.....", ".....NNN.....",
        )),
        Sprite("palm", Where.GROUND, Motion.SWAY, listOf(
            "..GG...GG....", ".G..GGG..GG..", "G..GGLGG...G.", "..G..N..G....", ".G...N...G...", ".....N.......",
            "......N......", "......N......", "......N......", ".....N.......", ".....N.......", ".....NN......",
        )),
        Sprite("flower", Where.GROUND, Motion.SWAY, listOf(
            "..A.A..", ".AAAAA.", "AAAYAAA", ".AAAAA.", "..A.A..", "...G...", ".G.G...", "..GG.G.", "...GG..", "...G...",
        )),
        Sprite("rose", Where.GROUND, Motion.SWAY, listOf(
            "..RRR..", ".RrRRR.", "RRrrRrR", "RrRRrRR", ".RRrRR.", "..RRR..", "...G...", "..GG.G.", ".G.GG..", "...G...", "...G...",
        )),
        Sprite("house", Where.GROUND, Motion.FLICKER, listOf(
            "......rr......", ".....rrrr.....", "....rrrrrr....", "...rrrrrrrr...", "..rrrrrrrrrr..", ".rrrrrrrrrrrr.",
            "..wwwwwwwwww..", "..wYYwwwwYYw..", "..wYYwwwwYYw..", "..wwwwNNwwww..", "..wwwwNNwwww..", "..wwwwNNwwww..",
        ), alt = listOf(
            "......rr......", ".....rrrr.....", "....rrrrrr....", "...rrrrrrrr...", "..rrrrrrrrrr..", ".rrrrrrrrrrrr.",
            "..wwwwwwwwww..", "..wYYwwwwddw..", "..wYYwwwwddw..", "..wwwwNNwwww..", "..wwwwNNwwww..", "..wwwwNNwwww..",
        )),
        Sprite("city", Where.GROUND, Motion.FLICKER, listOf(
            "...dd...........", "...dd......d....", ".ddddd....ddd...", ".dYdYd.dddddd...", ".ddddd.dYdYdd.dd", ".dYddd.dddddd.dd",
            "dddddddddYddddYd", "dYdYdddYdddddddd", "dddddYdddddYdYdd", "dYddddddYddddddd",
        ), alt = listOf(
            "...dd...........", "...dd......d....", ".ddddd....ddd...", ".dddYd.dddddd...", ".dYddd.dddYdd.dd", ".ddddd.dYdddd.dY",
            "dddYddddddddddYd", "dddddddYdddYdddd", "dYdddYdddddddYdd", "ddddYdddYddddddd",
        )),
        Sprite("mountain", Where.GROUND, Motion.NONE, listOf(
            ".......WW.........", "......WWWg........", ".....WWgggg.......", "....gggggggg..W...", "...gggdggggggWWg..",
            "..ggdddgggggggggg.", ".gddddddgggddggggg", "gddddddddgdddddggg",
        )),
        Sprite("lighthouse", Where.GROUND, Motion.PULSE, listOf(
            "...YYY...", "..KYYYK..", "..KKKKK..", "..WRRRW..", "..WWWWW..", "..RRRRR..", ".WWWWWWW.", ".RRRRRRR.", ".WWWWWWW.", "RRRRRRRRR",
        )),
        Sprite("person", Where.GROUND, Motion.BOB, listOf(
            "..nn..", ".nSSn.", ".SSSS.", "..SS..", ".AAAA.", "AAAAAA", "SAAAAS", ".AAAA.", ".b..b.", ".b..b.", ".b..b.", ".K..K.",
        )),
        Sprite("couple", Where.GROUND, Motion.BOB, listOf(
            "..nn....NNN..", ".nSSn..NSSSN.", ".SSSS..SSSSN.", "..SS....SS.N.", ".AAAA..PPPP..", "AAAAAAAPPPPP.",
            "SAAAASSPPPPS.", ".AAAA.PPPPPP.", ".b..b.PPPPPP.", ".b..b..S..S..", ".b..b..S..S..", ".K..K..K..K..",
        )),
        Sprite("guitar", Where.GROUND, Motion.SWAY, listOf(
            ".....KK", ".....Kn", "....n..", "...n...", "..Nn...", ".NNNN..", "NNKNNN.", "NKKKNN.", "NNKNNN.", ".NNNN..", "..NN...",
        )),
        Sprite("microphone", Where.GROUND, Motion.NONE, listOf(
            ".ggg.", "gwgwg", "gggwg", ".ggg.", "..d..", "..d..", "..d..", "..d..", "..d..", "..d..", ".ddd.",
        )),
        Sprite("music_notes", Where.FLOAT, Motion.BOB, listOf(
            "...WWWW.", "...W..W.", "...W..W.", "...W..W.", ".WWW.WWW", "WWWWWWWW", ".WW..WW.",
        )),
        Sprite("candle", Where.GROUND, Motion.FLICKER, listOf(
            "..Y..", ".YyY.", ".YOY.", "..O..", "..K..", ".www.", ".www.", ".www.", ".www.", ".www.", "ggggg",
        ), alt = listOf(
            ".Y...", ".YY..", "YyY..", ".OY..", "..K..", ".www.", ".www.", ".www.", ".www.", ".www.", "ggggg",
        )),
        Sprite("fire", Where.GROUND, Motion.FLICKER, listOf(
            "....R....", "...RO..R.", "..ROOR.RO", ".ROYOORO.", "ROYYYOOR.", "ROYyYYOR.", ".OYYYYO..", "nNnNnNnn.",
        ), alt = listOf(
            ".R.......", ".RO..R...", ".ROOROR..", "ROOYOORR.", "ROYYYYOR.", "ROYyyYOR.", ".OYYYYO..", "nNnNnNnn.",
        )),
        Sprite("cage", Where.GROUND, Motion.NONE, listOf(
            "....YY....", "...Y..Y...", "..YYYYYY..", ".Y.Y..Y.Y.", ".Y.Y..Y.Y.", ".Y.YAAY.Y.", ".Y.AAaY.Y.", ".Y.Y..Y.Y.", ".Y.Y..Y.Y.", "YYYYYYYYYY",
        )),
        Sprite("door", Where.GROUND, Motion.NONE, listOf(
            ".nnnnnn.", "nNNNNNNn", "nNNNNNNn", "nNnnnnNn", "nNNNNNNn", "nNNNNNYn", "nNNNNNNn", "nNnnnnNn", "nNNNNNNn", "nNNNNNNn",
        )),
        Sprite("window", Where.FLOAT, Motion.NONE, listOf(
            "nnnnnnnnnn", "nCCCCnCCCn", "nCCWCnCCCn", "nCCCCnCWCn", "nnnnnnnnnn", "nCCCCnCCCn", "nCWCCnCCCn", "nCCCCnCCCn", "nnnnnnnnnn",
        )),
        Sprite("letter", Where.FLOAT, Motion.BOB, listOf(
            "wwwwwwwwwww", "wWwWWWWWwWw", "wWWwWWWwWWw", "wWWWwRwWWWw", "wWWWWwWWWWw", "wWWWWWWWWWw", "wwwwwwwwwww",
        )),
        Sprite("phone", Where.FLOAT, Motion.PULSE, listOf(
            "KKKKKK", "KCCCCK", "KCWCCK", "KCCCCK", "KCCCWK", "KCCCCK", "KCCCCK", "KKKKKK", "KKwwKK",
        )),
        Sprite("clock", Where.FLOAT, Motion.NONE, listOf(
            "..wwww..", ".wWWWWw.", "wWWKWWWw", "wWWKWWWw", "wWWKKKWw", "wWWWWWWw", ".wWWWWw.", "..wwww..",
        )),
        Sprite("ring", Where.FLOAT, Motion.TWINKLE, listOf(
            "...CWC...", "....C....", "..YYYYY..", ".Y.....Y.", "Y.......Y", "Y.......Y", ".Y.....Y.", "..YYYYY..",
        )),
        Sprite("crown", Where.FLOAT, Motion.TWINKLE, listOf(
            "Y...Y...Y", "YY.YYY.YY", "YYYYYYYYY", "YRYYCYYRY", "YYYYYYYYY", "OOOOOOOOO",
        )),
        Sprite("heart", Where.FLOAT, Motion.PULSE, listOf(
            ".AA...AA.", "AWAA.AAAa", "AAAAAAAAa", "AAAAAAAaa", ".AAAAAAa.", "..AAAAa..", "...AAa...", "....a....",
        )),
        Sprite("broken_heart", Where.FLOAT, Motion.NONE, listOf(
            ".AA....AA.", "AWAA..AAAa", "AAAA.AAAAa", "AAA..AAAaa", ".AAA.AAAa.", "..AA..Aa..", "...A.Aa...", "....a.....",
        )),
        Sprite("car", Where.GROUND, Motion.BOB, listOf(
            "....AAAAAA......", "...AACCaCCA.....", "..AACCCaCCCA....", "AAAAAAAAAAAAAAA.", "AYAAAAAAAAAAAAAR", "AAAAAAAAAAAAAAAA", ".aaKKaaaaaaKKaa.", "..KddK....KddK..", "...KK......KK...",
        )),
        Sprite("bicycle", Where.GROUND, Motion.NONE, listOf(
            "......K...", ".....KAK..", "......A...", ".KK..AAA.KK", "K..KA..AK..K", "K..K....K..K", ".KK......KK.",
        )),
        Sprite("train", Where.GROUND, Motion.DRIFT, listOf(
            "..g.............", ".ggg............", "AAAAAAA.AAAAAAA.", "ACCaCCA.ACCaCCA.", "AAAAAAAKAAAAAAAK", "AAAAAAAKAAAAAAAK", ".KK.KK...KK.KK..",
        )),
        Sprite("boat", Where.GROUND, Motion.BOB, listOf(
            "......K.....", "......KW....", "......KWW...", "......KWWW..", "......KWWWW.", "......K.....", "NNNNNNNNNNNN", ".NNNNNNNNNN.", "..nnnnnnnn..",
        )),
        Sprite("bench", Where.GROUND, Motion.NONE, listOf(
            "NNNNNNNNNNNN", "nnnnnnnnnnnn", "NNNNNNNNNNNN", ".K........K.", "KKKKKKKKKKKK", ".K........K.", ".K........K.",
        )),
        Sprite("street_lamp", Where.GROUND, Motion.PULSE, listOf(
            ".dddd.", "dyyyyd", ".yyyy.", "..dd..", "..dd..", "..dd..", "..dd..", "..dd..", "..dd..", "..dd..", "..dd..", ".dddd.",
        )),
        Sprite("dog", Where.GROUND, Motion.BOB, listOf(
            "NN.........", "NNNN.......", "NKNNN....N.", ".NNNNNNNNN.", "..NNNNNNNN.", "..N.N..N.N.", "..N.N..N.N.",
        )),
        Sprite("cat", Where.GROUND, Motion.NONE, listOf(
            "d.d......", "ddd......", "dYdd....d", ".ddd...d.", ".dddddd..", ".dddddd..", ".d.d.d.d.",
        )),
        Sprite("coffee", Where.GROUND, Motion.FLICKER, listOf(
            "..w.w..", ".w.w...", "..w.w..", "WWWWWW.", "WNNNNWWW", "WNNNNW.W", "WWWWWWWW", ".WWWWW..",
        ), alt = listOf(
            ".w.w...", "..w.w..", ".w.w...", "WWWWWW.", "WNNNNWWW", "WNNNNW.W", "WWWWWWWW", ".WWWWW..",
        )),
        Sprite("book", Where.FLOAT, Motion.NONE, listOf(
            "AAAAAAAAAA", "AwwwwAwwwa", "AwddwAwdda", "AwwwwAwwwa", "AwddwAwdda", "AwwwwAwwwa", "aaaaaaaaaa",
        )),
        Sprite("umbrella", Where.GROUND, Motion.NONE, listOf(
            "....AAAA....", "..AAAAAAAA..", ".AAAaAAaAAA.", "AAAAAAAAAAAA", "A..A..d.A..A", "......d.....", "......d.....", "......d.....", "......d.....", "....d.d.....", ".....d......",
        )),
        Sprite("eye", Where.FLOAT, Motion.BLINK, listOf(
            "...KKKKKK...", ".KKwwwwwwKK.", "KwwwABBAwwwK", "KwwABKKBAwwK", "KwwABKKBAwwK", "KwwwABBAwwwK", ".KKwwwwwwKK.", "...KKKKKK...",
        ), alt = listOf(
            "............", "............", "............", ".KKKKKKKKKK.", "KKwwwwwwwwKK", "............", "............", "............",
        )),
        Sprite("hands", Where.FLOAT, Motion.NONE, listOf(
            "..S.S..S.S..", ".SS.SSSS.SS.", ".SSSSSSSSSS.", "..SSSSSSSS..", "...SSSSSS...", "....ssss....",
        )),
        Sprite("diamond", Where.FLOAT, Motion.TWINKLE, listOf(
            "..CCCCC..", ".CWCCCWC.", "CCCCCCCCC", ".CCCCCCC.", "..CCCCC..", "...CCC...", "....C....",
        )),
        Sprite("wave", Where.GROUND, Motion.DRIFT, listOf(
            "....WWW.........", "..WWBBBW....WWW.", ".WBBBBBBW..WBBBW", "WBBbbbBBBWWBBbbB", "BBbbbbbbBBBBbbbb",
        )),
    )

    private val BY_NAME: Map<String, Sprite> = SPRITES.associateBy { it.name }

    private val ALIASES = mapOf(
        "crescent" to "moon", "crescent_moon" to "moon", "moonlight" to "full_moon",
        "stars" to "star", "shooting_star" to "comet", "meteor" to "comet", "sky_lantern" to "balloon", "lantern" to "balloon",
        "bird" to "birds", "plane" to "airplane", "clouds" to "cloud",
        "trees" to "tree", "forest" to "tree", "palm_tree" to "palm", "flowers" to "flower", "roses" to "rose",
        "home" to "house", "buildings" to "city", "skyline" to "city", "mountains" to "mountain", "hill" to "mountain",
        "man" to "person", "woman" to "person", "boy" to "person", "girl" to "person", "figure" to "person",
        "lovers" to "couple", "two_people" to "couple", "pair" to "couple",
        "mic" to "microphone", "notes" to "music_notes", "music" to "music_notes", "note" to "music_notes",
        "flame" to "fire", "campfire" to "fire", "bonfire" to "fire", "candles" to "candle",
        "envelope" to "letter", "love_letter" to "letter", "mobile" to "phone", "watch" to "clock", "time" to "clock",
        "jewel" to "diamond", "gem" to "diamond", "hearts" to "heart", "heartbreak" to "broken_heart",
        "bike" to "bicycle", "ship" to "boat", "sailboat" to "boat", "lamp" to "street_lamp", "streetlight" to "street_lamp",
        "puppy" to "dog", "kitten" to "cat", "cup" to "coffee", "tea" to "coffee", "chai" to "coffee",
        "diary" to "book", "eyes" to "eye", "prayer" to "hands", "waves" to "wave", "sea" to "wave", "ocean" to "wave",
    )

    /** The sprite a word names (the model's own words for things, folded), or null. */
    fun sprite(word: String): Sprite? {
        val k = word.trim().lowercase().replace(' ', '_').replace('-', '_')
        return BY_NAME[k] ?: ALIASES[k]?.let { BY_NAME[it] } ?: BY_NAME[k.removeSuffix("s")]
    }

    val NAMES: List<String> get() = SPRITES.map { it.name }

    // ---- drawing ---------------------------------------------------------------------------------

    /**
     * Draws [sprite] with its bottom centre at ([cx], [by]), each sprite pixel [cell] canvas pixels,
     * at loop time [t] (0..1). [phase] keeps two of the same thing out of step.
     */
    fun draw(c: PixelScenes.Canvas, sprite: Sprite, cx: Int, by: Int, cell: Int, accent: Int, t: Float, phase: Float) {
        fun s(n: Int) = sin((t * n + phase) * 2 * PI).toFloat()
        var dx = 0
        var dy = 0
        var rows = sprite.rows
        var alpha = 1f
        var sway = 0
        when (sprite.motion) {
            Motion.NONE -> Unit
            Motion.BOB -> dy = (s(1) * 1.5f).roundToInt()
            Motion.SWAY -> sway = (s(1) * 1.2f).roundToInt()
            Motion.DRIFT -> dx = (s(1) * 3f).roundToInt()
            Motion.FLAP -> {
                rows = if (s(2) > 0 && sprite.alt != null) sprite.alt else sprite.rows
                dy = (s(1) * 2f).roundToInt()
                dx = (s(1) * 2f + 0.5f).roundToInt()
            }
            Motion.FLICKER -> rows = if (s(2) > 0.2f && sprite.alt != null) sprite.alt else sprite.rows
            Motion.PULSE -> Unit
            Motion.TWINKLE -> alpha = if (s(2) > 0.4f) 1f else 0.75f
            Motion.BLINK -> rows = if (t in 0.62f..0.75f && sprite.alt != null) sprite.alt else sprite.rows
        }
        val w = sprite.w * cell
        val h = sprite.h * cell
        val x0 = cx - w / 2 + dx
        val y0 = by - h + dy
        if (sprite.motion == Motion.PULSE) {
            // a soft round glow that breathes
            val glow = PixelScenes.Canvas.mix(accentOrLight(sprite, accent), 0xffffff, 0.3f)
            val r = maxOf(w, h) / 2 + cell * 2
            val a = 0.07f + 0.05f * (s(1) * 0.5f + 0.5f)
            for (k in intArrayOf(r, r * 3 / 4)) c.disc(x0 + w / 2, y0 + h / 2, k, glow, a)
        }
        val dark = PixelScenes.Canvas.mix(0x000000, accent, 0.68f)
        for ((j, row) in rows.withIndex()) {
            // sway bends the top: the upper rows lean, the base stays put
            val lean = if (sway != 0) (sway * (rows.size - j) / rows.size.toFloat() * 1.6f).roundToInt() else 0
            for ((i, ch) in row.withIndex()) {
                val rgb = when (ch) {
                    '.', ' ' -> continue
                    'A' -> accent
                    'a' -> dark
                    else -> COLOURS[ch] ?: continue
                }
                c.rect(x0 + (i + lean) * cell, y0 + j * cell, cell, cell, rgb, alpha)
            }
        }
    }

    private fun accentOrLight(sprite: Sprite, accent: Int): Int = when (sprite.name) {
        "moon", "full_moon", "lighthouse", "street_lamp" -> 0xfff1a8
        "sun" -> 0xffc04a
        "phone" -> 0x9fe0ff
        else -> accent
    }
}
