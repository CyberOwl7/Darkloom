// The one definition of a look. LookShader adds the version line and SOURCE above this text.
// Any change here needs the same change in LookMath.kt.
precision highp float;

const int MAX_STAGES = 2;
const int CURVE_STEPS = 33;

uniform SOURCE uTexture;
// A look runs as one stage, or as two when it has a filter: the filter and then the user's settings.
uniform int uStages;
uniform vec3 uGain[MAX_STAGES];
uniform float uContrast[MAX_STAGES];
uniform float uSaturation[MAX_STAGES];
uniform float uStrength[MAX_STAGES];
uniform float uHighlights[MAX_STAGES];
uniform float uShadows[MAX_STAGES];
uniform float uVibrance[MAX_STAGES];
// One row per stage. A texture, because some drivers give neighbouring pixels each other's values
// when a uniform array is read at a place worked out per pixel.
uniform highp sampler2D uCurve;
// 0: ordinary encoded SDR colour. 1: linear BT.2020 HDR colour, as Media3 supplies it.
uniform int uLinearHdr;

in vec2 vTexCoord;
out vec4 fragColor;

const float HDR_CONTRAST_PIVOT = 0.18;

vec3 toLinear(vec3 v) {
    return mix(v / 12.92, pow((v + 0.055) / 1.055, vec3(2.4)), step(vec3(0.04045), v));
}

vec3 toEncoded(vec3 v) {
    return mix(v * 12.92, 1.055 * pow(v, vec3(1.0 / 2.4)) - 0.055, step(vec3(0.0031308), v));
}

// Moves dark and bright tones. Black, white and anything brighter than white stay where they are.
vec3 tone(vec3 v, int stage) {
    vec3 t = clamp(v, 0.0, 1.0);
    return v + t * (1.0 - t) * (uShadows[stage] * (1.0 - t) + uHighlights[stage] * t);
}

vec3 curveSample(int stage, int index) {
    return texelFetch(uCurve, ivec2(index, stage), 0).rgb;
}

vec3 curve(vec3 v, int stage) {
    vec3 at = clamp(v, 0.0, 1.0) * float(CURVE_STEPS - 1);
    ivec3 low = min(ivec3(at), CURVE_STEPS - 2);
    vec3 a = vec3(curveSample(stage, low.r).r, curveSample(stage, low.g).g, curveSample(stage, low.b).b);
    vec3 b = vec3(curveSample(stage, low.r + 1).r, curveSample(stage, low.g + 1).g, curveSample(stage, low.b + 1).b);
    return mix(a, b, at - vec3(low));
}

vec3 applyStage(vec3 source, int stage, bool hdr) {
    vec3 colour = (hdr ? source : toLinear(source)) * uGain[stage];

    vec3 weights = hdr ? vec3(0.2627, 0.6780, 0.0593) : vec3(0.2126, 0.7152, 0.0722);
    float strongest = max(colour.r, max(colour.g, colour.b));
    float weakest = min(colour.r, min(colour.g, colour.b));
    float vividness = clamp((strongest - weakest) / max(strongest, 0.0001), 0.0, 1.0);
    float saturation = uSaturation[stage] * (1.0 + uVibrance[stage] * (1.0 - vividness));
    colour = max(mix(vec3(dot(colour, weights)), colour, saturation), 0.0);

    colour = tone(toEncoded(colour), stage);
    if (hdr) {
        colour = HDR_CONTRAST_PIVOT * pow(toLinear(colour) / HDR_CONTRAST_PIVOT, vec3(uContrast[stage]));
        colour = toEncoded(colour);
        // The curve ends at white. Brighter colours keep their brightness relative to its last point.
        colour = toLinear(curve(colour, stage) * max(colour, 1.0));
    } else {
        colour = curve((colour - 0.5) * uContrast[stage] + 0.5, stage);
    }
    return mix(source, colour, uStrength[stage]);
}

void main() {
    vec4 source = texture(uTexture, vTexCoord);
    vec3 colour = source.rgb;
    for (int stage = 0; stage < uStages; stage++) {
        colour = applyStage(colour, stage, uLinearHdr == 1);
    }
    fragColor = vec4(colour, source.a);
}
