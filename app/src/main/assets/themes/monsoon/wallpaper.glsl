#version 300 es
// Monsoon wallpaper: city lights seen through a wet window.
// Drawn once into a texture, so its cost does not matter while the screen is moving.
precision highp float;
in vec2 vPos;            // position in dp, top left is 0,0
uniform vec2 uSize;      // screen size in dp
out vec4 outColor;

const vec2 DESIGN = vec2(390.0, 870.0);

float hash(vec2 p) {
    p = fract(p * vec2(123.34, 456.21));
    p += dot(p, p + 45.32);
    return fract(p.x * p.y);
}

vec3 glow(vec3 c, vec2 p, vec2 centre, vec2 radius, vec3 tint) {
    float d = length((p - centre) / radius);
    return mix(c, tint, smoothstep(1.45, 0.3, d));
}

vec3 light(vec3 c, vec2 p, vec2 centre, float r, vec3 tint, float strength) {
    float d = length(p - centre);
    float disc = smoothstep(r + 9.0, r - 9.0, d);
    float ring = smoothstep(14.0, 0.0, abs(d - r + 6.0)) * 0.10;
    return mix(c, tint, disc * strength * 0.72) + tint * ring * strength;
}

vec3 city(vec2 p) {
    vec3 c = vec3(0.047, 0.188, 0.220);
    c = glow(c, p, vec2(60.0, 470.0), vec2(170.0, 125.0), vec3(0.769, 0.341, 0.165));
    c = glow(c, p, vec2(350.0, 560.0), vec2(155.0, 155.0), vec3(0.659, 0.188, 0.353));
    c = glow(c, p, vec2(300.0, 260.0), vec2(155.0, 115.0), vec3(0.071, 0.478, 0.459));
    c = glow(c, p, vec2(190.0, 800.0), vec2(225.0, 110.0), vec3(0.110, 0.373, 0.659));
    c = light(c, p, vec2(48.0, 392.0), 34.0, vec3(1.00, 0.706, 0.353), 1.0);
    c = light(c, p, vec2(118.0, 438.0), 24.0, vec3(1.00, 0.561, 0.290), 1.0);
    c = light(c, p, vec2(196.0, 402.0), 40.0, vec3(0.965, 0.776, 0.404), 0.6);
    c = light(c, p, vec2(300.0, 446.0), 30.0, vec3(1.00, 0.435, 0.490), 1.0);
    c = light(c, p, vec2(356.0, 382.0), 42.0, vec3(0.247, 0.816, 0.741), 0.7);
    c = light(c, p, vec2(84.0, 560.0), 44.0, vec3(1.00, 0.478, 0.349), 0.6);
    c = light(c, p, vec2(236.0, 566.0), 30.0, vec3(1.00, 0.824, 0.478), 0.8);
    c = light(c, p, vec2(330.0, 628.0), 46.0, vec3(0.886, 0.310, 0.478), 0.75);
    c = light(c, p, vec2(150.0, 676.0), 36.0, vec3(0.282, 0.710, 0.910), 0.7);
    c = light(c, p, vec2(40.0, 744.0), 30.0, vec3(0.353, 0.839, 0.769), 0.7);
    c = light(c, p, vec2(268.0, 770.0), 40.0, vec3(0.949, 0.604, 0.302), 0.6);
    return c;
}

// One rain drop: a tiny lens that shows the city upside down.
vec3 rain(vec3 c, vec2 p, vec2 centre, float r) {
    vec2 q = (p - centre) / vec2(r, r * 1.2);
    float d = length(q);
    if (d > 1.4) return c;
    float inside = smoothstep(1.0, 0.86, d);
    vec3 lens = city(centre - q * r * 14.0 + vec2(0.0, 60.0));
    lens = lens * (0.75 + 0.5 * smoothstep(-0.6, 0.9, q.y));
    lens += 0.75 * smoothstep(0.42, 0.0, length(q - vec2(-0.32, -0.42)));
    c *= 1.0 - 0.22 * smoothstep(1.4, 0.8, length(q - vec2(0.0, 0.22)));
    return mix(c, lens, inside);
}

void main() {
    vec2 p = vPos / uSize * DESIGN;
    vec3 c = city(p);
    vec2 cell = floor(p / 44.0);
    for (int y = -1; y <= 1; y++) {
        for (int x = -1; x <= 1; x++) {
            vec2 id = cell + vec2(float(x), float(y));
            float n = hash(id + 3.7);
            // More drops at the top, fewer behind the icons.
            float chance = mix(0.42, 0.16, smoothstep(230.0, 420.0, id.y * 44.0));
            if (n < chance) {
                vec2 at = (id + 0.2 + 0.6 * vec2(hash(id + 9.1), hash(id + 17.3))) * 44.0;
                c = rain(c, p, at, 2.0 + 7.5 * pow(hash(id + 31.9), 2.2));
            }
        }
    }
    c = rain(c, p, vec2(338.0, 96.0), 13.0);
    c += (hash(vPos) - 0.5) / 160.0;   // hides colour banding
    outColor = vec4(c, 1.0);
}
