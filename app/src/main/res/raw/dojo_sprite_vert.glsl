#version 300 es
precision highp float;

layout(location = 0) in vec2 aPos;
layout(location = 1) in vec2 aLocal;
layout(location = 2) in vec4 aColor;

uniform vec4 uBgXform;

out mediump vec2 vLocal;
out mediump vec4 vColor;
out highp vec2 vBgUv;

void main() {
  vLocal = aLocal;
  vColor = aColor;
  vec2 screenUv = aPos * 0.5 + 0.5;
  vBgUv = clamp(screenUv * uBgXform.xz + uBgXform.yw, 0.002, 0.998);
  gl_Position = vec4(aPos, 0.0, 1.0);
}
