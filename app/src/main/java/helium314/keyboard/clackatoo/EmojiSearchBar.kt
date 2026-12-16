// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.clackatoo

import android.graphics.Canvas
import android.graphics.Paint
import helium314.keyboard.keyboard.Key
import helium314.keyboard.keyboard.KeyboardTypeface
import helium314.keyboard.keyboard.KeyboardView
import helium314.keyboard.keyboard.internal.KeyDrawParams
import helium314.keyboard.latin.R
import helium314.keyboard.latin.common.ColorType
import helium314.keyboard.latin.common.Colors
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.TypefaceUtils

/**
 * The emoji keyboard's search key as a search bar: the magnifier at the left and "Search emoji" next to it, like an
 * empty text field. A key too narrow for the text (a bottom row the user laid out) stays the plain magnifier key.
 * Icon and text take the colours and the text size of the other function keys, so this is no new text surface.
 */
object EmojiSearchBar {
    private const val PADDING_DP = 12
    private const val GAP_DP = 8

    /**
     * The colour of the search panel above the keyboard: the keyboard's background, solid. The glass keyboard's
     * background is a clear tint, and text never sits on clear glass.
     */
    @JvmStatic
    fun panelColor(colors: Colors): Int = colors.get(ColorType.MAIN_BACKGROUND) or 0xFF000000.toInt()

    /** Draws the bar on [key] of [view] and returns true, or returns false when the text does not fit. */
    @JvmStatic
    fun draw(view: KeyboardView, key: Key, canvas: Canvas, paint: Paint, params: KeyDrawParams, fontScale: Float): Boolean {
        val icon = view.keyboard?.let { key.getIcon(it.mIconsSet, params.mAnimAlpha) } ?: return false
        val text = view.resources.getString(R.string.emoji_search_title)
        val density = view.resources.displayMetrics.density
        val padding = PADDING_DP * density
        val iconSize = minOf(icon.intrinsicHeight, key.height)
        val textX = padding + icon.intrinsicWidth + GAP_DP * density
        paint.typeface = KeyboardTypeface.resolve(text, params.mTypeface)
        paint.textSize = params.mLabelSize * fontScale
        paint.textScaleX = 1f
        if (textX + TypefaceUtils.getStringWidth(text, paint) + padding > key.drawWidth) return false

        val colors = Settings.getValues().mColors
        colors.setColor(icon, ColorType.KEY_ICON)
        val iconY = (key.height - iconSize) / 2
        canvas.translate(padding, iconY.toFloat())
        icon.setBounds(0, 0, icon.intrinsicWidth, iconSize)
        icon.draw(canvas)
        canvas.translate(-padding, -iconY.toFloat())

        paint.textAlign = Paint.Align.LEFT
        paint.color = colors.get(ColorType.FUNCTIONAL_KEY_TEXT)
        paint.clearShadowLayer()
        val baseline = key.height / 2f + TypefaceUtils.getReferenceCharHeight(paint) / 2f
        canvas.drawText(text, textX, baseline, paint)
        return true
    }
}
