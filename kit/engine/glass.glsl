#version 300 es
// Liquid glass, part 1: the shape. Every droplet is a distance field, and close droplets flow together.
// All lengths are in dp, so the look is the same on every screen density.
//
// This file does not draw the final picture. It writes down what the glass is like at every point, and that is saved:
//   outLens  which way and how strongly the glass bends the view, and how close the edge is
//   outOver  what lies over that view: colour, shadow and icon
// light.glsl turns both into the picture, again for every frame. That is why the wallpaper flows through the glass
// and the light moves, although a droplet at rest is drawn only once.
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

uniform sampler2D uGlyphs;            // icons of 160 pixels with their room, up to 8 side by side, colours multiplied by alpha
uniform vec2 uSize;                   // screen size in dp
uniform float uPx;                    // pixels per dp
uniform float uMerge;                 // how eagerly droplets join
uniform float uTint;                  // strength of the droplet colour
uniform float uEdge;                  // width of the curved edge
uniform vec4 uBlob[MAX_BLOBS];        // x, y, radius, glyph
uniform vec4 uWarp[MAX_BLOBS];        // inverse stretch matrix
uniform vec4 uShape[MAX_BLOBS];       // uneven outline
uniform vec4 uColor[MAX_BLOBS];       // red, green, blue, press
uniform vec4 uPool;                   // y, bump height, bump x, bump width
uniform vec4 uWave;                   // x, height, phase, reach
uniform float uSway;                  // how far the pool surface leans: up on the right, down on the left

layout(location = 0) out vec4 outLens;
layout(location = 1) out vec4 outOver;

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
    float side = 2.0 / uSize.x;
    y -= uSway * (x * side - 1.0);
    slope -= uSway * side;
    if (uWave.y != 0.0) {
        // Rings that run away from where the surface was hit.
        float from = x - uWave.x;
        float away = sqrt(from * from + 324.0);
        // Fades to exactly nothing at 4.5 times the reach, where the app stops redrawing.
        float fade = uWave.y * max(exp(-abs(from) / uWave.w) - 0.0112, 0.0);
        float turn = away * 0.075 - uWave.z;
        y -= cos(turn) * fade;
        slope += fade * (sin(turn) * 0.075 * from / away + cos(turn) * sign(from) / uWave.w);
    }
    return vec2(y, slope);
}
#endif

// How strongly the glass bends the view at a depth of t, from 0 at the edge to 1 where it is flat.
// This is a lens with a round rim: almost everything happens close to the edge, and the middle stays clear.
float curve(float t) {
    float x = 1.0 - t;
    return 0.55 * (1.0 - sqrt(max(1.0 - x * x, 0.0))) + 0.45 * x * x * x;
}

// Packs a lens: g points out of the glass, s is the strength from 0 to 1.25. Small values keep more detail.
vec2 pack(vec2 g, float s) {
    return -g * sqrt(clamp(s, 0.0, 1.25) / 1.25);
}

void main() {
    vec2 p = vPos;
    float aa = uPx;
    int count = int(vCount + 0.5);

    vec2 lens = vec2(0.0);
    // Up to 0.2: only part of the pixel is glass. From 0.25 to 1: how close the edge is.
    float rim = 0.0;
    float line = 1.0;              // how much of the pixel gets the light on the edge
    mediump vec4 over = vec4(0.0);

#if POOL
    vec2 surface = poolTop(p.x);
    float top = surface.x;
    if (p.y > top - 3.0) {
        float s = surface.y;
        float len = sqrt(1.0 + s * s);
        float d = (top - p.y) / len;
        vec2 g = vec2(s, -1.0) / len;
        float cover = clamp(0.5 - d * aa, 0.0, 1.0);
        float depth = clamp((p.y - uPool.x) / 120.0, 0.0, 1.0);
        mediump float milk = mix(0.30, 0.12, depth);
        mediump vec4 water = vec4(vec3(0.86, 0.97, 1.0) * milk, milk);
        water.rgb += 0.13 * smoothstep(-9.0, -5.0, d) * smoothstep(-1.5, -5.0, d);
        lens = pack(g, 1.2 * curve(clamp(-d / 22.0, 0.0, 1.0))) * cover;
        rim = cover < 1.0 ? 0.2 * cover : 1.0 - 0.75 * clamp(-d / uEdge, 0.0, 1.0);
        over = water * cover;
    }
#endif

    // Join the droplets near this pixel into one surface.
    float D = 1000.0;
    vec2 G = vec2(0.0, 1.0);
    vec2 Q = vec2(0.0);
    mediump vec4 K = vec4(0.0);
    mediump vec4 ink = vec4(0.0);
    mediump float inkShade = 0.0;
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
        float outline = 1.0 + dot(sh, vec4(c2, s2, c3, s3));
        float turn = dot(sh, vec4(-2.0 * s2, 2.0 * c2, -3.0 * s3, 3.0 * c3));
        float d = (l - outline) * b.z;
        vec2 g = normalize(inv * (u - vec2(-u.y, u.x) * turn / max(l, 0.35)));
        float h;
        D = merge(D, d, uMerge, h);
        G = mix(G, g, h);
        Q = mix(Q, q, h);
        K = mix(K, uColor[i], h);
        mediump vec4 mark = vec4(0.0);
        mediump float shade = 0.0;
        vec2 cell = local / 33.6 + 0.5;
        // Every icon has some empty room around it, an eighth of its size, for its shadow.
        if (b.w >= 0.0 && cell.x > -0.125 && cell.x < 1.125 && cell.y > -0.125 && cell.y < 1.125) {
            vec2 at = vec2(mod(b.w, 8.0), floor(b.w / 8.0));
            // A home page has a sheet of 8 x 8, and a row of the list only has its own icons.
            vec2 one = 160.0 / vec2(textureSize(uGlyphs, 0));
            mark = textureLod(uGlyphs, (at + 0.1 + 0.8 * cell) * one, 0.0);
#if QUALITY > 0
            // The icon floats in the glass, so it throws a soft shadow of its own.
            vec2 under = clamp(cell - vec2(0.0, 0.045), -0.09, 1.09);
            shade = textureLod(uGlyphs, (at + 0.1 + 0.8 * under) * one, 3.0).a;
#endif
        }
        ink = mix(ink, mark, h);
        inkShade = mix(inkShade, shade, h);
    }

    if (D < SHADOW_REACH) {
        // Before normalising, G fades out halfway between droplets, which keeps shadows seamless.
        float press = K.w;
        float ds = D - (8.0 + 5.0 * press) * G.y;
        G = normalize(G + vec2(0.0, 0.00001));
        // A soft shadow below, deeper under a droplet that is lifted, and a thin dark line that sets the edge apart.
        mediump float dark = (0.38 + 0.10 * press) * (1.0 - smoothstep(-8.0, 14.0, ds));
        dark = 1.0 - (1.0 - dark) * (1.0 - 0.30 * (1.0 - smoothstep(0.0, 2.6, D)));
        over = vec4(over.rgb * (1.0 - dark), 1.0 - (1.0 - over.a) * (1.0 - dark));

        float cover = clamp(0.5 - D * aa, 0.0, 1.0);
        if (cover > 0.0) {
            float deep = clamp(-D / uEdge, 0.0, 1.0);
            // The colour is in the glass, so it is strongest where the glass is thick.
            mediump float tint = uTint * mix(0.40, 1.0, deep);
            mediump vec4 body = vec4(K.rgb * tint, tint);
            // A soft reflection of the sky near the top left.
            float gloss = 0.40 * smoothstep(1.0, 0.0, length((Q - vec2(-0.40, -0.80)) / vec2(1.55, 1.05)));
            body = vec4(mix(body.rgb, vec3(1.0), gloss), 1.0 - (1.0 - body.a) * (1.0 - gloss));
            mediump float under = 0.34 * inkShade * (1.0 - ink.a);
            body = vec4(body.rgb * (1.0 - under), 1.0 - (1.0 - body.a) * (1.0 - under));
            body = vec4(body.rgb * (1.0 - ink.a) + ink.rgb, 1.0 - (1.0 - body.a) * (1.0 - ink.a));
            over = mix(over, body, cover);
            // A lifted droplet is thicker glass, so it bends more.
            lens = mix(lens, pack(G, curve(deep) * (1.0 + 0.25 * press)), cover);
            if (cover == 1.0) {
                rim = 1.0 - 0.75 * deep;
            } else if (rim < 0.225) {
                rim = max(rim, 0.2 * cover);
            } else {
                // The edge of a droplet with water behind it.
                rim = 1.0;
                line = cover;
            }
        }
    }
    // 512 of 1023 stands for exactly no bending.
    outLens = vec4((lens * 511.0 + 512.0) / 1023.0, rim, line);
    outOver = over;
}
