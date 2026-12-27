// AnimeSR HDR (10-bit Vulkan BT.2020 HLG) — High-Headroom OLED Phone Edition
// Fixes gray washout & dull BT.2020 colors on Snapdragon/OLED phones (hdrPeak>=1200 or headroom>=4x)
// where Android SurfaceFlinger enables 5x-8x HDR dimming + strict DISPLAY_BT2020 color management.

//!HOOK OUTPUT
//!BIND HOOKED
//!DESC AnimeSR HDR (BT2020 HLG OLED Opt)

const float HLG_A = 0.17883277;
const float HLG_B = 0.28466892;
const float HLG_C = 0.55991073;
const float INV_HLG_A = 1.0 / 0.17883277;

// libplacebo target-trc=hlg nominal peak is 1000 nits -> SDR white (203 nits) is E = 0.203
const float SDR_WHITE_E = 0.203;
const float INV_SDR_WHITE_E = 1.0 / 0.203;

float luma2020(vec3 c) {
    return dot(c, vec3(0.2627, 0.6780, 0.0593));
}

float hlgToE1(float v) {
    return (v <= 0.5) ? (v * v * (1.0 / 3.0)) : ((exp((v - HLG_C) * INV_HLG_A) + HLG_B) * (1.0 / 12.0));
}

vec3 hlgToE(vec3 hlg) {
    return vec3(hlgToE1(hlg.r), hlgToE1(hlg.g), hlgToE1(hlg.b));
}

float eToHlg1(float e) {
    float ce = max(e, 0.0);
    return (ce <= (1.0 / 12.0)) ? sqrt(3.0 * ce) : (HLG_A * log(12.0 * ce - HLG_B) + HLG_C);
}

vec3 eToHlg(vec3 e) {
    return vec3(eToHlg1(e.r), eToHlg1(e.g), eToHlg1(e.b));
}

vec4 hook() {
    vec3 hlg = clamp(HOOKED_tex(HOOKED_pos).rgb, 0.0, 1.0);

    // Instant early-out on letterbox black bars & pure black pixels
    float maxHlg = max(hlg.r, max(hlg.g, hlg.b));
    if (maxHlg < 0.001) {
        return vec4(hlg, 1.0);
    }

    vec3 E = hlgToE(hlg);
    vec3 sdr = E * INV_SDR_WHITE_E;

    float Y = clamp(luma2020(sdr), 0.0, 1.5);
    float maxC = max(sdr.r, max(sdr.g, sdr.b));
    float minC = min(sdr.r, min(sdr.g, sdr.b));
    float sat = (maxC > 0.0001) ? (maxC - minC) / maxC : 0.0;

    // Warm peach skin guard
    float isWarmPeach = smoothstep(0.02, 0.16, sdr.r - sdr.g) *
                        smoothstep(0.01, 0.14, sdr.g - sdr.b) *
                        smoothstep(0.20, 0.55, Y) *
                        (1.0 - smoothstep(0.36, 0.62, sat));

    // 1. Undo HLG inverse-OOTF gray lift: rich deep blacks & crisp shadow contrast
    float yNorm = clamp(Y, 0.0, 1.0);
    float contrastScale = pow(max(yNorm, 0.001), 0.22); // effective gamma ~1.22 on darks/mids -> kills gray veil
    float shadowAnchor = 1.0 - 0.12 * smoothstep(0.008, 0.10, Y) * (1.0 - smoothstep(0.20, 0.42, Y));

    // 2. Midtone lift to counteract Android 5x-8x HDR dimming + smooth controlled highlight boost
    float midLift = 1.65 + 0.35 * smoothstep(0.15, 0.55, yNorm);
    float hiBoost = 1.10 * yNorm * yNorm;
    float hdrGain = contrastScale * shadowAnchor * (midLift + hiBoost);

    vec3 outE = E * hdrGain;

    // 3. Gamut-Safe Optical Dehaze (clears DISPLAY_BT2020 flatness)
    float dehaze = 0.08 * smoothstep(0.08, 0.40, sat) *
                   smoothstep(0.04, 0.22, Y) *
                   (1.0 - smoothstep(0.50, 0.78, maxC)) *
                   (1.0 - 0.75 * isWarmPeach);
    float minOut = min(outE.r, min(outE.g, outE.b));
    outE = max(outE - vec3(minOut * dehaze), vec3(0.0));

    // 4. Gamut-Safe BT.2020 Vivid Color Recovery (recovers Vivid OLED punch; skin protected)
    float outY = luma2020(outE);
    minOut = min(outE.r, min(outE.g, outE.b));
    float hiFade = 1.0 - smoothstep(0.55, 0.92, maxC);
    float targetVib = mix(0.45, 0.12, isWarmPeach);
    float desiredVib = targetVib * smoothstep(0.03, 0.20, Y) * hiFade * (1.0 - 0.25 * sat);
    float safeMaxVib = (outY > minOut + 0.001) ? (0.90 * minOut / (outY - minOut)) : 0.0;
    float vibStrength = min(desiredVib, safeMaxVib);
    outE = mix(vec3(outY), outE, 1.0 + vibStrength);

    // 5. Smooth p-Norm Highlight Shoulder (ceiling 0.86 so whites glow without blinding)
    float peakE = max(outE.r, max(outE.g, outE.b));
    if (peakE > 0.0001) {
        float rolled = peakE;
        if (peakE > 0.08) {
            const float P_CEIL = 0.86;
            const float P_EXP = 2.6;
            float ratio = peakE / P_CEIL;
            rolled = peakE * pow(1.0 + pow(ratio, P_EXP), -1.0 / P_EXP);
        }

        float d = peakE / (peakE + 0.65);
        float desat = 0.10 * d * d * sqrt(d);
        float postY = luma2020(outE);
        outE = mix(outE, vec3(postY), desat);

        float newPeak = max(outE.r, max(outE.g, outE.b));
        if (newPeak > 0.0001) {
            outE *= rolled / newPeak;
        }
    }

    return vec4(clamp(eToHlg(outE), 0.0, 1.0), 1.0);
}
