package io.github.eliotcougar.ambletwin;

import java.util.Random;

final class GpsVariation {
    private final Random random = new Random();
    private float accuracy = 5.5f;
    private float pointSpeed = 0.15f;

    float nextHorizontalAccuracy() {
        accuracy = vary(accuracy, 5.5f, 0.13f, 0.8f, 2.5f, 14f);
        return accuracy;
    }

    float nextPointSpeed() {
        pointSpeed = vary(pointSpeed, 0.15f, 0.30f, 0.055f, 0.04f, 0.35f);
        return pointSpeed;
    }

    private float vary(float current, float center, float reversion, float noise, float min, float max) {
        // Nearby fixes have similar receiver uncertainty rather than independent jumps.
        float next = current + reversion * (center - current) + (float) random.nextGaussian() * noise;
        return Math.max(min, Math.min(max, next));
    }
}
