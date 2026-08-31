// Temog: Fragment shader for decorated pot pattern glow.
// Uses pixel darkness as a glow mask — dark design pattern pixels
// produce a strong glow, bright clay background produces near-zero.
// A steep power curve (^6) sharply isolates the darkest pixels
// (the actual pattern shape), keeping the clay background clean.
// Tinted with warm amber matching glow item frames / glow sign text.
#version 150

#moj_import <fog.glsl>

uniform sampler2D Sampler0;

uniform vec4 ColorModulator;
uniform float FogStart;
uniform float FogEnd;

in float vertexDistance;
in vec4 vertexColor;
in vec2 texCoord0;

out vec4 fragColor;

void main() {
    vec4 texColor = texture(Sampler0, texCoord0);

    // Luminance of the texel
    float lum = dot(texColor.rgb, vec3(0.299, 0.587, 0.114));
    // darkness: 1.0 for black pixels, 0.0 for white
    float darkness = 1.0 - lum;
    // Steep power curve — sharply isolates only the darkest pattern pixels
    float glowMask = pow(darkness, 6.0);

    // Warm amber glow matching glow item frames / glow sign text
    vec3 glowTint = vec3(1.0, 0.85, 0.55);

    // Output the tinted glow shaped by the mask, modulated by vertex color
    vec4 color = vec4(glowTint * glowMask, texColor.a) * vertexColor;
    fragColor = color * ColorModulator * linear_fog_fade(vertexDistance, FogStart, FogEnd);
}
