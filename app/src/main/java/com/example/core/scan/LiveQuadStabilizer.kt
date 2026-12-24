package com.example.core.scan

import kotlin.math.hypot

/**
 * Bộ chống rung và ổn định khung 4 góc theo thời gian thực (thuần Kotlin).
 */
class LiveQuadStabilizer(
    val targetSteadyMs: Long = DEFAULT_TARGET_STEADY_MS,
    val cooldownMs: Long = DEFAULT_COOLDOWN_MS,
    val requiredSwitchFrames: Int = DEFAULT_REQUIRED_SWITCH_FRAMES
) {

    enum class StabilizerPhase {
        SEARCHING,
        ACQUIRING,
        LOCKED,
        HOLDING
    }

    data class StabilizedState(
        val phase: StabilizerPhase,
        val displayQuad: Quad?,
        val confidence: Float,
        val stabilityScore: Float,
        val shouldAutoCapture: Boolean,
        val isInCooldown: Boolean
    )

    private var currentQuad: Quad? = null
    private var currentConfidence: Float = 0f
    private var pendingSwitchQuad: Quad? = null
    private var pendingSwitchCount: Int = 0
    private var missedFrames: Int = 0
    private var steadyAccumMs: Long = 0L
    private var lastTimestampMs: Long = 0L
    private var cooldownUntilMs: Long = 0L
    private var phase: StabilizerPhase = StabilizerPhase.SEARCHING
    private var isMoving: Boolean = false

    fun update(
        detection: DetectionResult,
        nowMs: Long,
        autoCaptureEnabled: Boolean
    ): StabilizedState {
        val dt = if (lastTimestampMs == 0L) 0L else (nowMs - lastTimestampMs).coerceIn(0L, 250L)
        lastTimestampMs = nowMs
        val inCooldown = nowMs < cooldownUntilMs

        val shiftMag = hypot(detection.shiftX, detection.shiftY)
        isMoving = shiftMag > MOVING_SHIFT_THRESHOLD

        if (!detection.isConfident) {
            missedFrames++
            val maxHold = if (isMoving) HOLD_FRAMES_MOVING else HOLD_FRAMES_STATIC
            steadyAccumMs = (steadyAccumMs - dt * 2L).coerceAtLeast(0L)
            pendingSwitchQuad = null
            pendingSwitchCount = 0

            val existing = currentQuad
            return if (existing != null && missedFrames <= maxHold) {
                val predicted = if (isMoving) existing.translated(detection.shiftX, detection.shiftY) else existing
                currentQuad = predicted
                phase = StabilizerPhase.HOLDING
                StabilizedState(
                    phase = phase,
                    displayQuad = predicted,
                    confidence = currentConfidence * 0.9f,
                    stabilityScore = (steadyAccumMs.toFloat() / targetSteadyMs).coerceIn(0f, 1f),
                    shouldAutoCapture = false,
                    isInCooldown = inCooldown
                )
            } else {
                currentQuad = null
                currentConfidence = 0f
                steadyAccumMs = 0L
                phase = StabilizerPhase.SEARCHING
                StabilizedState(
                    phase = phase,
                    displayQuad = null,
                    confidence = 0f,
                    stabilityScore = 0f,
                    shouldAutoCapture = false,
                    isInCooldown = inCooldown
                )
            }
        }

        missedFrames = 0
        val existing = currentQuad
        if (existing == null) {
            currentQuad = detection.quad
            currentConfidence = detection.confidence
            steadyAccumMs = 0L
            pendingSwitchQuad = null
            pendingSwitchCount = 0
            phase = StabilizerPhase.ACQUIRING
            return StabilizedState(
                phase = phase,
                displayQuad = currentQuad,
                confidence = currentConfidence,
                stabilityScore = 0f,
                shouldAutoCapture = false,
                isInCooldown = inCooldown
            )
        }

        val predicted = if (isMoving) {
            existing.translated(detection.shiftX, detection.shiftY)
        } else {
            existing
        }

        val shiftFromPredicted = predicted.maxCornerShift(detection.quad)
        val avgShift = predicted.avgCornerShift(detection.quad)

        val isTargetSwitch = avgShift > SWITCH_AVG_THRESHOLD || shiftFromPredicted > SWITCH_MAX_THRESHOLD
        val neededFrames = if (detection.confidence >= STRONG_SWITCH_CONF && isMoving) {
            (requiredSwitchFrames - 1).coerceAtLeast(1)
        } else {
            requiredSwitchFrames
        }

        val updatedQuad: Quad
        if (isTargetSwitch) {
            val prevPending = pendingSwitchQuad
            if (prevPending != null && prevPending.avgCornerShift(detection.quad) < PENDING_MATCH_TOL) {
                pendingSwitchCount++
            } else {
                pendingSwitchCount = 1
            }
            pendingSwitchQuad = detection.quad

            if (pendingSwitchCount >= neededFrames) {
                updatedQuad = detection.quad
                pendingSwitchQuad = null
                pendingSwitchCount = 0
                steadyAccumMs = 0L
                phase = StabilizerPhase.ACQUIRING
            } else {
                updatedQuad = predicted
                steadyAccumMs = (steadyAccumMs - dt).coerceAtLeast(0L)
                phase = StabilizerPhase.HOLDING
            }
        } else {
            pendingSwitchQuad = null
            pendingSwitchCount = 0
            updatedQuad = smoothWithDeadbandAndClamp(predicted, detection.quad)
            currentConfidence = currentConfidence * 0.6f + detection.confidence * 0.4f

            val frameMotion = existing.maxCornerShift(updatedQuad)
            if (autoCaptureEnabled && !inCooldown && frameMotion <= STEADY_CORNER_TOL && !isMoving) {
                steadyAccumMs = (steadyAccumMs + dt).coerceAtMost(targetSteadyMs)
                phase = if (steadyAccumMs >= targetSteadyMs * 0.35f) {
                    StabilizerPhase.LOCKED
                } else {
                    StabilizerPhase.ACQUIRING
                }
            } else {
                if (inCooldown || !autoCaptureEnabled) {
                    steadyAccumMs = 0L
                } else {
                    steadyAccumMs = (steadyAccumMs - dt).coerceAtLeast(0L)
                }
                phase = if (frameMotion <= STEADY_CORNER_TOL * 1.4f) {
                    StabilizerPhase.LOCKED
                } else {
                    StabilizerPhase.ACQUIRING
                }
            }
        }

        currentQuad = updatedQuad
        val score = (steadyAccumMs.toFloat() / targetSteadyMs.toFloat()).coerceIn(0f, 1f)
        val shouldCapture = autoCaptureEnabled && !inCooldown && score >= 1f
        if (shouldCapture) {
            cooldownUntilMs = nowMs + cooldownMs
            steadyAccumMs = 0L
        }

        return StabilizedState(
            phase = phase,
            displayQuad = updatedQuad,
            confidence = currentConfidence,
            stabilityScore = if (inCooldown) 0f else score,
            shouldAutoCapture = shouldCapture,
            isInCooldown = inCooldown
        )
    }

    private fun smoothWithDeadbandAndClamp(predicted: Quad, target: Quad): Quad {
        val corners = Array(4) { i ->
            val p = predicted[i]
            val t = target[i]
            val dist = p.distanceTo(t)
            when {
                dist < DEADBAND_TOL -> p
                dist > MAX_CORNER_STEP -> {
                    val scale = MAX_CORNER_STEP / dist
                    PointF2D(p.x + (t.x - p.x) * scale, p.y + (t.y - p.y) * scale).clamped()
                }
                else -> {
                    val alpha = if (dist > 0.04f) 0.48f else 0.30f
                    PointF2D(p.x + (t.x - p.x) * alpha, p.y + (t.y - p.y) * alpha).clamped()
                }
            }
        }
        return Quad(corners[0], corners[1], corners[2], corners[3]).orderedAndClamped()
    }

    fun markManualCapture(nowMs: Long) {
        cooldownUntilMs = nowMs + cooldownMs
        steadyAccumMs = 0L
    }

    fun reset() {
        currentQuad = null
        currentConfidence = 0f
        pendingSwitchQuad = null
        pendingSwitchCount = 0
        missedFrames = 0
        steadyAccumMs = 0L
        lastTimestampMs = 0L
        cooldownUntilMs = 0L
        phase = StabilizerPhase.SEARCHING
        isMoving = false
    }

    companion object {
        const val DEFAULT_TARGET_STEADY_MS = 650L
        const val DEFAULT_COOLDOWN_MS = 1_800L
        const val DEFAULT_REQUIRED_SWITCH_FRAMES = 3

        private const val HOLD_FRAMES_STATIC = 6
        private const val HOLD_FRAMES_MOVING = 3
        private const val STRONG_SWITCH_CONF = 0.78f
        private const val MOVING_SHIFT_THRESHOLD = 0.08f
        private const val SWITCH_AVG_THRESHOLD = 0.14f
        private const val SWITCH_MAX_THRESHOLD = 0.24f
        private const val PENDING_MATCH_TOL = 0.09f
        private const val DEADBAND_TOL = 0.008f
        private const val MAX_CORNER_STEP = 0.065f
        private const val STEADY_CORNER_TOL = 0.025f
    }
}
