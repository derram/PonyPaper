package uk.cpjsmith.ponypaper;

/**
 * Drift limits for the dream clock's text block. The live clock draws one
 * point on this path; the filename caption uses the whole reachable box so
 * it does not chase the drift.
 */
public final class DreamClockSpan {

    private DreamClockSpan() {}

    /**
     * One axis of the drift path. Clamps the rest point into {@code [min, max]}
     * and shrinks {@code fullAmplitude} so the whole swing stays inside that
     * range. {@code signedUnit} is the phase in {@code [-1, 1]}.
     */
    public static float placeAxis(float rest, float min, float max,
            float signedUnit, float fullAmplitude) {
        float clamped = clampRest(rest, min, max);
        float room = max - min;
        if (room <= 0f || fullAmplitude <= 0f) return clamped;
        float slack = Math.min(clamped - min, max - clamped);
        float amplitude = slack > 0f ? Math.min(fullAmplitude, slack) : 0f;
        return clamped + signedUnit * amplitude;
    }

    /**
     * Ink rectangle the block can occupy, including the halo. {@code restCx}
     * and {@code restCy} are the undrifted centre. {@code edgePad} is the
     * closest the drifted centre may sit to the canvas edge. Amplitudes are
     * in pixels. {@code shadowPad} grows the box on every side.
     *
     * @return {@code {left, top, right, bottom}}
     */
    public static float[] inkBox(int width, int height,
            float restCx, float restCy,
            float blockWidth, float topExtent, float bottomExtent,
            float edgePad, float amplitudeX, float amplitudeY,
            float shadowPad) {
        float cxMin = placeAxis(restCx,
                edgePad + blockWidth * 0.5f,
                width - edgePad - blockWidth * 0.5f,
                -1f, amplitudeX);
        float cxMax = placeAxis(restCx,
                edgePad + blockWidth * 0.5f,
                width - edgePad - blockWidth * 0.5f,
                1f, amplitudeX);
        float cyMin = placeAxis(restCy,
                edgePad + topExtent,
                height - edgePad - bottomExtent,
                -1f, amplitudeY);
        float cyMax = placeAxis(restCy,
                edgePad + topExtent,
                height - edgePad - bottomExtent,
                1f, amplitudeY);
        return new float[] {
                cxMin - blockWidth * 0.5f - shadowPad,
                cyMin - topExtent - shadowPad,
                cxMax + blockWidth * 0.5f + shadowPad,
                cyMax + bottomExtent + shadowPad,
        };
    }

    private static float clampRest(float rest, float min, float max) {
        if (max < min) return (min + max) * 0.5f;
        if (rest < min) return min;
        if (rest > max) return max;
        return rest;
    }
}
