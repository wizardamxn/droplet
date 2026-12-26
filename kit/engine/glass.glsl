#version 300 es
// Liquid glass. Every droplet is a distance field; close droplets flow together.
// All lengths are in dp, so the look is the same on every screen density.
//
// The app compiles this file several times and sets two switches each time:
//   QUALITY  2 full, 1 lite, 0 flat
//   POOL     1 for the part of the screen that can show the pool, 0 elsewhere
// It also sets MAX_BLOBS, the most droplets a theme can have.
//
// To change the glass for one theme, copy this file into that theme's folder and edit the copy.
precision highp float;
precision highp int;

in vec2 vPos;
flat in vec4 vNearA;     // which droplets can touch this tile
flat in vec4 vNearB;
flat in float vCount;

uniform sampler2D uWall;
uniform sampler2D uGlyphs;            // 8 x 8 sheet of icons, colours multiplied by alpha
uniform vec2 uSize;                   // screen size in dp
uniform float uPx;                    // pixels per dp
uniform float uMerge;                 // how eagerly droplets join
uniform float uBend;                  // how far the edge bends the wallpaper
uniform float uBlur;                  // blur inside the glass, as a mipmap level
uniform float uSplit;                 // rainbow fringe at the edge
uniform float uTint;                  // strength of the droplet colour
uniform float uEdge;                  // width of the curved edge
uniform vec4 uBlob[MAX_BLOBS];        // x, y, radius, glyph
uniform vec4 uWarp[MAX_BLOBS];        // inverse stretch matrix
uniform vec4 uShape[MAX_BLOBS];       // uneven outline
uniform vec4 uColor[MAX_BLOBS];       // red, green, blue, press
uniform vec4 uPool;                   // y, bump height, bump x, bump width
uniform vec4 uWave;                   // x, height, phase, reach

out vec4 outColor;

const vec2 LIGHT = vec2(-0.45, -0.893);
const float SHADOW_REACH = 22.0;

float merge(float a, float b, float k, out float h) {
    h = clamp(0.5 + 0.5 * (a - b) / k, 0.0, 1.0);
    return mix(a, b, h) - k * h * (1.0 - h);
}

#if POOL
// Height of the pool surface at x, and how steep it is there.
vec2 poolTop(float x) {
    float b = (x - uPool.z) / uPool.w;
    float bump = uPool.y * exp(-b * b * abs(b));
    float y = uPool.x - bump + 5.0 * cos(x * 0.0322);
    float slope = 3.0 * b * abs(b) / uPool.w * bump - 0.161 * sin(x * 0.0322);
    if (uWave.y != 0.0) {
        float away = abs(x - uWave.x);
        // Fades to exactly nothing at 4.5 times the reach, where the app stops redrawing.
        float fade = uWave.y * max(exp(-away / uWave.w) - 0.0112, 0.0);
        float s = sin(away * 0.075 - uWave.z);
        y += s * fade;
        slope += sign(x - uWave.x) * fade * (0.075 * cos(away * 0.075 - uWave.z) - s / uWave.w);
    }
    return vec2(y, slope);
}
#endif

// What you see through the glass at p, where g points out of the droplet.
mediump vec3 through(vec2 p, vec2 g, float d, float edge, float bend, float blur) {
#if QUALITY == 0
    return textureLod(uWall, p / uSize, 0.0).rgb;
#else
    float t = clamp(-d / edge, 0.0, 1.0);
    float slope = 1.0 - sqrt(max(1.0 - (1.0 - t) * (1.0 - t), 0.0));
    vec2 shift = -g * slope * bend;
    float lod = mix(blur * 0.45, blur, t);
#if QUALITY == 2
    if (t < 1.0) {
        return vec3(
            textureLod(uWall, (p + shift * (1.0 - uSplit)) / uSize, lod).r,
            textureLod(uWall, (p + shift) / uSize, lod).g,
            textureLod(uWall, (p + shift * (1.0 + uSplit)) / uSize, lod).b);
    }
#endif
    return textureLod(uWall, (p + shift) / uSize, lod).rgb;
#endif
}

void main() {
    vec2 p = vPos;
    float aa = uPx;

    mediump vec3 c = textureLod(uWall, p / uSize, 0.0).rgb;
    int count = int(vCount + 0.5);

#if POOL
    vec2 surface = poolTop(p.x);
    float top = surface.x;
    if (p.y > top - 3.0) {
        float s = surface.y;
        float len = sqrt(1.0 + s * s);
        float d = (top - p.y) / len;
        vec2 g = vec2(s, -1.0) / len;
        mediump vec3 glass = through(p, g, d, 22.0, uBend * 1.2, uBlur);
        float depth = clamp((p.y - uPool.x) / 120.0, 0.0, 1.0);
        glass = mix(glass, vec3(0.86, 0.97, 1.0), mix(0.30, 0.12, depth));
        glass += 0.13 * smoothstep(-9.0, -5.0, d) * smoothstep(-1.5, -5.0, d);
        glass = mix(glass, vec3(1.0), 0.82 * smoothstep(-1.7, -0.7, d));
        c = mix(c, glass, clamp(0.5 - d * aa, 0.0, 1.0));
    }
#endif

    // Join the droplets near this pixel into one surface.
    float D = 1000.0;
    vec2 G = vec2(0.0, 1.0);
    vec2 Q = vec2(0.0);
    mediump vec4 K = vec4(0.0);
    mediump vec4 ink = vec4(0.0);
    for (int n = 0; n < count; n++) {
        int i = int((n < 4 ? vNearA[n] : vNearB[n - 4]) + 0.5);
        vec4 b = uBlob[i];
        vec4 w = uWarp[i];
        vec4 sh = uShape[i];
        mat2 inv = mat2(w.xy, w.zw);
        vec2 local = inv * (p - b.xy);
        vec2 q = local / b.z;
        float l = max(length(q), 0.0001);
        vec2 u = q / l;
        float c2 = u.x * u.x - u.y * u.y;
        float s2 = 2.0 * u.x * u.y;
        float c3 = u.x * c2 - u.y * s2;
        float s3 = u.y * c2 + u.x * s2;
        float rim = 1.0 + dot(sh, vec4(c2, s2, c3, s3));
        float turn = dot(sh, vec4(-2.0 * s2, 2.0 * c2, -3.0 * s3, 3.0 * c3));
        float d = (l - rim) * b.z;
        vec2 g = normalize(inv * (u - vec2(-u.y, u.x) * turn / max(l, 0.35)));
        float h;
        D = merge(D, d, uMerge, h);
        G = mix(G, g, h);
        Q = mix(Q, q, h);
        K = mix(K, uColor[i], h);
        mediump vec4 mark = vec4(0.0);
        vec2 cell = local / 33.6 + 0.5;
        if (b.w >= 0.0 && cell.x > 0.0 && cell.x < 1.0 && cell.y > 0.0 && cell.y < 1.0) {
            vec2 at = vec2(mod(b.w, 8.0), floor(b.w / 8.0));
            mark = textureLod(uGlyphs, (at + cell) * 0.125, 0.0);
        }
        ink = mix(ink, mark, h);
    }

    // How solid the glass is here. While the pages move, only this part of the picture moves with them.
    float solidity = 0.0;

    if (D < SHADOW_REACH) {
        // Before normalising, G fades out halfway between droplets, which keeps shadows seamless.
        float ds = D - 8.0 * G.y;
        G = normalize(G + vec2(0.0, 0.00001));
        c *= 1.0 - 0.40 * (1.0 - smoothstep(-8.0, 14.0, ds));

        float cover = clamp(0.5 - D * aa, 0.0, 1.0);
        if (cover > 0.0) {
            mediump vec3 glass = through(p, G, D, uEdge, uBend, uBlur);
            float deep = clamp(-D / uEdge, 0.0, 1.0);
            mediump vec3 body = mix(glass * 1.08, K.rgb, uTint * mix(0.40, 1.0, deep));
            body += K.w * 0.10;

            // Soft window reflection near the top left, light pooling at the bottom.
            float gloss = smoothstep(1.0, 0.0, length((Q - vec2(-0.40, -0.80)) / vec2(1.55, 1.05)));
            body = mix(body, vec3(1.0), 0.62 * gloss);
            body += 0.20 * smoothstep(0.25, 1.05, Q.y) * (1.0 - deep * 0.6);

            float facing = dot(G, LIGHT);
            float shine = 0.30 + 0.70 * pow(max(facing, 0.0), 1.6) + 0.45 * pow(max(-facing, 0.0), 3.0);
            float line = smoothstep(-1.9, -0.7, D);
            float halo = smoothstep(-7.0, -0.5, D) * 0.22;
            body = mix(body, vec3(1.0), clamp(line * shine * 0.9 + halo * shine, 0.0, 1.0));

            body = clamp(body, 0.0, 1.0) * (1.0 - ink.a) + ink.rgb;
            c = mix(c, body, cover);
            solidity = cover;
        }
    }
    outColor = vec4(c, solidity);
}
