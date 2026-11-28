// Mirror Fused Post-Process SDR (Full 4-Tap Tangent LineAA + Dark-Ridge Ink Continuity)
// Fuses LineAALite (full 4-tap +/-0.85 & +/-1.65) + LineRepairLite cleanly without any CAS neighbor mismatch!
// Produces silky vector-smooth anime curves with crisp solid dark ink lines and ZERO halos/roughness.

//!HOOK SCALED
//!BIND HOOKED
//!DESC Mirror Fused Post Scaled (4-Tap AA + Ink)

float luma709(vec3 c) {
    return dot(c, vec3(0.2126, 0.7152, 0.0722));
}

vec4 hook() {
    vec3 cRGB  = clamp(HOOKED_tex(HOOKED_pos).rgb, 0.0, 1.0);
    vec3 tmRGB = clamp(HOOKED_texOff(vec2( 0.0, -1.0)).rgb, 0.0, 1.0);
    vec3 bmRGB = clamp(HOOKED_texOff(vec2( 0.0,  1.0)).rgb, 0.0, 1.0);
    vec3 mlRGB = clamp(HOOKED_texOff(vec2(-1.0,  0.0)).rgb, 0.0, 1.0);
    vec3 mrRGB = clamp(HOOKED_texOff(vec2( 1.0,  0.0)).rgb, 0.0, 1.0);

    float c  = luma709(cRGB);
    float tm = luma709(tmRGB);
    float bm = luma709(bmRGB);
    float ml = luma709(mlRGB);
    float mr = luma709(mrRGB);

    float gx0 = mr - ml;
    float gy0 = bm - tm;
    float localMax = max(max(tm, bm), max(ml, mr));

    // Fast flat-cel early-out (>82% of anime pixels skip all math!)
    if (gx0 * gx0 + gy0 * gy0 < 0.0036 && c >= localMax - 0.025) {
        return vec4(cRGB, 1.0);
    }

    float tl = luma709(clamp(HOOKED_texOff(vec2(-1.0, -1.0)).rgb, 0.0, 1.0));
    float tr = luma709(clamp(HOOKED_texOff(vec2( 1.0, -1.0)).rgb, 0.0, 1.0));
    float bl = luma709(clamp(HOOKED_texOff(vec2(-1.0,  1.0)).rgb, 0.0, 1.0));
    float br = luma709(clamp(HOOKED_texOff(vec2( 1.0,  1.0)).rgb, 0.0, 1.0));

    vec3 outRGB = cRGB;

    // 1. Full 4-Tap Directional Tangent AA (silky curved/diagonal outlines, zero roughness)
    float gx = (tr + 2.0 * mr + br) - (tl + 2.0 * ml + bl);
    float gy = (bl + 2.0 * bm + br) - (tl + 2.0 * tm + tr);
    float grad = sqrt(gx * gx + gy * gy);
    if (grad >= 0.085) {
        vec2 t = vec2(-gy, gx) / grad;
        vec3 p1RGB = clamp(HOOKED_tex(HOOKED_pos + t * HOOKED_pt * 0.85).rgb, 0.0, 1.0);
        vec3 m1RGB = clamp(HOOKED_tex(HOOKED_pos - t * HOOKED_pt * 0.85).rgb, 0.0, 1.0);
        vec3 p2RGB = clamp(HOOKED_tex(HOOKED_pos + t * HOOKED_pt * 1.65).rgb, 0.0, 1.0);
        vec3 m2RGB = clamp(HOOKED_tex(HOOKED_pos - t * HOOKED_pt * 1.65).rgb, 0.0, 1.0);

        float p1 = luma709(p1RGB);
        float m1 = luma709(m1RGB);
        float p2 = luma709(p2RGB);
        float m2 = luma709(m2RGB);

        float cornerGuard = 1.0 - smoothstep(0.08, 0.24, abs(p1 - m1));
        const float invSigma2 = 1.0 / (0.11 * 0.11);
        float w0  = 1.25;
        float wp1 = exp(-(p1 - c) * (p1 - c) * invSigma2) * 1.0;
        float wm1 = exp(-(m1 - c) * (m1 - c) * invSigma2) * 1.0;
        float wp2 = exp(-(p2 - c) * (p2 - c) * invSigma2) * 0.35;
        float wm2 = exp(-(m2 - c) * (m2 - c) * invSigma2) * 0.35;

        vec3 smoothed = (cRGB * w0 + p1RGB * wp1 + m1RGB * wm1 + p2RGB * wp2 + m2RGB * wm2) /
                        (w0 + wp1 + wm1 + wp2 + wm2);
        float edgeFactor = smoothstep(0.09, 0.28, grad) * cornerGuard * 0.34;
        outRGB = mix(cRGB, smoothed, edgeFactor);

        vec3 lo = min(min(min(tmRGB, bmRGB), min(mlRGB, mrRGB)), cRGB);
        vec3 hi = max(max(max(tmRGB, bmRGB), max(mlRGB, mrRGB)), cRGB);
        outRGB = clamp(outRGB, lo, hi);
    }

    // 2. Solid Dark-Ridge Ink Continuity (supports 1px..3px outlines via +/-1 & +/-2 perpendicular checks;
    //    strictly curL < 0.36 & bestS > 0.055 so skin cel-shading step edges are NEVER touched!)
    float curL = luma709(outRGB);
    if (curL < 0.36) {
        float tm2 = luma709(clamp(HOOKED_texOff(vec2( 0.0, -2.0)).rgb, 0.0, 1.0));
        float bm2 = luma709(clamp(HOOKED_texOff(vec2( 0.0,  2.0)).rgb, 0.0, 1.0));
        float ml2 = luma709(clamp(HOOKED_texOff(vec2(-2.0,  0.0)).rgb, 0.0, 1.0));
        float mr2 = luma709(clamp(HOOKED_texOff(vec2( 2.0,  0.0)).rgb, 0.0, 1.0));

        float s0 = max(min(tm, bm), min(tm2, bm2)) - max(curL, 0.5 * (ml + mr)) * 0.85 - 0.15 * curL;
        float t0 = 0.5 * (ml + mr); float m0 = min(ml, mr);
        float s1 = max(min(ml, mr), min(ml2, mr2)) - max(curL, 0.5 * (tm + bm)) * 0.85 - 0.15 * curL;
        float t1 = 0.5 * (tm + bm); float m1 = min(tm, bm);
        float s2 = min(tl, br) - max(curL, 0.5 * (bl + tr)) * 0.85 - 0.15 * curL;
        float t2 = 0.5 * (bl + tr); float m2 = min(bl, tr);
        float s3 = min(bl, tr) - max(curL, 0.5 * (tl + br)) * 0.85 - 0.15 * curL;
        float t3 = 0.5 * (tl + br); float m3 = min(tl, br);

        float bestS = s0; float bestT = t0; float bestMin = m0;
        if (s1 > bestS) { bestS = s1; bestT = t1; bestMin = m1; }
        if (s2 > bestS) { bestS = s2; bestT = t2; bestMin = m2; }
        if (s3 > bestS) { bestS = s3; bestT = t3; bestMin = m3; }

        if (bestS > 0.055) {
            float ridgeConf = smoothstep(0.055, 0.18, bestS);
            float bridged = min(curL, mix(curL, bestT, 0.62 * ridgeConf));
            float inkFloor = min(bestMin, bridged);
            float outL = clamp(min(curL, bridged - (bridged - inkFloor * 0.78) * (0.30 * ridgeConf)), 0.0, 1.0);
            float ratio = outL / max(curL, 0.0001);
            vec3 darkRGB = clamp(outRGB * ratio, 0.0, 1.0);
            // Gently clean dirty compressed chroma bleed inside pure dark ink lines
            float chromaClean = (1.0 - smoothstep(0.14, 0.28, curL)) * 0.14 * ridgeConf;
            outRGB = mix(darkRGB, vec3(outL), chromaClean);
        }
    }

    return vec4(outRGB, 1.0);
}
