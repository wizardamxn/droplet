#version 300 es
// Daylight wallpaper: a low sun behind layered dunes, with crisp edges for the glass to bend.
// Drawn once into a texture, so its cost does not matter while the screen is moving.
precision highp float;
in vec2 vPos;            // position in dp, top left is 0,0
uniform vec2 uSize;      // screen size in dp
out vec4 outColor;

const vec2 DESIGN = vec2(390.0, 870.0);
const float SOFT = 0.7;  // softness of every edge

float hash(vec2 p) {
    p = fract(p * vec2(123.34, 456.21));
    p += dot(p, p + 45.32);
    return fract(p.x * p.y);
}

vec3 disc(vec3 c, vec2 p, vec2 centre, float r, vec3 tint) {
    return mix(c, tint, smoothstep(r + SOFT, r - SOFT, length(p - centre)));
}

// One dune: solid below a wavy line, a little lighter along its crest.
vec3 dune(vec3 c, vec2 p, float y, float height, float width, float phase, vec3 tint) {
    float line = y + height * sin(p.x / width * 5.03 + phase);
    float below = p.y - line;
    vec3 body = tint + 0.07 * exp(-max(below, 0.0) / 16.0);
    return mix(c, body, smoothstep(-SOFT, SOFT, below));
}

void main() {
    vec2 p = vPos / uSize * DESIGN;
    vec3 c = mix(vec3(0.125, 0.300, 0.780), vec3(0.400, 0.575, 0.940), smoothstep(0.0, 380.0, p.y));
    c = disc(c, p, vec2(292.0, 318.0), 88.0, vec3(1.000, 0.780, 0.640));
    c = disc(c, p, vec2(292.0, 318.0), 62.0, vec3(1.000, 0.905, 0.810));
    c = dune(c, p, 372.0, 26.0, 190.0, 0.4, vec3(0.865, 0.370, 0.310));
    c = dune(c, p, 430.0, 30.0, 230.0, 2.2, vec3(0.775, 0.265, 0.315));
    c = dune(c, p, 496.0, 26.0, 170.0, 4.4, vec3(0.655, 0.190, 0.370));
    c = dune(c, p, 566.0, 30.0, 210.0, 1.1, vec3(0.510, 0.150, 0.400));
    c = dune(c, p, 640.0, 24.0, 180.0, 3.4, vec3(0.355, 0.130, 0.395));
    c = dune(c, p, 716.0, 26.0, 220.0, 5.2, vec3(0.240, 0.115, 0.365));
    c = dune(c, p, 790.0, 18.0, 160.0, 0.8, vec3(0.155, 0.095, 0.290));
    c += (hash(vPos) - 0.5) / 160.0;   // hides colour banding
    outColor = vec4(c, 1.0);
}
