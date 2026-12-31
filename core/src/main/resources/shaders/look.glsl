// The one definition of a look. LookShader adds the version line and SOURCE above this text.
// Any change here needs the same change in LookMath.kt.
precision highp float;

uniform SOURCE uTexture;
uniform vec3 uGain;
uniform float uContrast;
uniform float uSaturation;
uniform float uStrength;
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

void main() {
    vec4 source = texture(uTexture, vTexCoord);
    bool hdr = uLinearHdr == 1;

    vec3 colour = (hdr ? source.rgb : toLinear(source.rgb)) * uGain;
    vec3 weights = hdr ? vec3(0.2627, 0.6780, 0.0593) : vec3(0.2126, 0.7152, 0.0722);
    colour = max(mix(vec3(dot(colour, weights)), colour, uSaturation), 0.0);

    if (hdr) {
        colour = HDR_CONTRAST_PIVOT * pow(colour / HDR_CONTRAST_PIVOT, vec3(uContrast));
    } else {
        colour = clamp((toEncoded(colour) - 0.5) * uContrast + 0.5, 0.0, 1.0);
    }
    fragColor = vec4(mix(source.rgb, colour, uStrength), source.a);
}
