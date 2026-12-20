package com.slyd.companion.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.slyd.companion.R
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

private val ObsidianBg = Color(0xFF0D0D0F)

/**
 * Clips a composable into either the upper or lower half along a ~10° upward diagonal slash
 * matching the SLYD wordmark's signature cut.
 */
class DiagonalSliceShape(
    private val isTopHalf: Boolean,
    private val angleDegrees: Float = 10f
) : Shape {
    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density
    ): Outline {
        val slope = tan(Math.toRadians(angleDegrees.toDouble())).toFloat()
        val halfRise = (size.width * 0.5f) * slope
        val midY = size.height * 0.5f
        val leftY = midY + halfRise
        val rightY = midY - halfRise

        val path = Path().apply {
            if (isTopHalf) {
                moveTo(0f, 0f)
                lineTo(size.width, 0f)
                lineTo(size.width, rightY)
                lineTo(0f, leftY)
                close()
            } else {
                moveTo(0f, leftY)
                lineTo(size.width, rightY)
                lineTo(size.width, size.height)
                lineTo(0f, size.height)
                close()
            }
        }
        return Outline.Generic(path)
    }
}

@Composable
fun MicroDotGrid(
    modifier: Modifier = Modifier,
    dotColor: Color = Color.White.copy(alpha = 0.035f),
    spacingDp: Float = 18f,
    radiusDp: Float = 1f
) {
    Canvas(modifier = modifier) {
        val spacingPx = spacingDp * density
        val radiusPx = radiusDp * density
        var y = spacingPx * 0.5f
        while (y < size.height) {
            var x = spacingPx * 0.5f
            while (x < size.width) {
                drawCircle(
                    color = dotColor,
                    radius = radiusPx,
                    center = Offset(x, y)
                )
                x += spacingPx
            }
            y += spacingPx
        }
    }
}

@Composable
fun SlydIntroScreen(
    enableIntroAnimation: Boolean = true,
    onAnimationFinished: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (!enableIntroAnimation) {
        LaunchedEffect(Unit) {
            onAnimationFinished()
        }
        return
    }

    val slideProgress = remember { Animatable(0f) }
    val logoAlpha = remember { Animatable(0f) }
    val settleScale = remember { Animatable(1.02f) }
    val overlayAlpha = remember { Animatable(1f) }

    LaunchedEffect(Unit) {
        // Phase 1 (0-500ms): Slide halves along ~10° slash vector & fade 0% -> 100%
        val slideJob = launch {
            slideProgress.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = 500, easing = FastOutSlowInEasing)
            )
        }
        val fadeJob = launch {
            logoAlpha.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = 420, easing = FastOutSlowInEasing)
            )
        }
        slideJob.join()
        fadeJob.join()

        // Phase 2 (500-620ms): Hold steady with subtle 1.02 -> 1.0 scale settle
        settleScale.animateTo(
            targetValue = 1.0f,
            animationSpec = tween(durationMillis = 120, easing = FastOutSlowInEasing)
        )

        // Phase 3 (620-800ms): Fade overlay out 100% -> 0%
        overlayAlpha.animateTo(
            targetValue = 0f,
            animationSpec = tween(durationMillis = 180, easing = LinearEasing)
        )
        delay(10)
        onAnimationFinished()
    }

    val density = LocalDensity.current
    val travelPx = with(density) { 46.dp.toPx() }
    val rad = Math.toRadians(10.0)
    val vx = cos(rad).toFloat()
    val vy = sin(rad).toFloat()
    val remaining = 1f - slideProgress.value

    Box(
        modifier = modifier
            .fillMaxSize()
            .alpha(overlayAlpha.value)
            .background(ObsidianBg),
        contentAlignment = Alignment.Center
    ) {
        MicroDotGrid(modifier = Modifier.fillMaxSize())

        Box(
            modifier = Modifier
                .width(200.dp)
                .graphicsLayer {
                    scaleX = settleScale.value
                    scaleY = settleScale.value
                    alpha = logoAlpha.value
                },
            contentAlignment = Alignment.Center
        ) {
            // Top half slides from bottom-left along the 10° slash vector
            Image(
                painter = painterResource(id = R.drawable.slyd_logo),
                contentDescription = "SLYD",
                colorFilter = ColorFilter.tint(Color.White),
                contentScale = ContentScale.FillWidth,
                modifier = Modifier
                    .width(200.dp)
                    .graphicsLayer {
                        translationX = -travelPx * vx * remaining
                        translationY = travelPx * vy * remaining
                    }
                    .clip(DiagonalSliceShape(isTopHalf = true))
            )

            // Bottom half slides from top-right along the 10° slash vector
            Image(
                painter = painterResource(id = R.drawable.slyd_logo),
                contentDescription = null,
                colorFilter = ColorFilter.tint(Color.White),
                contentScale = ContentScale.FillWidth,
                modifier = Modifier
                    .width(200.dp)
                    .graphicsLayer {
                        translationX = travelPx * vx * remaining
                        translationY = -travelPx * vy * remaining
                    }
                    .clip(DiagonalSliceShape(isTopHalf = false))
            )
        }
    }
}

@Preview(showBackground = true, widthDp = 390, heightDp = 844)
@Composable
private fun SlydIntroScreenPreview() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianBg),
        contentAlignment = Alignment.Center
    ) {
        MicroDotGrid(modifier = Modifier.fillMaxSize())
        Image(
            painter = painterResource(id = R.drawable.slyd_logo),
            contentDescription = "SLYD",
            colorFilter = ColorFilter.tint(Color.White),
            contentScale = ContentScale.FillWidth,
            modifier = Modifier.width(200.dp)
        )
    }
}
