package com.curbalert.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import com.curbalert.app.data.PlaceIcon

/** Draws game-style map markers: emoji on a colored badge with the place name underneath. */
object MapIcons {
    private val cache = HashMap<String, Drawable>()

    /** Vertical anchor (0..1) of the badge center, for Marker.setAnchor. */
    var lastAnchorV = 0.5f
        private set

    fun place(ctx: Context, icon: PlaceIcon, name: String): Pair<Drawable, Float> {
        val d = ctx.resources.displayMetrics.density
        val key = "${icon.key}|$name|$d"
        val radius = 20f * d
        val labelSize = 12f * d
        val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = labelSize; typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER
        }
        val textW = label.measureText(name)
        val w = maxOf(radius * 2 + 8 * d, textW + 12 * d)
        val h = radius * 2 + 6 * d + labelSize + 8 * d
        val cx = w / 2; val cy = radius + 3 * d
        val anchor = cy / h
        cache[key]?.let { return it to anchor }

        val bmp = Bitmap.createBitmap(w.toInt(), h.toInt(), Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        // shadow-ish ring, white border, colored badge
        c.drawCircle(cx, cy + 1.5f * d, radius + 2f * d, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x55000000 })
        c.drawCircle(cx, cy, radius + 2f * d, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE })
        c.drawCircle(cx, cy, radius, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = icon.color })
        // emoji
        val emoji = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = radius * 1.1f; textAlign = Paint.Align.CENTER }
        val fm = emoji.fontMetrics
        c.drawText(icon.emoji, cx, cy - (fm.ascent + fm.descent) / 2, emoji)
        // name with white halo
        val ty = cy + radius + 4 * d + labelSize
        c.drawText(name, cx, ty, Paint(label).apply {
            style = Paint.Style.STROKE; strokeWidth = 4f * d; color = Color.WHITE
        })
        c.drawText(name, cx, ty, Paint(label).apply { color = 0xFF212121.toInt() })

        val dr = BitmapDrawable(ctx.resources, bmp)
        cache[key] = dr
        return dr to anchor
    }

    /** Colored pill with white text, used to label each curb on the map ("Wed 8:30–10 AM"). */
    fun label(ctx: Context, text: String, color: Int): Drawable {
        val d = ctx.resources.displayMetrics.density
        val key = "label|$text|$color|$d"
        cache[key]?.let { return it }
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 12f * d; typeface = Typeface.DEFAULT_BOLD; this.color = Color.WHITE; textAlign = Paint.Align.CENTER
        }
        val w = p.measureText(text) + 16 * d; val h = 22 * d
        val bmp = Bitmap.createBitmap(w.toInt(), h.toInt(), Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val r = android.graphics.RectF(1f, 1f, w - 1, h - 1)
        c.drawRoundRect(r, h / 2, h / 2, Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = Color.WHITE })
        val inner = android.graphics.RectF(2.5f * d, 2.5f * d, w - 2.5f * d, h - 2.5f * d)
        c.drawRoundRect(inner, h / 2, h / 2, Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color })
        val fm = p.fontMetrics
        c.drawText(text, w / 2, h / 2 - (fm.ascent + fm.descent) / 2, p)
        return BitmapDrawable(ctx.resources, bmp).also { cache[key] = it }
    }

    /** Gold star marking a searched address. */
    fun star(ctx: Context): Drawable {
        val d = ctx.resources.displayMetrics.density
        cache["star|$d"]?.let { return it }
        val s = (36 * d).toInt()
        val bmp = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val path = android.graphics.Path()
        val cx = s / 2f; val cy = s / 2f + 1 * d
        val outer = s / 2f - 3 * d; val inner = outer * 0.45f
        for (i in 0 until 10) {
            val r = if (i % 2 == 0) outer else inner
            val a = Math.toRadians(-90.0 + i * 36.0)
            val x = cx + (r * Math.cos(a)).toFloat(); val y = cy + (r * Math.sin(a)).toFloat()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        c.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x66000000; style = Paint.Style.STROKE; strokeWidth = 5 * d })
        c.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 3.5f * d; strokeJoin = Paint.Join.ROUND })
        c.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFB300.toInt() })
        return BitmapDrawable(ctx.resources, bmp).also { cache["star|$d"] = it }
    }

    /** Google-style "you are here" blue dot. */
    fun blueDot(ctx: Context): Drawable {
        val d = ctx.resources.displayMetrics.density
        cache["blue|$d"]?.let { return it }
        val s = (30 * d).toInt()
        val bmp = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawCircle(s / 2f, s / 2f, s / 2f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x331A73E8 })
        c.drawCircle(s / 2f, s / 2f, 8 * d, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE })
        c.drawCircle(s / 2f, s / 2f, 6 * d, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF1A73E8.toInt() })
        return BitmapDrawable(ctx.resources, bmp).also { cache["blue|$d"] = it }
    }

    /** Small red dot used for tapped spots. */
    fun searchPin(ctx: Context): Drawable {
        val d = ctx.resources.displayMetrics.density
        cache["search|$d"]?.let { return it }
        val s = (28 * d).toInt()
        val bmp = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawCircle(s / 2f, s / 2f, s / 2f - 1, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE })
        c.drawCircle(s / 2f, s / 2f, s / 2f - 4 * d, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFD32F2F.toInt() })
        return BitmapDrawable(ctx.resources, bmp).also { cache["search|$d"] = it }
    }
}
