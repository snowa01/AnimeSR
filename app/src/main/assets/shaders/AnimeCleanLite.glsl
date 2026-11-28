// Mirror AnimeClean Lite — Pre-Upscale Edge-Preserving Luma + Chroma Deblock/Denoise
// Pass 1 (LUMA): removes H.264 8x8 blocks & mosquito ringing around black lines while keeping crisp ink intact.
// Pass 2 (CHROMA): removes 4:2:0 color smear & rainbow/purple fringes along outlines BEFORE CfL chroma upscale!

//!HOOK LUMA
//!BIND HOOKED
//!DESC Mirror Pre-Clean Lite (Luma Deblock)

vec4 hook() {
    float c = clamp(HOOKED_tex(HOOKED_pos).r, 0.0, 1.0);

    float n1 = clamp(HOOKED_texOff(vec2( 0.0, -1.0)).r, 0.0, 1.0);
    float n3 = clamp(HOOKED_texOff(vec2(-1.0,  0.0)).r, 0.0, 1.0);
    float n4 = clamp(HOOKED_texOff(vec2( 1.0,  0.0)).r, 0.0, 1.0);
    float n6 = clamp(HOOKED_texOff(vec2( 0.0,  1.0)).r, 0.0, 1.0);
    float n0 = clamp(HOOKED_texOff(vec2(-1.0, -1.0)).r, 0.0, 1.0);
    float n2 = clamp(HOOKED_texOff(vec2( 1.0, -1.0)).r, 0.0, 1.0);
    float n5 = clamp(HOOKED_texOff(vec2(-1.0,  1.0)).r, 0.0, 1.0);
    float n7 = clamp(HOOKED_texOff(vec2( 1.0,  1.0)).r, 0.0, 1.0);

    // Ultra-tight range sigma (~5.5/255): keeps base fills spotless while NEVER softening black line edges!
    const float invSigma2 = 1.0 / (0.022 * 0.022);
    float acc = c * 1.6;
    float wSum = 1.6;

    float d, w;
    d = n1 - c; w = exp(-(d * d) * invSigma2) * 1.0;  acc += n1 * w; wSum += w;
    d = n3 - c; w = exp(-(d * d) * invSigma2) * 1.0;  acc += n3 * w; wSum += w;
    d = n4 - c; w = exp(-(d * d) * invSigma2) * 1.0;  acc += n4 * w; wSum += w;
    d = n6 - c; w = exp(-(d * d) * invSigma2) * 1.0;  acc += n6 * w; wSum += w;

    d = n0 - c; w = exp(-(d * d) * invSigma2) * 0.6;  acc += n0 * w; wSum += w;
    d = n2 - c; w = exp(-(d * d) * invSigma2) * 0.6;  acc += n2 * w; wSum += w;
    d = n5 - c; w = exp(-(d * d) * invSigma2) * 0.6;  acc += n5 * w; wSum += w;
    d = n7 - c; w = exp(-(d * d) * invSigma2) * 0.6;  acc += n7 * w; wSum += w;

    return vec4(clamp(acc / wSum, 0.0, 1.0), 0.0, 0.0, 1.0);
}

//!HOOK CHROMA
//!BIND HOOKED
//!DESC Mirror Pre-Clean Lite (Chroma De-Fringe)

vec4 hook() {
    vec2 c = clamp(HOOKED_tex(HOOKED_pos).rg, 0.0, 1.0);

    vec2 n1 = clamp(HOOKED_texOff(vec2( 0.0, -1.0)).rg, 0.0, 1.0);
    vec2 n3 = clamp(HOOKED_texOff(vec2(-1.0,  0.0)).rg, 0.0, 1.0);
    vec2 n4 = clamp(HOOKED_texOff(vec2( 1.0,  0.0)).rg, 0.0, 1.0);
    vec2 n6 = clamp(HOOKED_texOff(vec2( 0.0,  1.0)).rg, 0.0, 1.0);
    vec2 n0 = clamp(HOOKED_texOff(vec2(-1.0, -1.0)).rg, 0.0, 1.0);
    vec2 n2 = clamp(HOOKED_texOff(vec2( 1.0, -1.0)).rg, 0.0, 1.0);
    vec2 n5 = clamp(HOOKED_texOff(vec2(-1.0,  1.0)).rg, 0.0, 1.0);
    vec2 n7 = clamp(HOOKED_texOff(vec2( 1.0,  1.0)).rg, 0.0, 1.0);

    // Bilateral chroma filter wipes 4:2:0 H.264 color blotches without bleeding across real color boundaries
    const float invSigma2 = 1.0 / (0.042 * 0.042);
    vec2 acc = c * 1.4;
    float wSum = 1.4;

    vec2 d; float w;
    d = n1 - c; w = exp(-dot(d, d) * invSigma2) * 1.0;  acc += n1 * w; wSum += w;
    d = n3 - c; w = exp(-dot(d, d) * invSigma2) * 1.0;  acc += n3 * w; wSum += w;
    d = n4 - c; w = exp(-dot(d, d) * invSigma2) * 1.0;  acc += n4 * w; wSum += w;
    d = n6 - c; w = exp(-dot(d, d) * invSigma2) * 1.0;  acc += n6 * w; wSum += w;

    d = n0 - c; w = exp(-dot(d, d) * invSigma2) * 0.6;  acc += n0 * w; wSum += w;
    d = n2 - c; w = exp(-dot(d, d) * invSigma2) * 0.6;  acc += n2 * w; wSum += w;
    d = n5 - c; w = exp(-dot(d, d) * invSigma2) * 0.6;  acc += n5 * w; wSum += w;
    d = n7 - c; w = exp(-dot(d, d) * invSigma2) * 0.6;  acc += n7 * w; wSum += w;

    return vec4(clamp(acc / wSum, 0.0, 1.0), 0.0, 1.0);
}
