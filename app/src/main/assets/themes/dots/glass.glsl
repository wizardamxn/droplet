#version 300 es
// Dots, part 1: what the lamps show. It is made from engine/glass.glsl, and droplets still flow together as they do there.
//
// This file does not draw lamps. It writes down how bright and in which colour every point should be, and that is saved:
//   outLens  blue: whether the small lamps are used here
//   outOver  the colour, multiplied by alpha. Alpha is how much of the wallpaper it hides
// light.glsl reads one point of it for every lamp, again for every frame. So the lamps stay where they are, and
// everything else moves under them.
//
// The app compiles this file with these switches set:
//   QUALITY  2 full, 1 lite, 0 flat
//   POOL     1 for the part of the screen that can show the pool, 0 elsewhere
// It also sets MAX_BLOBS, the most droplets a theme can have.
precision highp float;
precision highp int;

in vec2 vPos;
flat in vec4 vNearA;     // which droplets can touch this tile
flat in vec4 vNearB;
flat in float vCount;

uniform sampler2D uGlyphs;            // icons of 160 pixels with their room, up to 8 side by side, colours multiplied by alpha
uniform vec2 uSize;                   // screen size in dp
uniform float uMerge;                 // how eagerly droplets join
uniform vec4 uBlob[MAX_BLOBS];        // x, y, radius, glyph
uniform vec4 uWarp[MAX_BLOBS];        // inverse stretch matrix
uniform vec4 uShape[MAX_BLOBS];       // uneven outline
uniform vec4 uColor[MAX_BLOBS];       // red, green, blue, press
uniform vec4 uPool;                   // y, bump height, bump x, bump width
uniform vec4 uWave;                   // x, height, phase, reach
uniform float uSway;                  // how far the pool surface leans: up on the right, down on the left

layout(location = 0) out vec4 outLens;
layout(location = 1) out vec4 outOver;

const vec3 WHITE = vec3(0.957, 0.957, 0.945);
const vec3 RED = vec3(1.0, 0.227, 0.125);
const float RING = 4.4;               // one row of large lamps
const float REACH = 20.0;             // how far a droplet darkens the wallpaper around it
const float ICON = 1.46;              // width of an icon, measured in radii of its droplet

float merge(float a, float b, float k, out float h) {
    h = clamp(0.5 + 0.5 * (a - b) / k, 0.0, 1.0);
    return mix(a, b, h) - k * h * (1.0 - h);
}

// How bright a colour looks.
float shine(vec3 c) {
    return mix(dot(c, vec3(0.299, 0.587, 0.114)), max(c.r, max(c.g, c.b)), 0.15);
}

void main() {
    vec2 p = vPos;
    int count = int(vCount + 0.5);
    vec4 over = vec4(0.0);
    float small = 0.0;

#if POOL
    // The surface is a bright line of lamps, with fainter ones below it.
    float b = (p.x - uPool.z) / uPool.w;
    float top = uPool.x - uPool.y * exp(-b * b * abs(b)) + 5.0 * cos(p.x * 0.0322) - uSway * (p.x * 2.0 / uSize.x - 1.0);
    if (uWave.y != 0.0) {
        float from = p.x - uWave.x;
        top -= cos(sqrt(from * from + 324.0) * 0.075 - uWave.z) * uWave.y * max(exp(-abs(from) / uWave.w) - 0.0112, 0.0);
    }
    if (p.y > top) {
        float deep = (p.y - top) / RING;
        over = vec4(WHITE * (deep < 1.0 ? 0.62 : 0.16 * exp(-deep * 0.16)), 1.0);
    }
#endif

    // Join the droplets near this point into one surface.
    float D = 1000.0;
    vec4 K = vec4(0.0);
    vec4 ink = vec4(0.0);
    for (int n = 0; n < count; n++) {
        int i = int((n < 4 ? vNearA[n] : vNearB[n - 4]) + 0.5);
        vec4 b = uBlob[i];
        vec4 w = uWarp[i];
        vec4 sh = uShape[i];
        vec2 local = mat2(w.xy, w.zw) * (p - b.xy);
        vec2 q = local / b.z;
        float l = max(length(q), 0.0001);
        vec2 u = q / l;
        float c2 = u.x * u.x - u.y * u.y;
        float s2 = 2.0 * u.x * u.y;
        float outline = 1.0 + dot(sh, vec4(c2, s2, u.x * c2 - u.y * s2, u.y * c2 + u.x * s2));
        float h;
        D = merge(D, (l - outline) * b.z, uMerge, h);
        K = mix(K, uColor[i], h);
        vec4 mark = vec4(0.0);
        vec2 cell = q / ICON + 0.5;
        // Every icon has some empty room around it, an eighth of its size.
        if (b.w >= 0.0 && cell.x > -0.06 && cell.x < 1.06 && cell.y > -0.06 && cell.y < 1.06) {
            vec2 place = vec2(mod(b.w, 8.0), floor(b.w / 8.0));
            vec2 one = 160.0 / vec2(textureSize(uGlyphs, 0));
            vec2 at = (place + 0.1 + 0.8 * cell) * one;
            // One lamp shows about 6 pixels of the icon, so read it that soft.
            vec4 c = textureLod(uGlyphs, at, 2.1);
            float bright = shine(c.rgb);
#if QUALITY > 0
            // What is brighter than the icon as a whole is lit, and the rest stays dim, so its sign can be read.
            vec4 whole = textureLod(uGlyphs, (place + vec2(0.35, 0.35)) * one, 5.0)
                + textureLod(uGlyphs, (place + vec2(0.65, 0.35)) * one, 5.0)
                + textureLod(uGlyphs, (place + vec2(0.35, 0.65)) * one, 5.0)
                + textureLod(uGlyphs, (place + vec2(0.65, 0.65)) * one, 5.0);
            float usual = shine(whole.rgb) / max(whole.a, 0.01);
            // A bright icon with a dark sign is the other way round.
            float base = mix(0.20, 0.72, smoothstep(0.58, 0.82, usual));
            float apart = clamp(base * c.a + 3.6 * (bright - usual * c.a), 0.07 * c.a, c.a);
            // The theme's own drawings are white already.
            bright = mix(apart, bright, smoothstep(0.96, 0.99, usual));
#endif
            // The lamps have the icon's own colours, and light up a little more under a finger.
            float top = max(c.r, max(c.g, c.b));
            float level = mix(bright, max(bright, top), 0.55 + 0.45 * clamp(uColor[i].w, 0.0, 1.0));
            mark = vec4(c.rgb * level / max(top, 0.06), c.a);
        }
        ink = mix(ink, mark, h);
    }

    if (D < REACH) {
        // The wallpaper goes dark around a droplet.
        float dark = 1.0 - smoothstep(RING, REACH, D);
        over = vec4(over.rgb * (1.0 - dark), 1.0 - (1.0 - over.a) * (1.0 - dark));
        if (D < RING) {
            if (D >= 0.0) {
                // Lamps that only just touch the ring are fainter, which makes it look round.
                float line = 1.0 - smoothstep(1.7, 3.3, abs(D - 1.9));
                over = vec4(RED * 0.38 * line, 1.0);
            } else {
                small = 1.0;
                over = vec4(ink.rgb + WHITE * 0.05 * (1.0 - ink.a), 1.0);
            }
        }
    }
    outLens = vec4(512.0 / 1023.0, 512.0 / 1023.0, small, 1.0);
    outOver = clamp(over, 0.0, 1.0);
}
