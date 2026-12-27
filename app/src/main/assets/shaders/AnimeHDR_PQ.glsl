// Mirror Anime HDR (10-bit Vulkan BT.2020 PQ) — Zero-Loss LINEAR-Stage Crystal Edition
// Identical C-Infinity math & BT.2020 color response to v9.8.22, moved from OUTPUT -> LINEAR:
// 1. Eliminates an entire 3408x2272 FP16 OUTPUT render pass (~124 MB/frame VRAM bandwidth saved).
// 2. Eliminates 12 pow() calls/pixel (zero pqToNits + zero nitsToPq round-trip).
// 3. Runs strictly on active video pixels (skips 100% of 3:2 letterbox black bars).
// 4. Executes BEFORE libplacebo's final 10-bit ordered dithering -> even cleaner cloud & flame gradients!

//!HOOK LINEAR
//!BIND HOOKED
//!DESC Mirror Anime HDR (Linear-Light C-Inf Crystal)

const float SDR_WHITE_NITS = 203.0;

float luma2020(vec3 c) {
    return dot(c, vec3(0.2627, 0.6780, 0.0593));
}

// Exact ITU-R BT.2087 linear BT.709 <-> BT.2020 matrices
vec3 bt709To2020(vec3 c) {
    return vec3(
        dot(c, vec3(0.6274040, 0.3292820, 0.0433136)),
        dot(c, vec3(0.0690970, 0.9195400, 0.0113612)),
        dot(c, vec3(0.0163916, 0.0880132, 0.8955950))
    );
}

vec3 bt2020To709(vec3 c) {
    return vec3(
        dot(c, vec3( 1.6604910, -0.5876411, -0.0728499)),
        dot(c, vec3(-0.1245505,  1.1328999, -0.0083494)),
        dot(c, vec3(-0.0181508, -0.1005789,  1.1187297))
    );
}

vec4 hook() {
    vec3 sdr709 = max(HOOKED_tex(HOOKED_pos).rgb, vec3(0.0));

    // Fast near-black early-out (< ~1.2 nits linear)
    float max709 = max(sdr709.r, max(sdr709.g, sdr709.b));
    if (max709 < 0.006) {
        return vec4(sdr709, 1.0);
    }

    vec3 sdr = max(bt709To2020(sdr709), vec3(0.0));
    vec3 nits = sdr * SDR_WHITE_NITS;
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

    // Return linear BT.709 scaled to SDR_WHITE=1.0; libplacebo applies BT.709->BT.2020 + PQ OETF + 10-bit dither once!
    return vec4(bt2020To709(outNits / SDR_WHITE_NITS), 1.0);
}
