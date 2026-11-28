// Mirror Anime HDR (10-bit Vulkan BT.2020 PQ) — C-Infinity Banding-Free Crystal Edition
// Eliminates the last trace of cloud & flame banding while keeping crystal-clear ("通透") 2.25x HDR pop:
// 1. Single C-infinity analytic power curve (zero piecewise smoothstep knees inside 0.70..0.98 cloud/flame range!).
// 2. Continuous C-infinity p-norm highlight shoulder (zero hard branch at 520 nits -> velvety unbroken rolloff!).
// 3. Continuous filmic highlight desaturation + gamut-safe BT.2020 vibrance (zero RGB channel hard-clipping).
// 4. Glossy shadow clarity anchor (0.86x) + midtone micro-dehaze keeps the whole frame crystal-clear and deep.

//!HOOK OUTPUT
//!BIND HOOKED
//!DESC Mirror Anime HDR (10-bit BT.2020 PQ C-Inf Crystal)

const float M1 = 0.1593017578125;
const float M2 = 78.84375;
const float C1 = 0.8359375;
const float C2 = 18.8515625;
const float C3 = 18.6875;
const float SDR_WHITE_NITS = 203.0;

vec3 pqToNits(vec3 e) {
    vec3 ep = pow(clamp(e, 0.0, 1.0), vec3(1.0 / M2));
    vec3 l = pow(max(ep - C1, 0.0) / max(C2 - C3 * ep, 1e-6), vec3(1.0 / M1));
    return l * 10000.0;
}

vec3 nitsToPq(vec3 nits) {
    vec3 lp = pow(clamp(nits / 10000.0, 0.0, 1.0), vec3(M1));
    return pow((C1 + C2 * lp) / (1.0 + C3 * lp), vec3(M2));
}

float luma2020(vec3 c) {
    return dot(c, vec3(0.2627, 0.6780, 0.0593));
}

vec4 hook() {
    vec3 pq = clamp(HOOKED_tex(HOOKED_pos).rgb, 0.0, 1.0);

    // Early-out on letterbox black (< ~1.2 nits)
    float maxPq = max(pq.r, max(pq.g, pq.b));
    if (maxPq < 0.14) {
        return vec4(pq, 1.0);
    }

    vec3 nits = pqToNits(pq);
    vec3 sdr = nits / SDR_WHITE_NITS;
    float Y = clamp(luma2020(sdr), 0.0, 1.5);
    float maxC = max(sdr.r, max(sdr.g, sdr.b));
    float minC = min(sdr.r, min(sdr.g, sdr.b));
    float sat = (maxC > 0.0001) ? (maxC - minC) / maxC : 0.0;

    // Warm peach skin guard (keeps anime faces silky & natural)
    float isWarmPeach = smoothstep(0.02, 0.16, sdr.r - sdr.g) *
                        smoothstep(0.01, 0.14, sdr.g - sdr.b) *
                        smoothstep(0.28, 0.55, Y) *
                        (1.0 - smoothstep(0.36, 0.62, sat));

    // 1. Glossy Shadow Clarity Anchor (peels off IPS gray veil for crystal-clear depth; 1.00x at Y->0 = zero crush)
    float shadowAnchor = 1.0 - 0.14 * smoothstep(0.012, 0.14, Y) * (1.0 - smoothstep(0.24, 0.48, Y));

    // 2. Single C-Infinity Knee-Free Monotonic HDR Curve:
    //    Zero smoothstep knees inside bright clouds or flames -> velvety continuous gradation everywhere!
    float yNorm = clamp(Y, 0.0, 1.0);
    float cNorm = clamp(maxC, 0.0, 1.0);
    float hdrGain = 1.0 + 2.20 * pow(yNorm, 2.75) + 0.16 * pow(cNorm, 2.20) * sat;

    vec3 outNits = nits * shadowAnchor * hdrGain;

    // 3. Gamut-Safe Midtone Optical Dehaze (peels milky haze cleanly; completely zero in bright clouds & flames)
    float dehaze = 0.055 * smoothstep(0.14, 0.45, sat) *
                   smoothstep(0.06, 0.24, Y) *
                   (1.0 - smoothstep(0.42, 0.68, maxC)) *
                   (1.0 - 0.75 * isWarmPeach);
    float minOut = min(outNits.r, min(outNits.g, outNits.b));
    outNits = max(outNits - vec3(minOut * dehaze), vec3(0.0));

    // 4. Gamut-Safe BT.2020 Vibrance (strictly bounded so no channel clips to 0; tapers smoothly out before highlights)
    float outY = luma2020(outNits);
    minOut = min(outNits.r, min(outNits.g, outNits.b));
    float hiFade = 1.0 - smoothstep(0.42, 0.86, maxC);
    float targetVib = mix(0.28, 0.09, isWarmPeach);
    float desiredVib = targetVib * smoothstep(0.05, 0.26, Y) * hiFade * (1.0 - 0.35 * sat);
    float safeMaxVib = (outY > minOut + 0.001) ? (0.85 * minOut / (outY - minOut)) : 0.0;
    float vibStrength = min(desiredVib, safeMaxVib);
    outNits = mix(vec3(outY), outNits, 1.0 + vibStrength);

    // 5. Continuous C-Infinity p-Norm Shoulder & Filmic Highlight Desaturation (zero knee, zero hard clip!):
    //    Smoothly rolls peaks toward 760 nits while gently desaturating extreme fire/magic cores toward white
    float peakNits = max(outNits.r, max(outNits.g, outNits.b));
    if (peakNits > 0.001) {
        const float P_CEIL = 760.0;
        const float P_EXP = 2.6;
        float ratio = peakNits / P_CEIL;
        float rolled = peakNits / pow(1.0 + pow(ratio, P_EXP), 1.0 / P_EXP);

        float desat = 0.26 * pow(peakNits / (peakNits + 420.0), 2.5);
        float postY = luma2020(outNits);
        outNits = mix(outNits, vec3(postY), desat);

        float newPeak = max(outNits.r, max(outNits.g, outNits.b));
        if (newPeak > 0.001) {
            outNits *= rolled / newPeak;
        }
    }

    return vec4(nitsToPq(outNits), 1.0);
}
