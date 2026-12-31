package com.kurogane.dividend.ui.screens

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.sp
import com.kurogane.dividend.ui.theme.*
import java.text.NumberFormat

private data class OdometerGlyph(val character: Char, val layout: TextLayoutResult)

private const val ODOMETER_STEP_COUNT = 8
private const val ODOMETER_STEP_INTERVAL_MS = 38f
private const val ODOMETER_TRANSITION_DURATION_MS = 49f
private const val ODOMETER_ANIMATION_DURATION_MS =
    ODOMETER_STEP_COUNT * ODOMETER_STEP_INTERVAL_MS + ODOMETER_TRANSITION_DURATION_MS

@Composable
internal fun OdometerAmount(
    targetValue: Long,
    animate: Boolean = true,
    numberFormat: NumberFormat,
    modifier: Modifier = Modifier
) {
    val targetNumber = numberFormat.format(targetValue)
    val textMeasurer = rememberTextMeasurer()
    val textStyle = TextStyle(
        fontSize = AppTextSize.hero,
        fontWeight = FontWeight.ExtraBold,
        color = OnSurface,
        fontFamily = AppNumericFontFamily,
        fontFeatureSettings = "\"tnum\" 1, \"kern\" 1, \"palt\" 1",
        letterSpacing = (-0.5).sp
    )
    val glyphs = remember(targetNumber, textStyle, textMeasurer) {
        targetNumber.map { character ->
            OdometerGlyph(
                character = character,
                layout = textMeasurer.measure(
                    text = AnnotatedString(character.toString()),
                    style = textStyle,
                    softWrap = false,
                    maxLines = 1
                )
            )
        }
    }
    val digitLayouts = remember(textStyle, textMeasurer) {
        (0..9).map { digit ->
            textMeasurer.measure(
                text = AnnotatedString(digit.toString()),
                style = textStyle,
                softWrap = false,
                maxLines = 1
            )
        }
    }
    val numberWidthPx = glyphs.sumOf { it.layout.size.width }
    val numberHeightPx = glyphs.maxOfOrNull { it.layout.size.height } ?: 0
    val density = LocalDensity.current
    val numberWidth = with(density) { numberWidthPx.toDp() }
    val numberHeight = with(density) { numberHeightPx.toDp() }
    val elapsedMillis = remember { mutableFloatStateOf(0f) }

    LaunchedEffect(animate, targetValue) {
        if (!animate) {
            elapsedMillis.floatValue = ODOMETER_ANIMATION_DURATION_MS
            return@LaunchedEffect
        }

        elapsedMillis.floatValue = 0f
        val animationStartNanos = withFrameNanos { it }
        do {
            val frameNanos = withFrameNanos { it }
            val elapsed = (frameNanos - animationStartNanos) / 1_000_000f
            elapsedMillis.floatValue = elapsed.coerceAtMost(ODOMETER_ANIMATION_DURATION_MS)
        } while (elapsed < ODOMETER_ANIMATION_DURATION_MS)
    }

    Row(
        modifier = modifier.clearAndSetSemantics {
            contentDescription = "¥${numberFormat.format(targetValue)}"
        },
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = "¥", style = textStyle)
        Canvas(modifier = Modifier.size(width = numberWidth, height = numberHeight)) {
            val elapsed = elapsedMillis.floatValue
            var x = 0f

            glyphs.forEach { glyph ->
                if (!animate || elapsed >= ODOMETER_ANIMATION_DURATION_MS || !glyph.character.isDigit()) {
                    drawText(glyph.layout, topLeft = Offset(x, 0f))
                } else {
                    val finalDigit = glyph.character.digitToInt()
                    for (step in 0..ODOMETER_STEP_COUNT) {
                        val enterStart = step * ODOMETER_STEP_INTERVAL_MS
                        val exitStart = (step + 1) * ODOMETER_STEP_INTERVAL_MS

                        if (step > 0 && elapsed < enterStart) continue
                        if (step < ODOMETER_STEP_COUNT && elapsed >= exitStart + ODOMETER_TRANSITION_DURATION_MS) continue

                        val enterProgress = if (step == 0) {
                            1f
                        } else {
                            ((elapsed - enterStart) / ODOMETER_TRANSITION_DURATION_MS).coerceIn(0f, 1f)
                        }
                        val exitProgress = if (step == ODOMETER_STEP_COUNT) {
                            0f
                        } else {
                            ((elapsed - exitStart) / ODOMETER_TRANSITION_DURATION_MS).coerceIn(0f, 1f)
                        }
                        val enterAlpha = if (step == 0) 1f else FastOutSlowInEasing.transform(enterProgress)
                        val exitAlpha = if (step == ODOMETER_STEP_COUNT) 1f else 1f - FastOutSlowInEasing.transform(exitProgress)
                        val enterOffset = if (step == 0) 0f else size.height * (1f - LinearOutSlowInEasing.transform(enterProgress))
                        val exitOffset = if (step == ODOMETER_STEP_COUNT) 0f else -size.height * LinearOutSlowInEasing.transform(exitProgress)
                        val digit = (finalDigit + 2 + step) % 10
                        drawText(
                            textLayoutResult = digitLayouts[digit],
                            topLeft = Offset(x, enterOffset + exitOffset),
                            alpha = enterAlpha * exitAlpha
                        )
                    }
                }

                x += glyph.layout.size.width
            }
        }
    }
}
