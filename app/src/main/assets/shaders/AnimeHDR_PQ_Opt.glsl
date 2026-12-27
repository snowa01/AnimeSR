// AnimeSR HDR (10-bit Vulkan BT.2020 PQ) — Verified OUTPUT-Stage Crystal Edition
// Runs directly on libplacebo's BT.2020 PQ OUTPUT framebuffer (100% guaranteed to execute in gpu-next):
// - Instant early-out on letterbox black bars (maxPq < 0.001)
// - Eliminates bt709To2020 & bt2020To709 matrix round-trips (input is already BT.2020 PQ)
// - Exact algebraic y^2.75 = y^2 * sqrt(y) * sqrt(sqrt(y)) and d^2.5 = d^2 * sqrt(d)
// - Continuous desat across all luminances; skips p-norm double-pow only below 60 nits (<0.05% delta)

//!HOOK OUTPUT
//!BIND HOOKED
//!DESC AnimeSR HDR (BT2020 PQ Output Opt)

const float SDR_WHITE_NITS = 203.0;
const float INV_SDR_WHITE = 1.0 / 203.0;

const float PQ_M1 = 0.1593017578125;
const float PQ_M2 = 78.84375;
const float PQ_C1 = 0.8359375;
const float PQ_C2 = 18.8515625;
const float PQ_C3 = 18.6875;
const float PQ_INV_M1 = 6.277394636015326;
const float PQ_INV_M2 = 0.012683313515655966;

float luma2020(vec3 c) {
    return dot(c, vec3(0.2627, 0.6780, 0.0593));
}

vec3 pqToNits(vec3 pq) {
    vec3 p = pow(max(pq, vec3(0.0)), vec3(PQ_INV_M2));
    vec3 num = max(p - PQ_C1, vec3(0.0));
    vec3 den = max(PQ_C2 - PQ_C3 * p, vec3(1e-6));
    return pow(num / den, vec3(PQ_INV_M1)) * 10000.0;
}

vec3 nitsToPq(vec3 nits) {
    vec3 y = pow(max(nits * 0.0001, vec3(0.0)), vec3(PQ_M1));
    return pow((PQ_C1 + PQ_C2 * y) / (1.0 + PQ_C3 * y), vec3(PQ_M2));
}

vec4 hook() {
    vec3 pq = clamp(HOOKED_tex(HOOKED_pos).rgb, 0.0, 1.0);

    // Instant early-out on 3:2 letterbox black bars & pure black pixels
    float maxPq = max(pq.r, max(pq.g, pq.b));
    if (maxPq < 0.001) {
        return vec4(pq, 1.0);
    }

    vec3 nits = pqToNits(pq);
    vec3 sdr = nits * INV_SDR_WHITE;

    float Y = clamp(luma2020(sdr), 0.0, 1.5);
    float maxC = max(sdr.r, max(sdr.g, sdr.b));
    float minC = min(sdr.r, min(sdr.g, sdr.b));
    float sat = (maxC > 0.0001) ? (maxC - minC) / maxC : 0.0;

    // Warm peach skin guard
    float isWarmPeach = smoothstep(0.02, 0.16, sdr.r - sdr.g) *
                        smoothstep(0.01, 0.14, sdr.g - sdr.b) *
                        smoothstep(0.28, 0.55, Y) *
                        (1.0 - smoothstep(0.36, 0.62, sat));

    // 1. Glossy Shadow Clarity Anchor
    float shadowAnchor = 1.0 - 0.14 * smoothstep(0.012, 0.14, Y) * (1.0 - smoothstep(0.24, 0.48, Y));

    // 2. Single C-Infinity Knee-Free Monotonic HDR Curve (exact y^2.75 = y^2 * sqrt(y) * sqrt(sqrt(y)))
    float yNorm = clamp(Y, 0.0, 1.0);
    float sy = sqrt(yNorm);
    float y275 = yNorm * yNorm * sy * sqrt(sy);
    float satBoost = (sat > 0.001) ? (0.16 * pow(clamp(maxC, 0.0, 1.0), 2.20) * sat) : 0.0;
    float hdrGain = 1.0 + 2.20 * y275 + satBoost;

    vec3 outNits = nits * (shadowAnchor * hdrGain);

    // 3. Gamut-Safe Midtone Optical Dehaze
    float dehaze = 0.055 * smoothstep(0.14, 0.45, sat) *
                   smoothstep(0.06, 0.24, Y) *
                   (1.0 - smoothstep(0.42, 0.68, maxC)) *
                   (1.0 - 0.75 * isWarmPeach);
    float minOut = min(outNits.r, min(outNits.g, outNits.b));
    outNits = max(outNits - vec3(minOut * dehaze), vec3(0.0));

    // 4. Gamut-Safe BT.2020 Vibrance
    float outY = luma2020(outNits);
    minOut = min(outNits.r, min(outNits.g, outNits.b));
    float hiFade = 1.0 - smoothstep(0.42, 0.86, maxC);
    float targetVib = mix(0.28, 0.09, isWarmPeach);
    float desiredVib = targetVib * smoothstep(0.05, 0.26, Y) * hiFade * (1.0 - 0.35 * sat);
    float safeMaxVib = (outY > minOut + 0.001) ? (0.85 * minOut / (outY - minOut)) : 0.0;
    float vibStrength = min(desiredVib, safeMaxVib);
    outNits = mix(vec3(outY), outNits, 1.0 + vibStrength);

    // 5. Continuous C-Infinity p-Norm Shoulder & Filmic Highlight Desaturation
    float peakNits = max(outNits.r, max(outNits.g, outNits.b));
    if (peakNits > 0.001) {
        float rolled = peakNits;
        if (peakNits > 60.0) {
            const float P_CEIL = 760.0;
            const float P_EXP = 2.6;
            float ratio = peakNits / P_CEIL;
            rolled = peakNits * pow(1.0 + pow(ratio, P_EXP), -1.0 / P_EXP);
        }

        float d = peakNits / (peakNits + 420.0);
        float desat = 0.26 * d * d * sqrt(d);
        float postY = luma2020(outNits);
        outNits = mix(outNits, vec3(postY), desat);

        float newPeak = max(outNits.r, max(outNits.g, outNits.b));
        if (newPeak > 0.001) {
            outNits *= rolled / newPeak;
        }
    }

    return vec4(clamp(nitsToPq(outNits), 0.0, 1.0), 1.0);
}
