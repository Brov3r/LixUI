#version 450
layout (location = 0) in vec2 vLocal;
layout (location = 1) in vec2 vHalfSize;
layout (location = 2) in float vRadius;
layout (location = 3) in vec4 vColor;
layout (location = 4) in vec2 vUv;
layout (set = 0, binding = 0) uniform sampler2D uTexture;
layout (push_constant) uniform PushConstants {
    vec4 viewport;
    vec4 paint[7];
} pc;
#define uPaint pc.paint
layout (location = 0) out vec4 fragColor;
float roundedBoxSdf(vec2 point, vec2 halfSize, float radius) {
    vec2 offset = abs(point) - halfSize + radius;
    return length(max(offset, 0.0)) + min(max(offset.x, offset.y), 0.0) - radius;
}
// Stops are selected without an indexed loop: some drivers miscompile dynamic
// push-constant indexing with early returns and produce tile artifacts.
vec4 gradientColor(float position) {
    int count = int(uPaint[6].y);
    float first = uPaint[5][0];
    float second = uPaint[5][1];
    float third = uPaint[5][2];
    float fourth = uPaint[5][3];
    vec4 result = uPaint[1];
    float span = second - first;
    if (position >= first) {
        float amount = span > 0.0 ? clamp((position - first) / span, 0.0, 1.0) : 1.0;
        result = mix(uPaint[1], uPaint[2], amount);
    }
    span = third - second;
    if (count > 2 && position >= second) {
        float amount = span > 0.0 ? clamp((position - second) / span, 0.0, 1.0) : 1.0;
        result = mix(uPaint[2], uPaint[3], amount);
    }
    span = fourth - third;
    if (count > 3 && position >= third) {
        float amount = span > 0.0 ? clamp((position - third) / span, 0.0, 1.0) : 1.0;
        result = mix(uPaint[3], uPaint[4], amount);
    }
    if (count == 2 && position >= second) {
        result = uPaint[2];
    }
    if (count == 3 && position >= third) {
        result = uPaint[3];
    }
    if (count > 3 && position >= fourth) {
        result = uPaint[4];
    }
    return result;
}
vec4 paintColor() {
    int type = int(uPaint[6].x);
    if (type == 0) {
        vec4 color = texture(uTexture, vUv) * vColor;
        return vec4(color.rgb * color.a, color.a);
    }
    vec4 geometry = uPaint[0];
    vec4 magnitude = abs(geometry);
    float scale = max(max(magnitude.x, magnitude.y), max(magnitude.z, magnitude.w));
    float factor = scale > 1e18 ? 1e-21 : (scale < 1e-18 ? 1e21 : 1.0);
    geometry *= factor;
    vec2 delta = vUv * factor - geometry.xy;
    vec2 axis = geometry.zw - geometry.xy;
    float position = type == 1 ? dot(delta, axis) / dot(axis, axis)
                              : length(delta / geometry.z);
    if ((uPaint[6].z > 0.0 && position < uPaint[5].x) ||
        (uPaint[6].w > 0.0 && position >= uPaint[5].w)) {
        discard;
    }
    return gradientColor(position);
}
float shapeCoverage(vec2 halfSize, float radius, vec2 pixel) {
    if (pc.viewport.z > 0.0) {
        float distance = radius < 0.0 ? length(vLocal / halfSize) - 1.0
                                     : roundedBoxSdf(vLocal, halfSize, radius);
        return distance <= 0.0 ? 1.0 : 0.0;
    }
    // Both opposite edges can cross the same pixel, where the SDF derivative cancels.
    if (radius == 0.0 || (radius > 0.0 && any(lessThan(halfSize, pixel)))) {
        vec2 span = min(halfSize, vLocal + pixel * 0.5) - max(-halfSize, vLocal - pixel * 0.5);
        vec2 overlap = clamp(span / pixel, 0.0, 1.0);
        return overlap.x * overlap.y;
    }
    // Project the local normal onto the pixel axes. Differencing the SDF across a corner
    // depends on which neighboring fragment the driver chooses for the derivative.
    vec2 dx = dFdx(vLocal);
    vec2 dy = dFdy(vLocal);
    vec2 offset = abs(vLocal) - halfSize + radius;
    vec2 direction = radius < 0.0 ? vLocal / halfSize : sign(vLocal) * max(offset, 0.0);
    float len = length(direction);
    float distance = radius < 0.0 ? len - 1.0 : len + min(max(offset.x, offset.y), 0.0) - radius;
    vec2 normal = len > 0.0 ? direction / len : (offset.x > offset.y ? vec2(1, 0) : vec2(0, 1));
    if (radius < 0.0) {
        normal /= halfSize;
    }
    float antialias = max(abs(dot(normal, dx)) + abs(dot(normal, dy)), 0.0001);
    return clamp(0.5 - distance / antialias, 0.0, 1.0);
}
void main() {
    vec2 pixel = max(fwidth(vLocal), vec2(0.0001));
    vec2 outer = abs(vHalfSize);
    float coverage = shapeCoverage(outer, vRadius, pixel);
    if (vHalfSize.x < 0.0) {
        float width = uPaint[6].x == 0.0 ? vUv.x : vColor.r;
        vec2 inner = outer - width;
        if (min(inner.x, inner.y) > 0.0) {
            coverage -= shapeCoverage(inner, max(0.0, vRadius - width), pixel);
        }
    }
    vec4 color = paintColor();
    float alpha = color.a * coverage;
    if (alpha <= 0.0) {
        discard;
    }
    fragColor = color * coverage;
}
