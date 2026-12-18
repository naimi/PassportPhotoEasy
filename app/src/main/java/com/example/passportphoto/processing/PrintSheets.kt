package com.example.passportphoto.processing

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AColor
import android.graphics.Paint
import android.graphics.RectF
import com.example.passportphoto.model.PhotoSpec
import kotlin.math.roundToInt

// 4 × 6 in print sheet, landscape, at 300 DPI = 1800 × 1200 px. The 3:2 shape fills 4×6 paper exactly,
// so kiosks and photo labs print each photo at exactly 2 × 2 in.
// 2-up (default): photos sit ≥ 0.75 in from every edge so borderless-print cropping can't touch them.
// 4-up: a 2 × 2 grid fills the full 4 in height, so the top and bottom edges may lose ~1 mm to that cropping.
/** 4 × 6 in sheet for any size: 2 × 2 in keeps its 2-up/4-up layouts, other sizes get the most copies that fit. */
fun renderPrintSheet(c: Bitmap, spec: PhotoSpec, fourUp: Boolean = false): Bitmap =
    if (spec.widthMm == spec.heightMm) renderPrintSheet(c, fourUp) else renderGridSheet(c, spec)

/** How many copies of this size fit on a 4 × 6 in sheet (see renderGridSheet). */
fun copiesPerSheet(spec: PhotoSpec): Int {
    if (spec.widthMm == spec.heightMm) return 2
    val g = gridFor(spec); return g.first * g.second
}

// Columns and rows on a landscape 6 × 4 in sheet at 300 DPI, ≥ 0.15 in from the edges (borderless prints lose ~1 mm)
// and 0.1 in between photos for cutting.
private fun gridFor(spec: PhotoSpec): Pair<Int, Int> {
    val dpi = 300f; val pw = spec.widthMm / 25.4f * dpi; val ph = spec.heightMm / 25.4f * dpi
    val margin = 0.15f * dpi; val gap = 0.1f * dpi
    val cols = ((6 * dpi - 2 * margin + gap) / (pw + gap)).toInt().coerceAtLeast(1)
    val rows = ((4 * dpi - 2 * margin + gap) / (ph + gap)).toInt().coerceAtLeast(1)
    return cols to rows
}

fun renderGridSheet(c: Bitmap, spec: PhotoSpec): Bitmap {
    val dpi = 300f
    val sheet = Bitmap.createBitmap((6 * dpi).roundToInt(), (4 * dpi).roundToInt(), Bitmap.Config.ARGB_8888)
    val cv = Canvas(sheet); cv.drawColor(AColor.WHITE)
    val pw = spec.widthMm / 25.4f * dpi; val ph = spec.heightMm / 25.4f * dpi; val gap = 0.1f * dpi
    val (cols, rows) = gridFor(spec)
    val left = (sheet.width - (cols * pw + (cols - 1) * gap)) / 2; val top = (sheet.height - (rows * ph + (rows - 1) * gap)) / 2
    val img = Bitmap.createScaledBitmap(c, pw.roundToInt(), ph.roundToInt(), true)
    val mark = Paint().apply { color = AColor.LTGRAY; strokeWidth = 2f }
    for (r in 0 until rows) for (col in 0 until cols) {
        val x = left + col * (pw + gap); val y = top + r * (ph + gap)
        cv.drawBitmap(img, null, RectF(x, y, x + pw, y + ph), Paint(Paint.FILTER_BITMAP_FLAG))
        // Thin outline just outside each photo to cut along (the photos' own background is often white too).
        cv.drawRect(RectF(x - 2f, y - 2f, x + pw + 2f, y + ph + 2f), mark.apply { style = Paint.Style.STROKE })
    }
    return sheet
}

fun renderPrintSheet(c: Bitmap, fourUp: Boolean = false): Bitmap {
    val dpi = 300f
    val sheet = Bitmap.createBitmap((6 * dpi).roundToInt(), (4 * dpi).roundToInt(), Bitmap.Config.ARGB_8888)
    val cv = Canvas(sheet)
    cv.drawColor(AColor.WHITE)
    val photo = 2 * dpi; val gap = 0.5f * dpi
    val left = (sheet.width - 2 * photo - gap) / 2; val top = (sheet.height - photo) / 2
    val img = if (c.width != photo.roundToInt()) Bitmap.createScaledBitmap(c, photo.roundToInt(), photo.roundToInt(), true) else c
    val mark = Paint().apply { color = AColor.GRAY; strokeWidth = 2f }
    val inset = 0.06f * dpi; val len = 0.15f * dpi
    if (fourUp) {
        val guide = Paint().apply { color = AColor.LTGRAY; strokeWidth = 2f }
        for (col in 0..1) {
            val x0 = left + col * (photo + gap); val x1 = x0 + photo
            for (row in 0..1) cv.drawBitmap(img, null, RectF(x0, row * photo, x1, (row + 1) * photo), Paint(Paint.FILTER_BITMAP_FLAG))
            // Photos touch the top and bottom of the paper, so the side cut lines run full height just outside each column.
            cv.drawLine(x0 - 2f, 0f, x0 - 2f, sheet.height.toFloat(), guide)
            cv.drawLine(x1 + 2f, 0f, x1 + 2f, sheet.height.toFloat(), guide)
            // Ticks either side of the column mark where the two stacked photos meet.
            cv.drawLine(x0 - inset - len, photo, x0 - inset, photo, mark)
            cv.drawLine(x1 + inset, photo, x1 + inset + len, photo, mark)
        }
        return sheet
    }
    for (i in 0..1) {
        val r = RectF(left + i * (photo + gap), top, left + i * (photo + gap) + photo, top + photo)
        cv.drawBitmap(img, null, r, Paint(Paint.FILTER_BITMAP_FLAG))
        // Cut marks sit just outside each corner so they never print on the photo itself.
        for ((cx, sx) in listOf(r.left to -1, r.right to 1)) for ((cy, sy) in listOf(r.top to -1, r.bottom to 1)) {
            cv.drawLine(cx + sx * inset, cy, cx + sx * (inset + len), cy, mark)
            cv.drawLine(cx, cy + sy * inset, cx, cy + sy * (inset + len), mark)
        }
    }
    val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = AColor.GRAY; textSize = 0.1f * dpi; textAlign = Paint.Align.CENTER }
    cv.drawText("Each photo is 2 × 2 in. Order or print as a 4 × 6 in photo, then cut along the marks.", sheet.width / 2f, sheet.height - 0.4f * dpi, txt)
    return sheet
}
