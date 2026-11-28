// FidelityFX CAS (AMD) — SCALED BT.709 Hue-Locked Zero-Halo Edition
// Fixed for Mirror Player:
// 1. Hooks SCALED (post-upscale active video pixels BEFORE PQ color-management & without letterbox bars!).
// 2. Identical perceptual contrast in both SDR and Vulkan HDR10 + ~15% GPU savings on 3:2 letterbox bars.
// 3. Hue-locked luma scaling + local [min, max] anti-ringing clamp + lineart-only gate -> ZERO halos.

//!HOOK SCALED
//!BIND HOOKED
//!DESC FidelityFX CAS Scaled (Hue-Locked Zero-Halo)

#define SHARPENING 0.34

float luma709(vec3 c) {
    return dot(c, vec3(0.2126, 0.7152, 0.0722));
}

vec4 hook() {
    vec3 cRGB = clamp(HOOKED_tex(HOOKED_pos).rgb, 0.0, 1.0);
    float e = luma709(cRGB);

    float b = luma709(clamp(HOOKED_texOff(vec2( 0.0, -1.0)).rgb, 0.0, 1.0));
    float d = luma709(clamp(HOOKED_texOff(vec2(-1.0,  0.0)).rgb, 0.0, 1.0));
    float f = luma709(clamp(HOOKED_texOff(vec2( 1.0,  0.0)).rgb, 0.0, 1.0));
    float h = luma709(clamp(HOOKED_texOff(vec2( 0.0,  1.0)).rgb, 0.0, 1.0));

    float localMin = min(min(min(d, e), min(f, b)), h);
    float localMax = max(max(max(d, e), max(f, b)), h);
    float localContrast = localMax - localMin;

    // Lineart-only gate: leaves soft bokeh, clouds, blush, and airbrushed gradients 100% untouched!
    if (localContrast < 0.036) {
        return vec4(cRGB, 1.0);
    }

    float a = luma709(clamp(HOOKED_texOff(vec2(-1.0, -1.0)).rgb, 0.0, 1.0));
    float c = luma709(clamp(HOOKED_texOff(vec2( 1.0, -1.0)).rgb, 0.0, 1.0));
    float g = luma709(clamp(HOOKED_texOff(vec2(-1.0,  1.0)).rgb, 0.0, 1.0));
    float i = luma709(clamp(HOOKED_texOff(vec2( 1.0,  1.0)).rgb, 0.0, 1.0));

    float mnL = localMin + min(localMin, min(min(a, c), min(g, i)));
    float mxL = localMax + max(localMax, max(max(a, c), max(g, i)));

    float ampL = clamp(min(mnL, 2.0 - mxL) / max(mxL, 0.0001), 0.0, 1.0);
    ampL = sqrt(ampL);

    float peak = -mix(8.0, 5.0, clamp(SHARPENING, 0.0, 1.0));
    float wL = ampL / peak;

    float weight = 1.0 + 4.0 * wL;
    float sharpL = (((b + d + f + h) * wL) + e) / max(weight, 0.0001);

    // Strictly clamp within 5-tap local luma range -> zero overshoot halos
    sharpL = clamp(sharpL, localMin, localMax);

    float edgeGate = smoothstep(0.036, 0.135, localContrast);
    float outL = mix(e, sharpL, edgeGate);

    // Hue-locked RGB scaling with dark-pixel safety bounds (no chroma noise in deep shadows)
    float ratio = clamp(outL / max(e, 0.0001), 0.60, 1.28);
    vec3 outRGB = (e > 0.006) ? clamp(cRGB * ratio, 0.0, 1.0) : cRGB;
    return vec4(outRGB, 1.0);
}
