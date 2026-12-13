package io.github.eliotcougar.ambletwin

import java.util.Random

class GpsVariation {
    private val random: Random = Random()
    private var accuracy = 5.5f
    private var pointSpeed = 0.15f

    fun nextHorizontalAccuracy(): Float {
        accuracy = vary(accuracy, 5.5f, 0.13f, 0.8f, 2.5f, 14f)
        return accuracy
    }

    fun nextPointSpeed(): Float {
        pointSpeed = vary(pointSpeed, 0.15f, 0.30f, 0.055f, 0.04f, 0.35f)
        return pointSpeed
    }

    private fun vary(
        current: Float,
        center: Float,
        reversion: Float,
        noise: Float,
        min: Float,
        max: Float,
    ): Float {
        // Nearby fixes have similar receiver uncertainty rather than independent jumps.
        val next =
            current + reversion * (center - current) + (random.nextGaussian()).toFloat() * noise
        return next.coerceIn(min, max)
    }
}
