#version 300 es
// Dots, part 2: the lamps. Runs for the whole screen in every frame, on what glass.glsl has saved.
// The screen is a fixed grid of lamps. Each one takes the brightness of one point of the picture under it, so pages,
// icons and light pass through the lamps, and the lamps never move. It is made from engine/light.glsl.
//
// The app sets three switches:
//   QUALITY  2 full, 1 lite, 0 flat
//   SLIDE    1 while the home pages move
//   LIST     1 while the page with all apps lies over a home page
precision highp float;

in vec2 vPos;                         // in dp, with 0,0 at the top left
out vec4 outColor;

uniform sampler2D uWall;
uniform sampler2D uLens;              // the page at rest, or the dock while pages move
uniform sampler2D uOver;
uniform vec2 uSize;                   // screen size in dp
uniform vec4 uLight;                  // direction towards the light, its strength, and how much of the page has formed
uniform vec2 uLean;                   // how far the phone is tilted, in dp
uniform vec4 uTouch[2];               // light under the finger: x, y, how far it reaches, strength

#if SLIDE
uniform vec4 uSlide;                  // how far the first page has gone, how much it bends, the finger's height, the line above the dock
uniform vec4 uHas;                    // whether there is a first and a second page, and the scale of their texts, or 0
uniform sampler2D uLensA;
uniform sampler2D uOverA;
uniform sampler2D uFrontA;
uniform sampler2D uLensB;
uniform sampler2D uOverB;
uniform sampler2D uFrontB;
#endif

#if LIST
uniform vec4 uEdge;                   // the sheet's edge: how far down, how far it bulges and where, and how much of the sheet is out
uniform vec4 uList;                   // in pixels: where the list begins, how far it has scrolled, height of a row; and rows in the pictures
uniform float uRows;                  // how many rows the list has
uniform sampler2D uLensA;             // rows of the list. After the last place, the next row is in the first one again
uniform sampler2D uOverA;
uniform sampler2D uFrontA;
#endif

const vec3 WHITE = vec3(0.957, 0.957, 0.945);

float hash(vec2 p) {
    p = fract(p * vec2(123.34, 456.21));
    p += dot(p, p + 45.32);
    return fract(p.x * p.y);
}

vec4 pick(sampler2D from, vec2 at) {
    ivec2 size = textureSize(from, 0);
    return texelFetch(from, clamp(ivec2(at), ivec2(0), size - 1), 0);
}

#if LIST
// How far a point in dp is above the sheet's edge. Negative on the sheet.
float above(vec2 p) {
    if (uEdge.w >= 1.0) return -100.0;
    float far = min(abs(p.x - uEdge.z) / 150.0, 1.0);
    float up = 1.0 - far * far * far * (far * (far * 6.0 - 15.0) + 10.0);
    return uEdge.x - uEdge.y * up - p.y;
}
#endif

// What lies under a point, in pixels from the top left: its colour multiplied by alpha, and whether the lamps are small there.
vec4 under(vec2 at, float px, out float small) {
    vec2 screen = uSize * px;
    vec4 over = vec4(0.0);
    small = 0.0;
#if SLIDE
    vec2 p = at / px;
    if (p.y < uSlide.w) {
        // The page follows the finger, and its ends lag behind.
        float far = (p.y - uSlide.z) / uSize.y;
        float x = (p.x + uSlide.x * uSize.x - uSlide.y * far * far / (far * far + 0.05)) / uSize.x;
        vec2 from = vec2(fract(x), 1.0 - p.y / uSize.y);
        if (x >= 0.0 && x < 1.0 && uHas.x > 0.5) {
            vec2 size = vec2(textureSize(uOverA, 0));
            over = pick(uOverA, from * size);
            small = pick(uLensA, from * size).z;
        } else if (x >= 1.0 && x < 2.0 && uHas.y > 0.5) {
            vec2 size = vec2(textureSize(uOverB, 0));
            over = pick(uOverB, from * size);
            small = pick(uLensB, from * size).z;
        }
        return over;
    }
#elif LIST
    float d = above(at / px);
    if (d <= 0.0) {
        float down = at.y - uList.x;
        float y = down + uList.y;
        float row = floor(y / uList.z);
        over = vec4(WHITE * 0.035, 1.0);
        if (down > 0.0 && row < uRows) {
            float part = y - row * uList.z;
            // The icons of a row are saved with their top up.
            vec2 from = vec2(at.x, mod(row, uList.w) * uList.z + uList.z - part);
            vec4 icon = pick(uOverA, from);
            // Rows go dark before they reach the search line.
            float shown = smoothstep(0.0, 18.0 * px, down) * smoothstep(0.10, 0.60, uEdge.w);
            over.rgb = mix(over.rgb, icon.rgb + over.rgb * (1.0 - icon.a), shown);
            small = pick(uLensA, from).z * step(0.02, shown);
        }
        // Its edge is a row of bright lamps, which go out as the sheet reaches its place.
        if (d > -4.4) over.rgb = WHITE * mix(0.95, 0.035, uEdge.w * uEdge.w * uEdge.w);
        return over;
    }
#endif
    vec2 from = vec2(at.x, screen.y - at.y);
    over = pick(uOver, from);
    small = pick(uLens, from).z;
    return over;
}

void main() {
    float px = float(textureSize(uLens, 0).x) / uSize.x;
    // Lamps are a whole number of pixels wide, so all of them look the same. A large one takes the place of four small ones.
    float fine = max(floor(2.0 * px + 0.5), 3.0);
    float wide = fine * 2.0;
    vec2 here = vPos * px;
    vec2 cell = floor(here / wide);
    vec2 middle = (cell + 0.5) * wide;
    float small;
    vec4 over = under(middle, px, small);
    if (small > 0.5) {
        wide = fine;
        cell = floor(here / fine);
        middle = (cell + 0.5) * fine;
        over = under(middle, px, small);
        // The ring is made of large lamps only.
        if (small < 0.5) over = vec4(0.0, 0.0, 0.0, 1.0);
    }

    // When a page appears, its lamps come on one after the other.
    float laid = clamp(uLight.w * 1.6 - 0.6 * hash(cell), 0.0, 1.0);
    vec3 c = over.rgb * laid;
    float open = 1.0 - over.a * laid;
    vec2 p = middle / px;
    if (open > 0.0) {
        // Tilting the phone moves the wallpaper under the lamps.
        vec3 wall = textureLod(uWall, clamp((p + uLean * 1.4) / uSize, 0.0, 1.0), 3.0).rgb;
        float grey = dot(wall, vec3(0.299, 0.587, 0.114));
        c += WHITE * (0.050 + 0.72 * grey) * open;
    }

    // The finger lights the lamps around it.
    for (int i = 0; i < 2; i++) {
        if (uTouch[i].w <= 0.0) continue;
        vec2 to = p - uTouch[i].xy;
        c += WHITE * exp(-dot(to, to) / (uTouch[i].z * uTouch[i].z)) * uTouch[i].w * 0.42;
    }

    // A brighter lamp is also a larger one.
    float level = clamp(max(c.r, max(c.g, c.b)), 0.0, 1.0);
    float radius = wide * mix(0.17, 0.455, sqrt(level));
    float lamp = clamp(radius + 0.5 - length(here - middle), 0.0, 1.0);
    c = c * lamp + vec3(0.012);

#if SLIDE
    // Names and the clock stay sharp.
    vec2 uv = vPos / uSize;
    float hold = smoothstep(uSlide.w - 5.0, uSlide.w + 5.0, vPos.y);
    if (hold < 1.0) {
        float far = (vPos.y - uSlide.z) / uSize.y;
        float x = uv.x + uSlide.x - uSlide.y * far * far / (far * far + 0.05) / uSize.x;
        vec4 words = vec4(0.0);
        if (x >= 0.0 && x < 1.0 && uHas.x > 0.5 && uHas.z > 0.0) words = textureLod(uFrontA, vec2(fract(x), uv.y * uHas.z), 0.0);
        if (x >= 1.0 && x < 2.0 && uHas.y > 0.5 && uHas.w > 0.0) words = textureLod(uFrontB, vec2(fract(x), uv.y * uHas.w), 0.0);
        words *= 1.0 - hold;
        c = words.rgb + c * (1.0 - words.a);
    }
#elif LIST
    float down = here.y - uList.x;
    float row = floor((down + uList.y) / uList.z);
    if (down > 0.0 && row < uRows && above(vPos) < 0.0) {
        float part = down + uList.y - row * uList.z;
        vec4 words = pick(uFrontA, vec2(here.x, mod(row, uList.w) * uList.z + part)) * smoothstep(0.0, 18.0 * px, down);
        c = words.rgb + c * (1.0 - words.a);
    }
#endif
    outColor = vec4(clamp(c, 0.0, 1.0), 1.0);
}
