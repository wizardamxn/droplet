#version 300 es
// Liquid glass, part 2: the light. Runs for the whole screen in every frame, on what glass.glsl has saved.
// It bends the wallpaper through the glass and lights the edges, so both can change all the time at little cost.
//
// The app sets three switches:
//   QUALITY  2 full, 1 lite, 0 flat
//   SLIDE    1 while the home pages move
//   LIST     1 while the page with all apps lies over a home page
//
// Where a page at rest has no glass and no shadow at all, the app draws the plain wallpaper by itself, which is cheaper.
//
// To change the light for one theme, copy this file into that theme's folder and edit the copy.
precision highp float;

in vec2 vPos;                         // in dp, with 0,0 at the top left
out vec4 outColor;

uniform sampler2D uWall;
uniform sampler2D uLens;              // the page at rest, or the dock while pages move
uniform sampler2D uOver;
uniform vec2 uSize;                   // screen size in dp
uniform vec4 uGlass;                  // bend, blur as a mipmap level, rainbow fringe, width of the curved edge
uniform vec4 uLight;                  // direction towards the light, its strength, and how much of the glass has formed
uniform vec2 uLean;                   // how far the view inside the glass is pushed aside, in dp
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
// All apps are on a second sheet of glass that is pulled up over the home page. The wallpaper is blurred behind it, and
// its droplets are windows to the real one.
uniform float uPx;                    // pixels per dp
uniform vec4 uEdge;                   // the sheet's edge: how far down, how far it bulges and where, and how much of the sheet is out
uniform vec4 uShade;                  // colour of the sheet, and how strong it is
uniform vec4 uList;                   // in pixels: where the list begins, how far it has scrolled, height of a row; and rows in the pictures
uniform float uRows;                  // how many rows the list has
uniform sampler2D uSoft;              // the blurred wallpaper
uniform sampler2D uLensA;             // rows of the list. After the last place, the next row is in the first one again
uniform sampler2D uOverA;
uniform sampler2D uFrontA;

const float WINDOW = 0.80;            // how clearly the droplets show the wallpaper

// How clearly this point shows it. 1 is off the sheet.
float window = 1.0;
#endif

const vec4 NOTHING = vec4(512.0 / 1023.0, 512.0 / 1023.0, 0.0, 1.0);

#if SLIDE
// The numbers about the glass cannot be mixed like colours, so take the nearest ones.
vec4 near(sampler2D from, vec2 at) {
    ivec2 size = textureSize(from, 0);
    return texelFetch(from, clamp(ivec2(at * vec2(size)), ivec2(0), size - 1), 0);
}
#endif

vec3 view(vec2 at, float lod) {
#if LIST
    if (window < 1.0) {
        vec3 sheet = mix(textureLod(uSoft, at / uSize, 0.0).rgb, uShade.rgb, uShade.a);
        return window <= 0.0 ? sheet : mix(sheet, textureLod(uWall, at / uSize, lod).rgb, window);
    }
#endif
    return textureLod(uWall, at / uSize, lod).rgb;
}

void main() {
    vec4 lens = NOTHING;
    vec4 over = vec4(0.0);

#if SLIDE || LIST
    vec4 words = vec4(0.0);
#endif
#if SLIDE
    vec2 uv = vPos / uSize;
    // Below the line the dock stays where it is.
    float hold = smoothstep(uSlide.w - 5.0, uSlide.w + 5.0, vPos.y);
    if (hold < 1.0) {
        // The page follows the finger, and its ends lag behind.
        float far = (vPos.y - uSlide.z) / uSize.y;
        float x = uv.x + uSlide.x - uSlide.y * far * far / (far * far + 0.05) / uSize.x;
        vec2 at = vec2(fract(x), 1.0 - uv.y);
        if (x >= 0.0 && x < 1.0 && uHas.x > 0.5) {
            lens = near(uLensA, at);
            over = textureLod(uOverA, at, 0.0);
            if (uHas.z > 0.0) words = textureLod(uFrontA, vec2(at.x, uv.y * uHas.z), 0.0);
        } else if (x >= 1.0 && x < 2.0 && uHas.y > 0.5) {
            lens = near(uLensB, at);
            over = textureLod(uOverB, at, 0.0);
            if (uHas.w > 0.0) words = textureLod(uFrontB, vec2(at.x, uv.y * uHas.w), 0.0);
        }
    }
    if (hold > 0.0) {
        ivec2 here = ivec2(gl_FragCoord.xy);
        if (hold > 0.5) lens = texelFetch(uLens, here, 0);
        over = mix(over, texelFetch(uOver, here, 0), hold);
        words *= 1.0 - hold;
    }
#elif LIST
    float grown = 1.0;
    float shown = 1.0;
    float cover = 1.0;
    float d = -100.0;
    float slope = 0.0;
    if (uEdge.w < 1.0) {
        // The edge is a flat line that bulges at the finger.
        float side = (vPos.x - uEdge.z) / 150.0;
        float far = min(abs(side), 1.0);
        float up = 1.0 - far * far * far * (far * (far * 6.0 - 15.0) + 10.0);
        slope = uEdge.y * sign(side) * 30.0 * far * far * (far - 1.0) * (far - 1.0) / 150.0;
        d = (uEdge.x - uEdge.y * up - vPos.y) / sqrt(1.0 + slope * slope);
        cover = clamp(0.5 - d * uPx, 0.0, 1.0);
        grown = smoothstep(0.10, 0.60, uEdge.w);
    }
    if (cover == 0.0) {
        ivec2 here = ivec2(gl_FragCoord.xy);
        lens = texelFetch(uLens, here, 0);
        over = texelFetch(uOver, here, 0);
        grown = 1.0;
    } else {
        window = 0.0;
        vec2 at = vec2(gl_FragCoord.x, uSize.y * uPx - gl_FragCoord.y);
        float down = at.y - uList.x;
        float y = down + uList.y;
        float row = floor(y / uList.z);
        if (down > 0.0 && row < uRows) {
            float part = y - row * uList.z;
            float place = mod(row, uList.w) * uList.z;
            // The glass of a row is saved with its top up, and the names with their top down.
            ivec2 glass = ivec2(at.x, place + uList.z - part);
            lens = texelFetch(uLensA, glass, 0);
            over = texelFetch(uOverA, glass, 0);
            words = texelFetch(uFrontA, ivec2(at.x, place + part), 0);
            // Rows dissolve before they reach the search line.
            shown = smoothstep(0.0, 18.0 * uPx, down);
            words *= shown;
            window = WINDOW * min(lens.z * 5.0, 1.0) * min(uLight.w * grown, 1.0);
        }
        float near = clamp(-d / 24.0, 0.0, 1.0);
        if (lens.z <= 0.0 && near < 1.0) {
            // The sheet has a round edge too. It flattens out as the sheet reaches its place.
            float clear = 1.0 - uEdge.w * uEdge.w * uEdge.w;
            float x = 1.0 - near;
            lens.xy = (vec2(-slope, 1.0) / sqrt(1.0 + slope * slope) * x * 511.0 + 512.0) / 1023.0;
            lens.z = cover < 1.0 ? 0.2 * cover : 1.0 - 0.75 * near;
            lens.w = clear;
            window = WINDOW * x * clear;
            grown = 1.0;
            shown = 1.0;
        }
    }
#else
    ivec2 here = ivec2(gl_FragCoord.xy);
    lens = texelFetch(uLens, here, 0);
    over = texelFetch(uOver, here, 0);
#endif

    float rim = lens.z;
    float form = uLight.w;
#if LIST
    form *= grown;
    if (shown <= 0.0) rim = 0.0;
#endif
    float laid = min(form, 1.0);
    vec3 c;
    if (rim <= 0.0) {
        c = view(vPos, 0.0) * (1.0 - over.a * laid) + over.rgb * laid;
#if LIST
        if (shown < 1.0) c = mix(view(vPos, 0.0), c, shown);
#endif
    } else {
        vec2 w = (lens.xy * 1023.0 - 512.0) / 511.0;
        float strength = length(w);
        vec2 g = -w / max(strength, 0.0001);          // points out of the glass
        float inside = rim < 0.225 ? rim * 5.0 : 1.0;     // how much of the pixel is glass
        float t = rim < 0.225 ? 0.0 : clamp((1.0 - rim) / 0.75, 0.0, 1.0);  // 0 at the edge, 1 in the flat middle

#if QUALITY == 0
        vec3 through = view(vPos, 0.0);
#else
        // New glass appears by starting to bend the view, not by fading in.
        vec2 shift = w * strength * 1.25 * uGlass.x * form;
        // Tilting or moving the glass pushes the view inside it, most where the glass is thick.
        vec2 from = vPos + uLean * inside * (0.35 + 0.65 * t);
        float lod = uGlass.y * inside * mix(0.45, 1.0, t);
        vec3 through = view(from + shift, lod);
#if QUALITY == 2
        // Where the glass bends, it bends red less than blue. The flat middle does not need this.
        if (strength > 0.002) {
            through.r = view(from + shift * (1.0 - uGlass.z), lod).r;
            through.b = view(from + shift * (1.0 + uGlass.z), lod).b;
        }
#endif
        // Glass gathers colour, so the view inside is a little richer than the wallpaper.
        float grey = dot(through, vec3(0.299, 0.587, 0.114));
        through = max(mix(vec3(grey), through, 1.0 + 0.22 * inside), 0.0) * (1.0 + 0.06 * inside);
#endif
        c = through * (1.0 - over.a * laid) + over.rgb * laid;

        // The edge catches the light on the near side, and a little of it leaves on the far side.
        float line = 0.0;
        float halo = 0.0;
        if (t < 1.0) {
            float depth = t * uGlass.w;
            float facing = dot(g, uLight.xy);
            float close = max(facing, 0.0);
            float away = max(-facing, 0.0);
            float shine = 0.22 + 0.85 * close * sqrt(close) + 0.55 * away * away * away;
            line = (1.0 - smoothstep(0.7, 1.9, depth)) * lens.a;
            halo = 0.24 * (1.0 - smoothstep(0.5, 7.0, depth)) * lens.a;
            c = mix(c, vec3(1.0), clamp((line * 0.92 + halo) * shine * uLight.z, 0.0, 1.0) * inside);
            // Light that went through gathers at the bottom of the drop.
            c += (0.10 + 0.9 * c) * 0.42 * away * away * (1.0 - t) * smoothstep(1.0, 9.0, depth) * uLight.z * inside;
        }

        // The finger lights the glass from below. The light spreads to everything near it.
        for (int i = 0; i < 2; i++) {
            if (uTouch[i].w <= 0.0) continue;
            vec2 to = vPos - uTouch[i].xy;
            float reach = uTouch[i].z;
            float lit = exp(-dot(to, to) / (reach * reach)) * uTouch[i].w * inside;
            c += lit * (0.16 + 0.30 * c + (line * 0.75 + halo * 1.6) * (0.6 + 0.4 * dot(g, normalize(-to + 0.001))));
        }
#if LIST
        if (shown < 1.0) {
            window = 0.0;
            c = mix(view(vPos, 0.0), c, shown);
        }
#endif
    }
#if SLIDE || LIST
    c = words.rgb + c * (1.0 - words.a);
#endif
    outColor = vec4(clamp(c, 0.0, 1.0), 1.0);
}
