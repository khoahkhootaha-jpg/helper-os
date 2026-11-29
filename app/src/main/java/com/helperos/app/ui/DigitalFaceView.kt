package com.helperos.app.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import com.helperos.app.model.AssistantState
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

class DigitalFaceView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var state: AssistantState = AssistantState.IDLE
    private var audioLevel: Float = 0f
    private var phase: Float = 0f

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val eyePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val wavePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val arcRect = RectF()

    private val phaseAnimator = ValueAnimator.ofFloat(0f, (Math.PI * 2.0).toFloat()).apply {
        duration = 4200L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            phase = it.animatedValue as Float
            invalidate()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!phaseAnimator.isStarted) phaseAnimator.start()
    }

    override fun onDetachedFromWindow() {
        phaseAnimator.cancel()
        super.onDetachedFromWindow()
    }

    fun setState(newState: AssistantState) {
        if (state != newState) {
            state = newState
            invalidate()
        }
    }

    fun setAudioLevel(level: Float) {
        audioLevel = level.coerceIn(0f, 1f)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width * 0.5f
        val cy = height * 0.5f
        val radius = min(width, height) * 0.34f
        if (radius <= 0f) return

        val accent = stateAccentColor()
        val pulse = when (state) {
            AssistantState.IDLE -> 1.0f + 0.03f * sin(phase)
            AssistantState.LISTENING -> 1.03f + audioLevel * 0.16f + 0.03f * sin(phase * 3f)
            AssistantState.THINKING -> 1.0f + 0.06f * sin(phase * 4f)
            AssistantState.SPEAKING -> 1.04f + 0.08f * kotlin.math.abs(sin(phase * 5f))
            AssistantState.ERROR -> 1.0f + 0.04f * sin(phase * 6f)
        }

        // Ambient radial glow behind the face
        glowPaint.shader = RadialGradient(
            cx,
            cy,
            radius * 1.48f * pulse,
            intArrayOf(withAlpha(accent, 78), withAlpha(accent, 18), Color.TRANSPARENT),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, radius * 1.48f * pulse, glowPaint)

        // Outer orbital arcs
        val outerR = radius * 1.14f * pulse
        arcRect.set(cx - outerR, cy - outerR, cx + outerR, cy + outerR)
        ringPaint.color = withAlpha(accent, 95)
        ringPaint.strokeWidth = 3f
        val spinDeg = Math.toDegrees(phase.toDouble()).toFloat() *
            if (state == AssistantState.THINKING) 2.4f else 0.8f
        canvas.drawArc(arcRect, spinDeg, 108f, false, ringPaint)
        canvas.drawArc(arcRect, spinDeg + 180f, 108f, false, ringPaint)

        // Inner bezel ring
        val innerR = radius * 0.94f * pulse
        ringPaint.color = accent
        ringPaint.strokeWidth = 4.5f
        canvas.drawCircle(cx, cy, innerR, ringPaint)

        // Dark obsidian iris cavity
        corePaint.color = Color.parseColor("#0A1220")
        canvas.drawCircle(cx, cy, innerR * 0.92f, corePaint)

        // Expressive minimalist AI optics (dual eyes + reactive voice bar)
        val eyeOffsetX = radius * 0.30f
        val eyeOffsetY = -radius * 0.12f
        val blink = if (state == AssistantState.IDLE && sin(phase * 0.5f) > 0.96f) 0.25f else 1f
        val eyeWidth = radius * 0.16f
        val eyeHeight = when (state) {
            AssistantState.THINKING -> radius * 0.07f
            AssistantState.ERROR -> radius * 0.06f
            else -> radius * 0.14f * blink
        }
        eyePaint.color = accent
        val leftEye = RectF(
            cx - eyeOffsetX - eyeWidth,
            cy + eyeOffsetY - eyeHeight,
            cx - eyeOffsetX + eyeWidth,
            cy + eyeOffsetY + eyeHeight
        )
        val rightEye = RectF(
            cx + eyeOffsetX - eyeWidth,
            cy + eyeOffsetY - eyeHeight,
            cx + eyeOffsetX + eyeWidth,
            cy + eyeOffsetY + eyeHeight
        )
        canvas.drawRoundRect(leftEye, eyeHeight, eyeHeight, eyePaint)
        canvas.drawRoundRect(rightEye, eyeHeight, eyeHeight, eyePaint)

        // Voice waveform spectrum along lower iris
        wavePaint.color = accent
        wavePaint.strokeWidth = 4.5f
        val barCount = 9
        val spacing = (radius * 0.95f) / barCount
        val baseY = cy + radius * 0.27f
        for (i in 0 until barCount) {
            val offset = (i - barCount / 2) * spacing
            val energy = when (state) {
                AssistantState.LISTENING -> (0.28f + audioLevel * 0.95f) * kotlin.math.abs(sin(phase * 4f + i * 0.7f))
                AssistantState.SPEAKING -> 0.45f * kotlin.math.abs(sin(phase * 6f + i * 0.85f)) + 0.18f
                AssistantState.THINKING -> 0.25f * kotlin.math.abs(cos(phase * 5f + i * 0.6f)) + 0.08f
                AssistantState.ERROR -> 0.12f
                AssistantState.IDLE -> 0.07f
            }
            val halfH = radius * 0.20f * energy
            canvas.drawLine(cx + offset, baseY - halfH, cx + offset, baseY + halfH, wavePaint)
        }
    }

    private fun stateAccentColor(): Int = when (state) {
        AssistantState.IDLE -> Color.parseColor("#22D3EE")
        AssistantState.LISTENING -> Color.parseColor("#38BDF8")
        AssistantState.THINKING -> Color.parseColor("#F59E0B")
        AssistantState.SPEAKING -> Color.parseColor("#34D399")
        AssistantState.ERROR -> Color.parseColor("#F43F5E")
    }

    private fun withAlpha(color: Int, alpha: Int): Int {
        return Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))
    }
}
