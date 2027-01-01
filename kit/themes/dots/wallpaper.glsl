#version 300 es
// Dots: soft dunes of light. light.glsl turns this, and any photo that takes its place, into lamps.
precision highp float;

in vec2 vPos;                         // in dp, with 0,0 at the top left
uniform vec2 uSize;
out vec4 outColor;

float hash(vec2 p) {
    p = fract(p * vec2(123.34, 456.21));
    p += dot(p, p + 45.32);
    return fract(p.x * p.y);
}

float noise(vec2 p) {
    vec2 i = floor(p);
    vec2 f = p - i;
    f = f * f * (3.0 - 2.0 * f);
    return mix(mix(hash(i), hash(i + vec2(1.0, 0.0)), f.x), mix(hash(i + vec2(0.0, 1.0)), hash(i + 1.0), f.x), f.y);
}

void main() {
    vec2 p = vec2(vPos.x * 390.0 / uSize.x, vPos.y * 870.0 / uSize.y);
    // Folds that run across the screen, each lit from above.
    float bend = 70.0 * noise(vec2(p.x * 0.006, p.y * 0.003) + 2.0) + 34.0 * noise(p * 0.013 + 7.0);
    float fold = (p.y + 0.42 * p.x + 1.7 * bend) / 128.0;
    float part = fract(fold);
    float crest = pow(1.0 - part, 2.6) * smoothstep(0.0, 0.05, part);
    float light = crest * (0.45 + 0.55 * noise(vec2(floor(fold) * 3.7, p.x * 0.008)));
    // Dark behind the clock, so its lamps stand alone.
    light *= 0.10 + 0.90 * smoothstep(250.0, 420.0, p.y);
    outColor = vec4(vec3(light * 0.55), 1.0);
}
