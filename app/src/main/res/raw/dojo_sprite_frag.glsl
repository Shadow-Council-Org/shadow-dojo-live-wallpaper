#version 300 es
precision mediump float;

in mediump vec2 vLocal;
in mediump vec4 vColor;
in highp vec2 vBgUv;

uniform int uSpriteKind; // 0 = twinkling star, 1 = drifting leaf, 2 = rising Satsui ember
uniform sampler2D uBackdrop;
uniform sampler2D uLeaf;

out mediump vec4 fragColor;

void main() {
  if (uSpriteKind == 0) {
    mediump float r2 = dot(vLocal, vLocal);
    if (r2 >= 1.0) discard;
    mediump float skyOpen = textureLod(uBackdrop, vBgUv, 0.0).a;
    if (skyOpen <= 0.005) discard;
    mediump float core = 1.0 - r2;
    fragColor = vec4(vColor.rgb, vColor.a * core * core * skyOpen);
  } else if (uSpriteKind == 1) {
    mediump float a = textureLod(uLeaf, vec2(vLocal.x, 1.0 - vLocal.y), 0.0).a;
    if (a <= 0.004) discard;
    fragColor = vec4(vColor.rgb, a * vColor.a);
  } else {
    mediump float r2 = dot(vLocal, vLocal);
    if (r2 >= 1.0) discard;
    mediump float glow = exp(-sqrt(r2) * 5.2);
    fragColor = vec4(vColor.rgb, vColor.a * glow);
  }
}
