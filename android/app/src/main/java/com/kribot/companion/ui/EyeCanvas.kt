package com.kribot.companion.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.unit.dp
import com.kribot.companion.domain.ConnectionState
import com.kribot.companion.domain.Expression
import kotlinx.coroutines.delay
import kotlin.random.Random

private data class EyePose(
    val leftHeightScale: Float = 1.0f,
    val rightHeightScale: Float = 1.0f,
    val widthScale: Float = 1.0f,
    val cornerScale: Float = 1.0f,
    val leftOffsetY: Float = 0f,
    val rightOffsetY: Float = 0f,
    val browTiltLeft: Float = 0f,   // positive = inner lower (angry), negative = inner higher (sad/worried)
    val browTiltRight: Float = 0f,
    val happyCurve: Float = 0f,     // bottom crescent cut for happy/excited
    val pupilOffsetX: Float = 0f,
    val pupilOffsetY: Float = 0f,
    val isQuestion: Boolean = false
)

private fun poseForExpression(expr: Expression, connected: Boolean): EyePose {
    if (!connected) {
        return EyePose(
            leftHeightScale = 0.28f,
            rightHeightScale = 0.28f,
            widthScale = 0.95f,
            leftOffsetY = 6f,
            rightOffsetY = 6f
        )
    }
    return when (expr) {
        Expression.NEUTRAL -> EyePose()
        Expression.HAPPY -> EyePose(
            leftHeightScale = 0.85f,
            rightHeightScale = 0.85f,
            happyCurve = 1.0f
        )
        Expression.EXCITED -> EyePose(
            leftHeightScale = 1.12f,
            rightHeightScale = 1.12f,
            widthScale = 1.08f,
            happyCurve = 0.7f,
            leftOffsetY = -4f,
            rightOffsetY = -4f
        )
        Expression.CURIOUS -> EyePose(
            leftHeightScale = 1.08f,
            rightHeightScale = 0.84f,
            leftOffsetY = -4f,
            rightOffsetY = 3f,
            pupilOffsetX = 4f,
            isQuestion = true
        )
        Expression.SAD -> EyePose(
            leftHeightScale = 0.72f,
            rightHeightScale = 0.72f,
            leftOffsetY = 8f,
            rightOffsetY = 8f,
            browTiltLeft = -14f,
            browTiltRight = -14f
        )
        Expression.ANGRY -> EyePose(
            leftHeightScale = 0.78f,
            rightHeightScale = 0.78f,
            browTiltLeft = 18f,
            browTiltRight = 18f
        )
        Expression.CONFUSED -> EyePose(
            leftHeightScale = 0.95f,
            rightHeightScale = 0.65f,
            leftOffsetY = -3f,
            rightOffsetY = 5f,
            browTiltLeft = -8f,
            browTiltRight = 10f
        )
        Expression.SLEEPY -> EyePose(
            leftHeightScale = 0.25f,
            rightHeightScale = 0.25f,
            widthScale = 1.05f,
            leftOffsetY = 8f,
            rightOffsetY = 8f
        )
        Expression.SURPRISED -> EyePose(
            leftHeightScale = 1.24f,
            rightHeightScale = 1.24f,
            widthScale = 1.12f,
            cornerScale = 1.3f,
            leftOffsetY = -6f,
            rightOffsetY = -6f
        )
        Expression.WORRIED -> EyePose(
            leftHeightScale = 0.88f,
            rightHeightScale = 0.88f,
            browTiltLeft = -16f,
            browTiltRight = -16f,
            pupilOffsetY = 4f
        )
        Expression.LISTENING -> EyePose(
            leftHeightScale = 1.05f,
            rightHeightScale = 1.05f,
            widthScale = 1.04f,
            pupilOffsetY = -3f
        )
        Expression.THINKING -> EyePose(
            leftHeightScale = 0.80f,
            rightHeightScale = 0.96f,
            pupilOffsetX = 9f,
            pupilOffsetY = -8f
        )
    }
}

@Composable
fun EyeCanvas(
    expression: Expression,
    connectionState: ConnectionState,
    modifier: Modifier = Modifier
) {
    val connected = connectionState == ConnectionState.CONNECTED
    val targetPose = remember(expression, connected) { poseForExpression(expression, connected) }

    var isBlinking by remember { mutableStateOf(false) }
    var gazeX by remember { mutableFloatStateOf(0f) }
    var gazeY by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(connected) {
        val rng = Random(1337)
        while (true) {
            delay(rng.nextLong(2200L, 4800L))
            if (connected) {
                isBlinking = true
                delay(120L)
                isBlinking = false
                gazeX = (rng.nextFloat() - 0.5f) * 8f
                gazeY = (rng.nextFloat() - 0.5f) * 4f
            } else {
                delay(1000L)
            }
        }
    }

    val blinkFactor by animateFloatAsState(
        targetValue = if (isBlinking) 0.08f else 1.0f,
        animationSpec = tween(durationMillis = 85),
        label = "blink"
    )
    val animSpec = tween<Float>(durationMillis = 220, easing = FastOutSlowInEasing)

    val leftH by animateFloatAsState(targetPose.leftHeightScale, animSpec, label = "leftH")
    val rightH by animateFloatAsState(targetPose.rightHeightScale, animSpec, label = "rightH")
    val widthS by animateFloatAsState(targetPose.widthScale, animSpec, label = "widthS")
    val leftY by animateFloatAsState(targetPose.leftOffsetY, animSpec, label = "leftY")
    val rightY by animateFloatAsState(targetPose.rightOffsetY, animSpec, label = "rightY")
    val tiltL by animateFloatAsState(targetPose.browTiltLeft, animSpec, label = "tiltL")
    val tiltR by animateFloatAsState(targetPose.browTiltRight, animSpec, label = "tiltR")
    val happy by animateFloatAsState(targetPose.happyCurve, animSpec, label = "happy")
    val gx by animateFloatAsState(targetPose.pupilOffsetX + gazeX, animSpec, label = "gx")
    val gy by animateFloatAsState(targetPose.pupilOffsetY + gazeY, animSpec, label = "gy")

    val eyeColor = if (connected) Color(0xFFB8F4FF) else Color(0xFF4F7A82)

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(320f / 240f)
            .clip(RoundedCornerShape(14.dp))
            .background(Color.Black)
    ) {
        // Logical 320x240 display surface matching physical ILI9341 TFT
        val sx = size.width / 320f
        val sy = size.height / 240f
        drawRect(Color.Black)
        scale(scaleX = sx, scaleY = sy, pivot = Offset.Zero) {
            val baseW = 72f * widthS
            val baseH = 86f
            val corner = 22f * targetPose.cornerScale

            drawSingleEye(
                centerX = 102f + gx,
                centerY = 120f + leftY + gy,
                width = baseW,
                height = (baseH * leftH * blinkFactor).coerceAtLeast(6f),
                corner = corner,
                color = eyeColor,
                browTilt = tiltL,
                isLeft = true,
                happyCurve = happy
            )

            drawSingleEye(
                centerX = 218f + gx,
                centerY = 120f + rightY + gy,
                width = baseW,
                height = (baseH * rightH * blinkFactor).coerceAtLeast(6f),
                corner = corner,
                color = eyeColor,
                browTilt = tiltR,
                isLeft = false,
                happyCurve = happy
            )
        }
    }
}

private fun DrawScope.drawSingleEye(
    centerX: Float,
    centerY: Float,
    width: Float,
    height: Float,
    corner: Float,
    color: Color,
    browTilt: Float,
    isLeft: Boolean,
    happyCurve: Float
) {
    val left = centerX - width / 2f
    val top = centerY - height / 2f
    val r = corner.coerceAtMost(minOf(width, height) / 2f)

    drawRoundRect(
        color = color,
        topLeft = Offset(left, top),
        size = Size(width, height),
        cornerRadius = CornerRadius(r, r)
    )

    // Subtle specular highlight inside eye
    if (height > 26f) {
        drawCircle(
            color = Color.White.copy(alpha = 0.55f),
            radius = 5.5f,
            center = Offset(left + width * 0.28f, top + height * 0.25f)
        )
    }

    // Angled upper eyelid mask for angry/sad/worried expressions
    if (kotlin.math.abs(browTilt) > 0.5f && height > 18f) {
        val path = Path().apply {
            if (isLeft) {
                moveTo(left - 2f, top - 2f)
                lineTo(left + width + 2f, top - 2f)
                lineTo(left + width + 2f, top + (browTilt.coerceAtLeast(0f)))
                lineTo(left - 2f, top + ((-browTilt).coerceAtLeast(0f)))
                close()
            } else {
                moveTo(left - 2f, top - 2f)
                lineTo(left + width + 2f, top - 2f)
                lineTo(left + width + 2f, top + ((-browTilt).coerceAtLeast(0f)))
                lineTo(left - 2f, top + (browTilt.coerceAtLeast(0f)))
                close()
            }
        }
        drawPath(path = path, color = Color.Black)
    }

    // Happy crescent cutout at bottom
    if (happyCurve > 0.1f && height > 22f) {
        val cutRadius = width * 0.58f
        drawCircle(
            color = Color.Black,
            radius = cutRadius,
            center = Offset(centerX, top + height + cutRadius * (0.72f - 0.16f * happyCurve))
        )
    }
}
