#version 300 es
precision mediump float;

in highp vec2 vUv;

// Core OpenGL ES 3.0 3xRGBA8 MRT (96 bpp — fits inside ARM Mali 128-bit on-chip tile memory)
layout(location = 0) out mediump vec4 outSky;   // RGB = (ambientAurora + satsuiAdd) * 0.5, A = satsuiVoid
layout(location = 1) out mediump vec4 outSmoke; // RGB = premul smokeCol*alpha + crestGlow, A = rawSmokeAmt*0.86
layout(location = 2) out mediump vec4 outRay;   // RGB = rayAccum * curtainScale * 0.5, A = curtainMod * 0.5

uniform highp float uAspect;      // CPU-hoisted width / height
uniform highp float uTime;
uniform highp float uSwipe;
uniform highp vec2 uTilt;
uniform highp vec4 uMaskXform;    // CPU-hoisted (scaleX, offX, scaleY, offY) -> maskUv
uniform mediump float uSatsui;
uniform mediump float uAurora;
uniform mediump float uAuroraTeal;
uniform mediump float uSmoke;
uniform mediump float uMaskFx;
uniform mediump float uSurge;
uniform highp vec2 uSurgeOrigin;
uniform int uRaySteps;
uniform int uAuroraCurtains;      // 2..4 adaptive aurora curtain bands
uniform int uFastSmoke;           // 0 = 7-tap dual-warp, 1 = 3-tap single-warp Potato mode
uniform mediump vec4 uRayPhasor;  // (cos(3.2/N), sin(3.2/N), cos(4.7/N), sin(4.7/N))
uniform mediump float uRayExpStep; // exp(-2.85 / N)

uniform sampler2D uMask;          // R = Dojo mask stencil (mipmapped for L1-cached ray march)
uniform sampler2D uNoise;         // RG8 = 256x256 tileable cubic value-noise LUT

const highp mat2 ROT = mat2(0.80, -0.60, 0.60, 0.80);

// Highp coordinate wrap + mediump cubic Hermite + hardware bilinear RG8 LUT (zero FP16 UV drift over 24h)
mediump float vnoise(highp vec2 p) {
  highp vec2 i = floor(p);
  mediump vec2 f = fract(p);
  mediump vec2 u = f * f * (3.0 - 2.0 * f);
  return textureLod(uNoise, (i + vec2(u) + 0.5) * (1.0 / 256.0), 0.0).r;
}

mediump vec2 vnoise2(highp vec2 p) {
  highp vec2 i = floor(p);
  mediump vec2 f = fract(p);
  mediump vec2 u = f * f * (3.0 - 2.0 * f);
  return textureLod(uNoise, (i + vec2(u) + 0.5) * (1.0 / 256.0), 0.0).rg;
}

mediump vec2 fbm2_2(highp vec2 p) {
  mediump vec2 v = 0.5 * vnoise2(p);
  p = ROT * p * 2.03 + vec2(17.1, 31.7);
  v += 0.25 * vnoise2(p);
  return v + 0.109375;
}

mediump vec2 fbm3_2(highp vec2 p) {
  mediump vec2 v = 0.5 * vnoise2(p);
  p = ROT * p * 2.03 + vec2(17.1, 31.7);
  v += 0.25 * vnoise2(p);
  p = ROT * p * 2.03 + vec2(17.1, 31.7);
  v += 0.125 * vnoise2(p);
  return v + 0.046875;
}

mediump float ridgedFbm3(highp vec2 p) {
  mediump float v = 0.0;
  mediump float amp = 0.54;
  mediump float prev = 1.0;
  for (int i = 0; i < 3; i++) {
    mediump float n = 1.0 - abs(vnoise(p) * 2.0 - 1.0);
    n = n * n;
    v += n * amp * prev;
    prev = mix(0.45, 1.0, n);
    p = ROT * p * 2.12 + vec2(9.4, -14.2);
    amp *= 0.54;
  }
  return v;
}

// ── Volumetric Curtain Aurora Borealis (2 dual-channel taps/curtain; adaptive 2..4 curtains) ──
mediump vec3 evalAurora(highp vec2 uv, highp float t, mediump float tealBlend) {
  mediump float skyEnv = smoothstep(0.30, 0.48, float(uv.y)) * smoothstep(1.04, 0.86, float(uv.y));
  if (skyEnv <= 0.001) return vec3(0.0);

  mediump vec3 acc = vec3(0.0);
  highp vec2 p = vec2((uv.x - 0.5) * 1.45, uv.y);

  const mediump vec3 dojoViolet = vec3(0.54, 0.22, 1.00);
  const mediump vec3 auroraTeal = vec3(0.10, 0.96, 0.78);
  const mediump vec3 highCol    = vec3(0.84, 0.13, 0.52);
  mediump vec3 lowColBright = mix(dojoViolet, auroraTeal, tealBlend * 0.92);
  mediump vec3 lowColSoft   = mix(dojoViolet, auroraTeal, tealBlend * 0.48);
  mediump vec3 midCol       = mix(vec3(0.58, 0.26, 0.98), vec3(0.28, 0.62, 0.98), tealBlend * 0.32);

  int curtains = clamp(uAuroraCurtains, 2, 4);
  mediump float energyComp = (curtains == 2) ? 1.38 : ((curtains == 3) ? 1.12 : 1.0);

  for (int c = 0; c < 4; c++) {
    if (c >= curtains) break;
    highp float fc = float(c);
    highp float dir = (c == 1 || c == 3) ? -1.0 : 1.0;
    highp float speed = (0.09 + fc * 0.028) * dir;
    highp float baseH = 0.50 + fc * 0.105;
    if (p.y < baseH - 0.24) continue;

    highp float fold1 = sin(mod(p.x * (2.8 + fc * 0.85) + t * speed * 2.8 + fc * 1.9, 6.2831853)) * 0.075;
    highp float fold2 = sin(mod(p.x * (6.2 - fc * 0.7) - t * speed * 1.9 + fc * 3.7, 6.2831853)) * 0.028;
    mediump vec2 nFoldArc = vnoise2(vec2(p.x * 2.4 + t * 0.11 * dir, fc * 6.1 + t * 0.05));
    highp float foldNoise = (float(nFoldArc.r) - 0.5) * 0.095;
    highp float ribbonY = baseH + fold1 + fold2 + foldNoise;

    mediump float dy = float(p.y - ribbonY);
    if (dy < -0.09 || dy > 0.78) continue;

    mediump float dy34 = dy * 34.0;
    mediump float lowerRim = exp(-(dy34 * dy34)) * 0.85;
    mediump float bottomEdge = smoothstep(-0.028, 0.012, dy);
    mediump float topFade = exp(-max(dy, 0.0) * (5.6 - float(fc) * 0.55));
    mediump float verticalMask = bottomEdge * topFade + lowerRim * 0.45;
    if (verticalMask <= 0.002) continue;

    highp float rayPhase = p.x * (16.0 + fc * 5.0) + sin(mod(p.x * 4.5 + t * 0.35 + fc, 6.2831853)) * 1.8 + t * speed * 3.0;
    mediump float sRay = 0.5 + 0.5 * sin(float(mod(rayPhase, 6.2831853)));
    mediump float rays = sRay * sqrt(sRay);
    mediump vec2 nRayArc = vnoise2(vec2(p.x * 26.0 + t * 0.22 * dir, p.y * 1.8 - t * 0.12 + fc * 4.0));
    mediump float shimmer = mix(0.28, 1.45, rays * 0.52 + nRayArc.r * 0.48);
    mediump float arc = smoothstep(0.20, 0.82, nFoldArc.g * 0.68 + nRayArc.g * 0.32);

    mediump float alt = clamp(dy * 4.2, 0.0, 1.0);
    mediump vec3 lowCol = (c < 2) ? lowColBright : lowColSoft;
    mediump vec3 curtainCol = mix(lowCol, midCol, smoothstep(0.0, 0.40, alt));
    curtainCol = mix(curtainCol, highCol, smoothstep(0.36, 0.95, alt));

    acc += curtainCol * verticalMask * shimmer * arc * (0.64 - float(fc) * 0.09);
  }

  return acc * (skyEnv * energyComp);
}

// ── Background Satsui no Hadou Aura (Strictly skipped when uSatsui == 0) ──
void evalBackgroundSatsui(
  highp vec2 uv,
  highp vec2 aspectUv,
  highp float t,
  mediump float surge,
  out mediump vec3 addLight,
  out mediump float voidDarken
) {
  mediump float verticalBand = smoothstep(0.05, 0.34, float(uv.y)) * smoothstep(0.96, 0.42, float(uv.y));
  if (verticalBand <= 0.002 && surge <= 0.005) {
    addLight = vec3(0.0);
    voidDarken = 0.0;
    return;
  }

  highp vec2 flowUv = vec2((uv.x - 0.5) * 2.2, uv.y * 2.1 - t * (0.14 + float(surge) * 0.12));
  mediump vec2 warp = (uFastSmoke != 0)
    ? vnoise2(flowUv * 1.35 + vec2(2.4, -t * 0.08))
    : fbm2_2(flowUv * 1.35 + vec2(2.4, -t * 0.08));

  mediump vec2 kiDual = (uFastSmoke != 0)
    ? fbm2_2(flowUv * 1.55 + vec2(warp - 0.5) * 1.9)
    : fbm3_2(flowUv * 1.55 + vec2(warp - 0.5) * 1.9);
  mediump float kiVeins = (uFastSmoke != 0)
    ? (1.0 - abs(vnoise(flowUv * 2.35 + vec2(warp - 0.5) * 1.65) * 2.0 - 1.0))
    : ridgedFbm3(flowUv * 2.25 + vec2(warp - 0.5) * 1.65);

  mediump float breath = 0.82 + 0.18 * sin(float(mod(t * 0.75 + uv.x * 2.0, 6.2831853)));
  voidDarken = smoothstep(0.42, 0.80, kiDual.y) * verticalBand * 0.42;

  const mediump vec3 colDeepPurple = vec3(0.32, 0.06, 0.74);
  const mediump vec3 colCrimson    = vec3(0.76, 0.05, 0.16);
  const mediump vec3 colMagenta    = vec3(0.68, 0.14, 0.86);

  mediump float wash = smoothstep(0.24, 0.82, kiDual.x) * verticalBand * breath;
  mediump float kv = clamp(kiVeins, 0.0, 1.0);
  mediump float kv2 = kv * kv;
  mediump float veins = kv2 * kv * sqrt(kv) * verticalBand * (0.65 + surge * 0.85);

  mediump vec3 washCol = mix(colDeepPurple, colCrimson, smoothstep(0.32, 0.78, warp.x * 0.7 + warp.y * 0.45 + surge * 0.25));
  mediump vec3 veinCol = mix(colMagenta, vec3(0.95, 0.14, 0.28), 0.48 + surge * 0.38);

  mediump float shock = 0.0;
  if (surge > 0.005) {
    mediump float distFromTap = float(length(aspectUv - uSurgeOrigin));
    mediump float waveR = (1.0 - surge) * 0.78;
    mediump float dr = (distFromTap - waveR) * 18.0;
    mediump float ring = exp(-(dr * dr));
    shock = ring * surge * smoothstep(0.60, 0.22, distFromTap) * 0.85;
  }

  addLight = (washCol * wash * 0.56 + veinCol * veins * 0.68 + mix(colCrimson, colMagenta, 0.5) * shock)
           * (1.0 + surge * 0.55);
}

void main() {
  highp vec2 uv = vUv;
  highp vec2 aspectUv = vec2((uv.x - 0.5) * uAspect, uv.y - 0.5);

  // 1. RT0: Ambient Polar Aurora + Background Satsui no Hadou (HDR x0.5 encoded)
  mediump vec3 skyAdd = vec3(0.0);
  mediump float skyVoid = 0.0;

  if (uAurora > 0.005 && uv.y > 0.30) {
    highp vec2 auroraUv = uv + vec2((uSwipe - 0.5) * 0.12 + uTilt.x * 0.032, -uTilt.y * 0.020);
    mediump vec3 ambientAurora = evalAurora(auroraUv, uTime, uAuroraTeal) * uAurora;
    mediump float upperSkyMask = smoothstep(0.24, 0.50, float(uv.y));
    skyAdd += ambientAurora * (upperSkyMask * 0.44);
  }

  if (uSatsui > 0.005) {
    mediump vec3 satsuiLight;
    mediump float satsuiVoid;
    evalBackgroundSatsui(uv, aspectUv, uTime, uSurge, satsuiLight, satsuiVoid);
    skyAdd += satsuiLight * uSatsui;
    skyVoid = satsuiVoid;
  }
  outSky = vec4(clamp(skyAdd * 0.5, 0.0, 1.0), clamp(skyVoid, 0.0, 1.0));

  // 2. RT1: Dual-Channel Volumetric Smoke (7 taps standard / 3 taps Potato mode)
  mediump float riseBillow = smoothstep(0.72, 0.20, float(uv.y)) * smoothstep(0.05, 0.24, float(uv.y));
  mediump float wispBand   = smoothstep(0.78, 0.30, float(uv.y)) * smoothstep(0.14, 0.32, float(uv.y));
  mediump vec4 smokeOut = vec4(0.0);

  if (uSmoke > 0.005 && (riseBillow > 0.002 || wispBand > 0.002)) {
    highp float tSmoke = uTime * 0.78;
    highp vec2 smokeUv = vec2(uv.x * uAspect + (uSwipe - 0.5) * 0.25 + uTilt.x * 0.052, uv.y - uTilt.y * 0.024);
    highp vec2 p = smokeUv * 2.75;
    p.y -= tSmoke * 0.102;

    mediump vec2 dens;
    mediump float rLen;
    if (uFastSmoke != 0) {
      // Potato 3-tap single-warp volumetric smoke (2.3x faster on <= 0.6 GTex/s silicon)
      mediump vec2 q = vnoise2(p + vec2(0.0, tSmoke * 0.055));
      dens = fbm2_2(p + vec2(2.6 * q) + vec2(1.7, 9.2 + tSmoke * 0.065));
      rLen = smoothstep(0.22, 0.78, length(q));
    } else {
      mediump vec2 q = fbm2_2(p + vec2(0.0, tSmoke * 0.055));
      mediump vec2 r = fbm2_2(p + vec2(3.0 * q) + vec2(1.7, 9.2 + tSmoke * 0.065));
      dens = fbm3_2(p + vec2(2.35 * r));
      rLen = smoothstep(0.28, 0.78, length(r));
    }

    mediump float billowBack = smoothstep(0.26, 0.82, dens.x);
    mediump float crestBack  = smoothstep(0.46, 0.86, dens.x) * rLen;
    mediump float billowWisp = smoothstep(0.28, 0.84, dens.y);
    mediump float crestWisp  = smoothstep(0.46, 0.86, dens.y) * rLen;

    mediump float riseWisps  = wispBand * smoothstep(0.32, 0.85, billowWisp);
    mediump float smokeScale = clamp(uSmoke * 0.7407407, 0.0, 1.18);
    mediump float rawSmokeAmt = clamp((billowBack * riseBillow * 0.78 + riseWisps * 0.52) * smokeScale, 0.0, 0.92);

    const mediump vec3 smokeDeep = vec3(0.06, 0.02, 0.14);
    const mediump vec3 smokeMid  = vec3(0.26, 0.09, 0.54);
    mediump vec3 smokeCrest = mix(vec3(0.56, 0.22, 0.94), vec3(0.28, 0.58, 0.92), uAuroraTeal * 0.28 * smoothstep(0.30, 0.68, float(uv.y)));
    smokeCrest = mix(smokeCrest, vec3(0.80, 0.12, 0.30), clamp(uSatsui * 0.38 + uSurge * 0.45, 0.0, 0.78));

    mediump float lightGrad = clamp(crestBack * 0.62 + crestWisp * 0.48 + smoothstep(0.18, 0.62, float(uv.y)) * 0.24, 0.0, 1.0);
    mediump vec3 smokeCol = mix(smokeDeep, smokeMid, smoothstep(0.08, 0.50, lightGrad));
    smokeCol = mix(smokeCol, smokeCrest, smoothstep(0.42, 0.90, lightGrad));

    mediump float effAlpha = rawSmokeAmt * 0.86;
    mediump vec3 effPremul = smokeCol * effAlpha + smokeCrest * crestBack * riseBillow * smokeScale * 0.22;
    smokeOut = vec4(clamp(effPremul, 0.0, 1.0), clamp(effAlpha, 0.0, 1.0));
  }
  outSmoke = smokeOut;

  // 3. RT2: Zero-Trig Phasor Upward Aurora Curtain Ray March + Curtain Modulation (CPU-hoisted maskUv)
  highp vec2 maskUv = uv * uMaskXform.xz + uMaskXform.yw;

  mediump vec4 rayOut = vec4(0.0);
  if (uAurora > 0.005 && maskUv.x > -0.06 && maskUv.x < 1.06 && maskUv.y > -0.52 && maskUv.y < 1.04) {
    mediump vec2 maskNoise = (uFastSmoke != 0)
      ? vnoise2(vec2(maskUv.x * 2.8 - uTime * 0.14, maskUv.y * 2.0 - uTime * 0.16))
      : fbm2_2(vec2(maskUv.x * 2.8 - uTime * 0.14, maskUv.y * 2.0 - uTime * 0.16));
    mediump float foldWarp = maskNoise.x;
    mediump float auroraCloud = maskNoise.y;

    mediump float waveA = sin(float(mod(maskUv.x * 9.5 + uTime * 0.78, 6.2831853)) + foldWarp * 4.2);
    mediump float waveB = sin(float(mod(maskUv.x * 26.0 - uTime * 1.25, 6.2831853)) + foldWarp * 5.8
                              + sin(float(mod(maskUv.y * 4.0 - uTime * 0.45, 6.2831853))) * 1.6);
    mediump float sB = 0.5 + 0.5 * waveB;
    mediump float sA = 0.5 + 0.5 * waveA;
    mediump float rayStriations = sB * sB;
    mediump float verticalSheet = sA * sqrt(sA);
    mediump float curtainMod = mix(0.10, 1.42, rayStriations * 0.46 + verticalSheet * 0.34 + auroraCloud * 0.20);

    mediump vec3 rayAccum = vec3(0.0);
    highp float rayReach = 0.48 * float(uMaskFx);
    if (rayReach > 0.005 && (maskUv.y + rayReach) > 0.0 && maskUv.y < 1.0) {
      int steps = clamp(uRaySteps, 6, 18);
      mediump float invSteps = 1.0 / float(steps);
      highp float stepDy = rayReach * float(invSteps);
      highp float igNoise = fract(52.9829189 * fract(dot(gl_FragCoord.xy, vec2(0.06711056, 0.00583715))));

      mediump float satMix = clamp(uSatsui * 0.65 + uSurge * 0.78, 0.0, 1.0);
      mediump vec3 rLow  = mix(vec3(0.46, 0.08, 1.00), vec3(0.00, 0.94, 0.56), uAuroraTeal * 0.94);
      mediump vec3 rMid  = mix(vec3(0.52, 0.08, 1.00), vec3(0.14, 0.44, 0.98), uAuroraTeal * 0.35);
      mediump vec3 rHigh = mix(vec3(0.86, 0.05, 0.50), vec3(0.96, 0.08, 0.20), satMix);

      int iStart = (maskUv.y < 0.0) ? clamp(int(floor(-maskUv.y / stepDy)), 0, steps) : 0;
      if (iStart < steps) {
        mediump float frac = (float(iStart) + igNoise) * invSteps;
        highp float sy = maskUv.y + float(frac) * rayReach;

        // Complex phasor + geometric decay eliminate 100% of sin()/exp() transcendentals inside loop
        highp float a1 = mod(maskUv.x * 6.5 + uTime * 0.78 + float(frac) * 3.2, 6.2831853);
        highp float a2 = mod(maskUv.x * 11.3 - uTime * 0.92 + float(frac) * 4.7, 6.2831853);
        mediump vec2 p1 = vec2(sin(float(a1)), cos(float(a1)));
        mediump vec2 p2 = vec2(sin(float(a2)), cos(float(a2)));
        mediump float falloffExp = exp(-frac * 2.85);

        mediump float c1 = uRayPhasor.x;
        mediump float s1 = uRayPhasor.y;
        mediump float c2 = uRayPhasor.z;
        mediump float s2 = uRayPhasor.w;

        for (int i = iStart; i < steps; i++) {
          if (sy >= 1.0) break;
          if (sy > 0.0) {
            mediump float swayX = (p1.x * 0.024 + p2.x * 0.014) * frac;
            highp float sx = maskUv.x + float(swayX);
            if (sx > 0.0 && sx < 1.0) {
              mediump float sMask = textureLod(uMask, vec2(sx, sy), 1.0).r;
              if (sMask > 0.005) {
                mediump vec3 stepCol = mix(rLow, rMid, smoothstep(0.0, 0.40, frac));
                stepCol = mix(stepCol, rHigh, smoothstep(0.35, 0.95, frac));
                mediump float falloff = falloffExp * (1.0 - frac * 0.18);
                rayAccum += stepCol * sMask * falloff;
              }
            }
          }
          p1 = vec2(p1.x * c1 + p1.y * s1, p1.y * c1 - p1.x * s1);
          p2 = vec2(p2.x * c2 + p2.y * s2, p2.y * c2 - p2.x * s2);
          falloffExp *= uRayExpStep;
          frac += invSteps;
          sy += stepDy;
        }
        rayAccum *= (invSteps / 0.32);
      }
    }

    mediump vec3 rayScaled = rayAccum * (0.36 + 0.72 * curtainMod) * 0.80;
    rayOut = vec4(clamp(rayScaled * 0.5, 0.0, 1.0), clamp(curtainMod * 0.5, 0.0, 1.0));
  }
  outRay = rayOut;
}
