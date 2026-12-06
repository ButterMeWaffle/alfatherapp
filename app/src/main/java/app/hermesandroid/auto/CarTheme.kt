package app.hermesandroid.auto

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.util.LruCache
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.IconCompat
import app.hermesandroid.ui.theme.AllFatherColors
import app.hermesandroid.ui.theme.Appearance
import app.hermesandroid.ui.theme.Tint
import kotlin.math.roundToInt

private val tileIcons = LruCache<Triple<Tint, Int, Int>, CarIcon>(3)

internal fun carButtonColor(): CarColor =
    Appearance.tint.surface.toArgb().let { CarColor.createCustom(it, it) }

internal fun carTileIcon(context: Context, id: Int): CarIcon {
    val tint = Appearance.tint
    val size = (88 * context.resources.displayMetrics.density).roundToInt().coerceAtLeast(1)
    val key = Triple(tint, id, size)
    tileIcons.get(key)?.let { return it }
    val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    canvas.scale(size / 24f, size / 24f)
    canvas.drawRoundRect(1f, 1f, 23f, 23f, 4f, 4f,
        Paint(Paint.ANTI_ALIAS_FLAG).apply { color = tint.surface.toArgb() })
    val drawable = requireNotNull(ContextCompat.getDrawable(context, id)).mutate()
    drawable.setTint(AllFatherColors.accent.toArgb())
    drawable.setBounds(0, 0, 24, 24)
    drawable.draw(canvas)
    return CarIcon.Builder(IconCompat.createWithBitmap(bitmap)).build().also { tileIcons.put(key, it) }
}
