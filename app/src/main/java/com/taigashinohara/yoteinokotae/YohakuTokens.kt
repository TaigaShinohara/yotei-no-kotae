package com.taigashinohara.yoteinokotae

// GENERATED from the yohaku_design skill's tokens/tokens.json — the
// single source of truth for every colour in this app (YOHAKU-11).
// The skill's own YohakuTokens.kt is the Compose form; this file holds
// the identical values in framework-Views form (ARGB Ints), because
// this app uses plain Views. Values were produced mechanically from
// tokens.json; do not hand-edit them — change tokens.json instead and
// regenerate. Light/dark pairs follow tokens.json "themes".

class YohakuPalette(
    val Ground: Int,
    val Surface: Int,
    val Ink: Int,
    val TextSecondary: Int,
    val TextSecondaryOnChip: Int,
    val TextTertiary: Int,
    val Hairline: Int,
    val ControlBorder: Int,
    val Chip: Int,
    val Today: Int,
    val Accent: Int,
    val OnAccent: Int,
    val SundayText: Int,
    val Danger: Int,
    val DotSelf: Int,
    val DotPair: Int,
    val DotOther: Int,
    val ShadowAlpha: Float,
    val ScrimAlpha: Float
)

val YohakuLight = YohakuPalette(
    Ground = 0xFFF5F5F4.toInt(),
    Surface = 0xFFFFFFFF.toInt(),
    Ink = 0xFF1B1B1B.toInt(),
    TextSecondary = 0xFF6E6E73.toInt(),
    TextSecondaryOnChip = 0xFF636366.toInt(),
    TextTertiary = 0xFF9A9AA0.toInt(),
    Hairline = 0xFFE8E8E8.toInt(),
    ControlBorder = 0xFF8A8A8E.toInt(),
    Chip = 0xFFEFEFEF.toInt(),
    Today = 0xFFE4E4E6.toInt(),
    Accent = 0xFF1B1B1B.toInt(),
    OnAccent = 0xFFFFFFFF.toInt(),
    SundayText = 0xFFC9003A.toInt(),
    Danger = 0xFFC62828.toInt(),
    DotSelf = 0xFFAF52DE.toInt(),
    DotPair = 0xFFFF2D55.toInt(),
    DotOther = 0xFF8A8A8E.toInt(),
    ShadowAlpha = 0.08f,
    ScrimAlpha = 0.32f
)

val YohakuDark = YohakuPalette(
    Ground = 0xFF0E0E0D.toInt(),
    Surface = 0xFF1C1C1E.toInt(),
    Ink = 0xFFF2F2F0.toInt(),
    TextSecondary = 0xFF98989F.toInt(),
    TextSecondaryOnChip = 0xFF98989F.toInt(),
    TextTertiary = 0xFF636366.toInt(),
    Hairline = 0xFF38383A.toInt(),
    ControlBorder = 0xFF6C6C70.toInt(),
    Chip = 0xFF2C2C2E.toInt(),
    Today = 0xFF303032.toInt(),
    Accent = 0xFFF2F2F0.toInt(),
    OnAccent = 0xFF0E0E0D.toInt(),
    SundayText = 0xFFFF6B8A.toInt(),
    Danger = 0xFFFF453A.toInt(),
    DotSelf = 0xFFBF5AF2.toInt(),
    DotPair = 0xFFFF375F.toInt(),
    DotOther = 0xFF8E8E93.toInt(),
    ShadowAlpha = 0.0f,
    ScrimAlpha = 0.6f
)

object YohakuScale {
    const val ScreenX: Int = 20
    const val SectionGap: Int = 24
    const val CardRadius: Int = 20
    const val CardMargin: Int = 12
    const val CardPadding: Int = 16
    const val RowRadius: Int = 12
    const val RowPadY: Int = 10
    const val HitMin: Int = 44
    const val CircleButton: Int = 40
    const val Dot: Int = 5
    const val BarWidth: Int = 3
    const val HourCellHeight: Int = 4
    const val ShadowY: Int = 2
    const val ShadowBlur: Int = 12
    const val TypeTitle: Int = 30
    const val TypeBody: Int = 15
    const val TypeCaption: Int = 12
    const val TypeMicro: Int = 11
    const val TypeMicroFloor: Int = 10
}
