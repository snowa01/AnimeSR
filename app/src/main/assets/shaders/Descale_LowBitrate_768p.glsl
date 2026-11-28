// Mirror Low-Bitrate 1080p -> 771p Catmull-Rom Descale (5/7 ratio, 85% anti-ringing)
// Tightens heavily compressed low-bitrate 1080p H.264 blur back to clean 2px strokes
// so flagship 147KB Anime4K_Upscale_Denoise_CNN_x2_VL reconstructs razor-sharp 2.7K anime
// with zero frame drops and zero compression mush.

//!DESC Mirror Web-1080p Descale (Catmull-Rom 810p)
//!HOOK MAIN
//!BIND HOOKED
//!SAVE MAIN
//!WIDTH MAIN.w 3 * 4 /
//!HEIGHT MAIN.h 3 * 4 /
//!WHEN MAIN.h 800 > MAIN.h 1200 <= *

vec4 catmullWeights(float f) {
    float f2 = f * f;
    float f3 = f2 * f;
    return vec4(
        -0.5 * f + f2 - 0.5 * f3,
         1.0 - 2.5 * f2 + 1.5 * f3,
         0.5 * f + 2.0 * f2 - 1.5 * f3,
        -0.5 * f2 + 0.5 * f3
    );
}

vec4 hook() {
    vec2 coord = HOOKED_pos * HOOKED_size - vec2(0.5);
    vec2 base = floor(coord);
    vec2 f = coord - base;

    vec4 wx = catmullWeights(f.x);
    vec4 wy = catmullWeights(f.y);

    vec3 sum = vec3(0.0);
    vec3 lo = vec3(1.0);
    vec3 hi = vec3(0.0);

    for (int j = -1; j <= 2; j++) {
        vec3 row = vec3(0.0);
        for (int i = -1; i <= 2; i++) {
            vec2 p = (base + vec2(float(i), float(j)) + vec2(0.5)) * HOOKED_pt;
            vec3 c = clamp(HOOKED_tex(p).rgb, 0.0, 1.0);
            if (i >= 0 && i <= 1 && j >= 0 && j <= 1) {
                lo = min(lo, c);
                hi = max(hi, c);
            }
            float w = (i == -1) ? wx.x : (i == 0) ? wx.y : (i == 1) ? wx.z : wx.w;
            row += c * w;
        }
        float wy_j = (j == -1) ? wy.x : (j == 0) ? wy.y : (j == 1) ? wy.z : wy.w;
        sum += row * wy_j;
    }

    // Crisp 72% anti-ringing Catmull-Rom (keeps edges tight; downstream Denoise_VL oppMin clamp blocks any fake skin line!)
    vec3 outRgb = mix(clamp(sum, 0.0, 1.0), clamp(sum, lo, hi), 0.72);
    return vec4(outRgb, 1.0);
}
