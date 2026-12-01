/*
 * The contents of this file are subject to the Common Public Attribution License Version 1.0.
 * (the "License"); you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at:
 * https://github.com/Slion/Fulguris/blob/main/LICENSE.CPAL-1.0.
 * The License is based on the Mozilla Public License Version 1.1, but Sections 14 and 15 have been
 * added to cover use of software over a computer network and provide for limited attribution for
 * the Original Developer. In addition, Exhibit A has been modified to be consistent with Exhibit B.
 *
 * Software distributed under the License is distributed on an "AS IS" basis, WITHOUT WARRANTY OF
 * ANY KIND, either express or implied. See the License for the specific language governing rights
 * and limitations under the License.
 *
 * The Original Code is Fulguris.
 *
 * The Original Developer is the Initial Developer.
 * The Initial Developer of the Original Code is Stéphane Lenclud.
 *
 * All portions of the code written by Stéphane Lenclud are Copyright © 2020 Stéphane Lenclud.
 * All Rights Reserved.
 *
 * Forked from Fulguris into NeoDM (spec 019): re-packaged to
 * com.dreamsofts.neodm.fulguris.utils and ported from Java to Kotlin.
 * Only the two methods the favicon model uses are carried over
 * (createRoundedLetterImage, characterToColorHash); the vector-drawable
 * inset helper (ThemeUtils-bound) was not needed.
 */

package com.dreamsofts.neodm.fulguris.utils

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Typeface
import androidx.annotation.ColorInt
import androidx.core.content.ContextCompat
import com.dreamsofts.neodm.fulguris.R

object DrawableUtils {

    /**
     * Creates a rounded square of a certain color with
     * a character imprinted in white on it.
     *
     * @param character the character to write on the image.
     * @param width     the width of the final image.
     * @param height    the height of the final image.
     * @param color     the background color of the rounded square.
     * @return a valid bitmap of a rounded square with a character on it.
     */
    fun createRoundedLetterImage(
        character: Char,
        width: Int,
        height: Int,
        @ColorInt color: Int
    ): Bitmap {
        val image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(image)
        val paint = Paint()
        paint.color = color
        val boldText = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        paint.typeface = boldText
        paint.textSize = FileUtils.dpToPx(14f).toFloat()
        paint.isAntiAlias = true
        paint.textAlign = Paint.Align.CENTER
        paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_OVER)

        val radius = FileUtils.dpToPx(2f).toFloat()

        val outer = RectF(0f, 0f, canvas.width.toFloat(), canvas.height.toFloat())
        canvas.drawRoundRect(outer, radius, radius, paint)

        val xPos = (canvas.width / 2).toFloat()
        val yPos = (canvas.height / 2 - (paint.descent() + paint.ascent()) / 2)

        paint.color = Color.WHITE
        canvas.drawText(character.toString(), xPos, yPos, paint)

        return image
    }

    /**
     * Hashes a character to one of four colors:
     * blue, green, red, or orange.
     *
     * @param character the character to hash.
     * @param app       the application needed to get the color.
     * @return one of the above colors, or black something goes wrong.
     */
    /**
     * Hashes a character to one of four colors, supplied directly.
     * The [colors] array is blue, green, red, orange, in that order.
     */
    @ColorInt
    fun characterToColorHash(character: Char, colors: IntArray): Int {
        val smallHash = Character.getNumericValue(character) % 4
        return when (Math.abs(smallHash)) {
            0, 1, 2, 3 -> colors[Math.abs(smallHash)]
            else -> Color.BLACK
        }
    }

    @ColorInt
    fun characterToColorHash(character: Char, app: Application): Int {
        return characterToColorHash(
            character,
            intArrayOf(
                ContextCompat.getColor(app, R.color.bookmark_default_blue),
                ContextCompat.getColor(app, R.color.bookmark_default_green),
                ContextCompat.getColor(app, R.color.bookmark_default_red),
                ContextCompat.getColor(app, R.color.bookmark_default_orange)
            )
        )
    }
}
