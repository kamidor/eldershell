package dev.eldershell.app.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** Colours of the light scheme. Text colours reach WCAG AA (4.5:1) on every fill they are used with. */
val Ink = Color(0xFF111111)
val Accent = Color(0xFF0D47A1)
val CallGreen = Color(0xFF1B5E20)

/** Soft warm off-white behind everything. */
val Background = Color(0xFFFAF6EF)
val SurfaceWhite = Color.White

/** Tinted fill of favourite tiles and dial pad keys, and the border that frames them. */
val TileFill = Color(0xFFE8F1FC)
val TileBorder = Accent

/** Neutral buttons: white fill, dark outline. */
val NeutralFill = Color.White
val NeutralOutline = Color(0xFF37474F)

/** Disabled buttons: flat pale fill, grey text, no outline. */
val DisabledFill = Color(0xFFECE8E1)
val DisabledText = Color(0xFF616161)

/** Hairline around list rows and dialogs. */
val SubtleBorder = Color(0xFFC9C3B8)

/**
 * Marker for something new (missed call, Signal message): calm strong orange, never red. [MarkerText] on [MarkerFill]
 * is 7.7:1 and [Ink] on it 15.9:1 (WCAG AA 4.5:1); [MarkerOutline] against [Background] is 3.5:1 (3:1 for non-text).
 */
val MarkerOutline = Color(0xFFE65100)
val MarkerFill = Color(0xFFFFE8CC)
val MarkerText = Color(0xFF7A3300)

/** Status colours of the admin screens and the app list. */
val OnFill = Color(0xFFE3F1E4)
val OnText = Color(0xFF1B5E20)
val OffText = Color(0xFF424242)
val BadRed = Color(0xFFB71C1C)
val GoodGreen = Color(0xFF1B5E20)
val NeutralText = Color(0xFF424242)
val WarnFill = Color(0xFFFFEBEE)

/** Corner radii. */
object Radius {
    val Small = RoundedCornerShape(12.dp)
    val Button = RoundedCornerShape(16.dp)
    val Tile = RoundedCornerShape(20.dp)
    val Dialog = RoundedCornerShape(24.dp)
}

/** Spacing, border widths and elevations. */
object Space {
    val Hairline = 1.dp
    val Outline = 2.dp

    /** Border of marked elements; drawn inside, so it does not change their size. */
    val MarkerBorder = 4.dp
    val Tiny = 4.dp
    val Small = 8.dp
    val Medium = 12.dp
    val Large = 16.dp
    val ExtraLarge = 20.dp
    val CardElevation = 2.dp
    val DialogElevation = 8.dp
}
