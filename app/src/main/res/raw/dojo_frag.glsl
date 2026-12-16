#version 300 es
precision highp float;

in vec2 vUv;
out vec4 fragColor;

uniform vec2 uRes;
uniform float uTime;
uniform float uSwipe;        // 0..1 Android launcher page offset
uniform vec2 uTilt;          // -1..1 gyro/pointer tilt
uniform float uSatsui;       // 0..1.5
uniform float uAurora;       // 0..1.5
uniform float uAuroraTeal;   // 0..1
uniform float uSmoke;        // 0..1.5
uniform float uMaskScale;    // 0.55..1.45
uniform float uMaskY;        // 0.32..0.64 (from top)
uniform float uMaskDarken;   // 0.20..1.50 aurora mask crispness
uniform float uMaskFx;       // 0.00..2.00 upward aurora curtain ray reach
uniform float uEyeGlow;      // 0..1.5
uniform float uSurge;        // 0..1 decaying touch surge
uniform vec2 uSurgeOrigin;   // aspect-corrected UV of tap
uniform float uStarPhase;    // -1 idle, 0..1 active shooting star
uniform float uShowLeaves;   // 0 or 1
uniform float uShowEmbers;   // 0 or 1
uniform float uAmoled;       // 0..1 black floor boost

uniform sampler2D uBackdrop; // RGB = website dojo sanctuary, A = sky openness matte
uniform sampler2D uMask;     // R = white-only Dojo mask stencil, G = isolated eyes, B = 3D relief heightfield
uniform sampler2D uLeaf;     // RGBA = dojo leaf silhouette

// ── Deterministic Hash & Value Noise ──
float hash12(vec2 p) {
  vec3 p3 = fract(vec3(p.xyx) * 0.1031);
  p3 += dot(p3, p3.yzx + 33.33);
  return fract((p3.x + p3.y) * p3.z);
}

vec2 hash22(vec2 p) {
  vec3 p3 = fract(vec3(p.xyx) * vec3(0.1031, 0.1030, 0.0973));
  p3 += dot(p3, p3.yzx + 33.33);
  return fract((p3.xx + p3.yz) * p3.zy);
}

float vnoise(vec2 p) {
  vec2 i = floor(p);
  vec2 f = fract(p);
  vec2 u = f * f * (3.0 - 2.0 * f);
  float a = hash12(i);
  float b = hash12(i + vec2(1.0, 0.0));
  float c = hash12(i + vec2(0.0, 1.0));
  float d = hash12(i + vec2(1.0, 1.0));
  return mix(mix(a, b, u.x), mix(c, d, u.x), u.y);
}

const mat2 ROT = mat2(0.80, -0.60, 0.60, 0.80);

float fbm(vec2 p) {
  float v = 0.0;
  float amp = 0.5;
  for (int i = 0; i < 5; i++) {
    v += amp * vnoise(p);
    p = ROT * p * 2.03 + vec2(17.1, 31.7);
    amp *= 0.5;
  }
  return v;
}

float ridgedFbm(vec2 p) {
  float v = 0.0;
  float amp = 0.52;
  float prev = 1.0;
  for (int i = 0; i < 5; i++) {
    float n = 1.0 - abs(vnoise(p) * 2.0 - 1.0);
    n = n * n;
    v += n * amp * prev;
    prev = mix(0.45, 1.0, n);
    p = ROT * p * 2.12 + vec2(9.4, -14.2);
    amp *= 0.52;
  }
  return v;
}

// ── Volumetric Curtain Aurora Borealis ──
vec3 evalAurora(vec2 uv, float t, float tealBlend) {
  vec3 acc = vec3(0.0);
  vec2 p = vec2((uv.x - 0.5) * 1.45, uv.y);

  for (int c = 0; c < 4; c++) {
    float fc = float(c);
    float dir = (c == 1 || c == 3) ? -1.0 : 1.0;
    float speed = (0.09 + fc * 0.028) * dir;
    float baseH = 0.50 + fc * 0.105;

    float fold1 = sin(p.x * (2.8 + fc * 0.85) + t * speed * 2.8 + fc * 1.9) * 0.075;
    float fold2 = sin(p.x * (6.2 - fc * 0.7) - t * speed * 1.9 + fc * 3.7) * 0.028;
    float foldNoise = (vnoise(vec2(p.x * 2.4 + t * 0.11 * dir, fc * 6.1 + t * 0.05)) - 0.5) * 0.095;
    float ribbonY = baseH + fold1 + fold2 + foldNoise;

    float dy = p.y - ribbonY;
    float lowerRim = exp(-pow(dy * 34.0, 2.0)) * 0.85;
    float bottomEdge = smoothstep(-0.028, 0.012, dy);
    float topFade = exp(-max(dy, 0.0) * (5.6 - fc * 0.55));
    float verticalMask = bottomEdge * topFade + lowerRim * 0.45;

    float rayPhase = p.x * (16.0 + fc * 5.0) + sin(p.x * 4.5 + t * 0.35 + fc) * 1.8 + t * speed * 3.0;
    float rays = pow(0.5 + 0.5 * sin(rayPhase), 1.6);
    float rayFine = vnoise(vec2(p.x * 26.0 + t * 0.22 * dir, p.y * 1.8 - t * 0.12 + fc * 4.0));
    float shimmer = mix(0.28, 1.45, rays * 0.52 + rayFine * 0.48);

    float arc = smoothstep(0.20, 0.82, fbm(vec2(p.x * 1.7 - t * 0.08 * dir, fc * 5.3 + p.y * 1.1)));

    float alt = clamp(dy * 4.2, 0.0, 1.0);
    vec3 dojoViolet = vec3(0.54, 0.22, 1.00);
    vec3 auroraTeal = vec3(0.10, 0.96, 0.78);
    vec3 lowCol     = mix(dojoViolet, auroraTeal, tealBlend * (c < 2 ? 0.92 : 0.48));
    vec3 midCol     = mix(vec3(0.58, 0.26, 0.98), vec3(0.28, 0.62, 0.98), tealBlend * 0.32);
    vec3 highCol    = vec3(0.84, 0.13, 0.52);

    vec3 curtainCol = mix(lowCol, midCol, smoothstep(0.0, 0.40, alt));
    curtainCol = mix(curtainCol, highCol, smoothstep(0.36, 0.95, alt));

    acc += curtainCol * verticalMask * shimmer * arc * (0.64 - fc * 0.09);
  }

  acc *= smoothstep(0.30, 0.48, uv.y) * smoothstep(1.04, 0.86, uv.y);
  return acc;
}

// ── Domain-Warped Volumetric Smokey Shader ──
vec2 evalSmokeField(vec2 uv, float t, float scale, float speed) {
  vec2 p = uv * scale;
  p.y -= t * speed;
  vec2 q = vec2(
    fbm(p + vec2(0.0, t * 0.055)),
    fbm(p + vec2(5.2, 1.3 - t * 0.075))
  );
  vec2 r = vec2(
    fbm(p + 3.1 * q + vec2(1.7, 9.2 + t * 0.085)),
    fbm(p + 3.1 * q + vec2(8.3, 2.8 - t * 0.065))
  );
  float density = fbm(p + 2.35 * r);
  float crest = smoothstep(0.46, 0.86, density) * smoothstep(0.28, 0.78, length(r));
  float billow = smoothstep(0.26, 0.82, density);
  return vec2(billow, crest);
}

// ── Background Satsui no Hadou Aura (Strictly in Background Atmosphere) ──
void evalBackgroundSatsui(
  vec2 uv,
  vec2 aspectUv,
  float t,
  float surge,
  float skyOpen,
  out vec3 addLight,
  out float voidDarken
) {
  vec2 flowUv = vec2((uv.x - 0.5) * 2.2, uv.y * 2.1 - t * (0.14 + surge * 0.12));
  vec2 warp = vec2(
    fbm(flowUv * 1.35 + vec2(2.4, -t * 0.08)),
    fbm(flowUv * 1.35 + vec2(-3.8, 1.7 - t * 0.10))
  );

  float kiField = fbm(flowUv * 1.55 + (warp - 0.5) * 1.9);
  float kiVeins = ridgedFbm(flowUv * 2.25 + (warp - 0.5) * 1.65);

  float verticalBand = smoothstep(0.05, 0.34, uv.y) * smoothstep(0.96, 0.42, uv.y);
  float breath = 0.82 + 0.18 * sin(t * 0.75 + uv.x * 2.0);

  voidDarken = smoothstep(0.42, 0.80, fbm(flowUv * 2.0 - warp * 1.5)) * verticalBand * skyOpen * 0.42;

  vec3 colDeepPurple = vec3(0.32, 0.06, 0.74);
  vec3 colCrimson    = vec3(0.76, 0.05, 0.16);
  vec3 colMagenta    = vec3(0.68, 0.14, 0.86);

  float wash = smoothstep(0.24, 0.82, kiField) * verticalBand * breath;
  float veins = pow(clamp(kiVeins, 0.0, 1.0), 3.4) * verticalBand * (0.65 + surge * 0.85);

  vec3 washCol = mix(colDeepPurple, colCrimson, smoothstep(0.32, 0.78, warp.x * 0.7 + warp.y * 0.45 + surge * 0.25));
  vec3 veinCol = mix(colMagenta, vec3(0.95, 0.14, 0.28), 0.48 + surge * 0.38);

  float shock = 0.0;
  if (surge > 0.005) {
    float distFromTap = length(aspectUv - uSurgeOrigin);
    float waveR = (1.0 - surge) * 0.78;
    float ring = exp(-pow((distFromTap - waveR) * 18.0, 2.0));
    shock = ring * surge * smoothstep(0.60, 0.22, distFromTap) * 0.85;
  }

  addLight = (washCol * wash * 0.56 + veinCol * veins * 0.68 + mix(colCrimson, colMagenta, 0.5) * shock)
           * (0.35 + 0.65 * skyOpen)
           * (1.0 + surge * 0.55);
}

// ── Procedural Twinkling Night Stars ──
float evalStars(vec2 uv, float t) {
  vec2 grid = uv * vec2(42.0, 88.0);
  vec2 id = floor(grid);
  vec2 f = fract(grid) - 0.5;
  vec2 rnd = hash22(id);
  if (rnd.x < 0.78) return 0.0;
  vec2 pos = (rnd - 0.5) * 0.65;
  float d = length(f - pos);
  float twinkle = 0.45 + 0.55 * sin(t * (1.5 + rnd.y * 3.8) + rnd.x * 62.0);
  float core = smoothstep(0.08, 0.0, d);
  return core * twinkle * (0.5 + 0.5 * rnd.y);
}

// ── Seamless Website Violet Shooting Star ──
vec3 evalShootingStar(vec2 uv, float phase) {
  if (phase < 0.0 || phase > 1.0) return vec3(0.0);
  vec2 startPos = vec2(0.92, 0.89);
  vec2 endPos   = vec2(0.14, 0.58);
  vec2 head = mix(startPos, endPos, phase);
  vec2 dir  = normalize(endPos - startPos);
  float tailLen = 0.19;

  vec2 rel = uv - head;
  float tProj = clamp(dot(rel, -dir), 0.0, tailLen);
  vec2 closest = -dir * tProj;
  float segDist = length(rel - closest);
  float taper = 1.0 - (tProj / tailLen);
  taper = taper * taper;

  float core = exp(-segDist * 390.0) * taper;
  float halo = exp(-segDist * 68.0) * taper * 0.52;
  float headGlow = exp(-length(rel) * 145.0) * 0.95;
  float fade = sin(phase * 3.14159265);
  return (vec3(1.0, 0.95, 1.0) * (core + headGlow) + vec3(0.66, 0.30, 0.98) * halo) * fade * 1.15;
}

// ── ACES Filmic Tone Mapping ──
vec3 acesFilm(vec3 x) {
  const float a = 2.51;
  const float b = 0.03;
  const float c = 2.43;
  const float d = 0.59;
  const float e = 0.14;
  return clamp((x * (a * x + b)) / (x * (c * x + d) + e), 0.0, 1.0);
}

// ── Steady Contained Purple Eye Glow ──
vec3 evalEyeGlow(vec2 maskUv, vec2 eyeCenter, float t) {
  vec2 d = maskUv - eyeCenter;
  vec2 p = vec2(d.x / 0.056, d.y / 0.044);
  float r2 = dot(p, p);

  float pulse = 0.90 + 0.10 * sin(t * 1.8);
  float softHalo = exp(-r2 * 1.35) * 0.55 * pulse;
  float irisCore = exp(-r2 * 5.2) * 0.82;

  vec3 colViolet = vec3(0.64, 0.28, 0.98);
  vec3 colCore   = vec3(0.92, 0.80, 1.00);
  return colViolet * softHalo + colCore * irisCore;
}

// ── Rising Satsui Embers ──
vec3 evalEmbers(vec2 aspectUv, float t, float surge) {
  vec3 col = vec3(0.0);
  for (int i = 0; i < 24; i++) {
    float fi = float(i);
    float seed = hash12(vec2(fi, 3.17));
    float speed = 0.085 + seed * 0.13 + surge * 0.06;
    float life = fract(t * speed + hash12(vec2(fi, 9.41)));
    float xBase = (hash12(vec2(fi, 1.23)) - 0.5) * 1.15;
    float x = xBase + sin(t * (1.1 + seed * 1.8) + fi * 2.1) * 0.055;
    float y = -0.52 + life * 1.12;
    vec2 pos = vec2(x, y);
    float d = length(aspectUv - pos);
    float size = mix(0.0055, 0.0020, life);
    float glow = exp(-d / size) * sin(life * 3.14159);
    vec3 eCol = (mod(fi, 3.0) < 1.3)
      ? vec3(1.0, 0.26, 0.24)
      : vec3(0.76, 0.45, 1.0);
    col += eCol * glow * (0.45 + 0.55 * seed);
  }
  return col;
}

// ── Website Drifting Dark Leaf Silhouettes ──
float evalLeaves(vec2 uv, float t) {
  float occ = 0.0;
  for (int i = 0; i < 6; i++) {
    float fi = float(i);
    float s1 = hash12(vec2(fi, 11.7));
    float s2 = hash12(vec2(fi, 23.4));
    float dur = 16.0 + s1 * 18.0;
    float prog = fract(t / dur + s2);
    vec2 center = vec2(
      mix(-0.15, 1.15, prog),
      fract(0.18 + s1 * 0.72 - prog * 0.28) + sin(t * 0.7 + fi * 1.9) * 0.04
    );
    float ang = t * (0.35 + s2 * 0.5) * (mod(fi, 2.0) < 1.0 ? 1.0 : -1.0) + fi;
    float ca = cos(ang), sa = sin(ang);
    float sz = mix(0.032, 0.068, s1);
    vec2 rel = (uv - center) * vec2(1.0, uRes.y / uRes.x);
    rel = mat2(ca, -sa, sa, ca) * rel / sz + 0.5;
    if (rel.x > 0.0 && rel.x < 1.0 && rel.y > 0.0 && rel.y < 1.0) {
      vec4 tex = texture(uLeaf, vec2(rel.x, 1.0 - rel.y));
      float fade = sin(prog * 3.14159);
      occ = max(occ, tex.a * fade * (0.28 + 0.35 * s2));
    }
  }
  return occ;
}

void main() {
  vec2 uv = vUv;
  float aspect = uRes.x / max(uRes.y, 1.0);
  vec2 aspectUv = vec2((uv.x - 0.5) * aspect, uv.y - 0.5);

  // 1. Website breathing zoom (22s period) & organic sway (28s X / 19s Y)
  float breathe = 1.0 + 0.5 * (sin(uTime * 6.2831853 / 22.0) + 1.0) * 0.022;
  vec2 sway = vec2(
    sin(uTime * 6.2831853 / 28.0 + 0.3) * 0.008,
    sin(uTime * 6.2831853 / 19.0 + 1.2) * 0.004
  );

  // 2. Map 3:2 Dojo Sanctuary backdrop cleanly into portrait viewport with Home Screen swipe pan
  float bgAspect = 1.5;
  float viewSpanX = clamp(aspect / bgAspect * 1.42, 0.38, 0.62);
  float panX = mix(0.02, 1.0 - viewSpanX - 0.02, uSwipe);
  vec2 bgUv = vec2(
    panX + ((uv.x - 0.5) / breathe + 0.5) * viewSpanX + sway.x + uTilt.x * 0.028,
    1.0 - clamp(((uv.y - 0.5) / breathe + 0.5) * 0.94 + 0.03 + sway.y - uTilt.y * 0.018, 0.002, 0.998)
  );
  bgUv.x = clamp(bgUv.x, 0.002, 0.998);

  vec4 bgSample = texture(uBackdrop, bgUv);
  vec3 bgCol = bgSample.rgb;
  float skyOpen = bgSample.a;

  bgCol = mix(bgCol, pow(bgCol, vec3(1.38)) * 0.85, uAmoled);

  // Website purple nebula pulse along misty mountain valley
  float valleyBand = exp(-pow((uv.y - 0.34) * 5.2, 2.0)) * skyOpen;
  float valleyPulse = 0.75 + 0.25 * sin(uTime * 0.55);
  bgCol += vec3(0.28, 0.08, 0.54) * valleyBand * 0.22 * valleyPulse * (1.0 - uAmoled * 0.55);

  // Live twinkling cosmic stars in open sky
  float stars = evalStars(uv + vec2(uSwipe * 0.08 + uTilt.x * 0.016, -uTilt.y * 0.010), uTime);
  bgCol += vec3(0.88, 0.80, 1.0) * stars * skyOpen * smoothstep(0.32, 0.62, uv.y) * 0.65;

  // 3. Ambient Polar Aurora Curtains Flowing Into the Sky (occluded behind Torii gates & temple)
  vec2 auroraUv = uv + vec2((uSwipe - 0.5) * 0.12 + uTilt.x * 0.032, -uTilt.y * 0.020);
  vec3 ambientAurora = evalAurora(auroraUv, uTime, uAuroraTeal) * uAurora;
  float upperSkyMask = skyOpen * smoothstep(0.24, 0.50, uv.y);
  float floorReflMask = skyOpen * smoothstep(0.24, 0.04, uv.y) * 0.18;
  bgCol += ambientAurora * (upperSkyMask * 0.44 + floorReflMask);

  // Occasional Website Shooting Star
  vec3 starCol = evalShootingStar(uv, uStarPhase) * skyOpen;
  bgCol += starCol;

  // 4. Background Satsui no Hadou Aura (Atmospheric Crimson-Violet Dark Ki)
  vec3 satsuiLight;
  float satsuiVoid;
  evalBackgroundSatsui(uv, aspectUv, uTime, uSurge, skyOpen, satsuiLight, satsuiVoid);
  bgCol *= (1.0 - satsuiVoid * clamp(uSatsui, 0.0, 1.35));
  bgCol += satsuiLight * uSatsui;

  // 5. Rising Volumetric Smoke Emerging UPWARD From the Black Silhouettes (Strictly Behind Black Parts!)
  vec2 smokeUvBack = vec2(uv.x * aspect + (uSwipe - 0.5) * 0.25 + uTilt.x * 0.048, uv.y - uTilt.y * 0.022);
  vec2 smokeBack = evalSmokeField(smokeUvBack, uTime * 0.72, 2.6, 0.095);
  vec2 smokeUvWisp = vec2(uv.x * aspect * 1.42 + uTime * 0.022 + uTilt.x * 0.072, uv.y * 1.32 + 1.7 - uTilt.y * 0.032);
  vec2 smokeWisp = evalSmokeField(smokeUvWisp, uTime * 0.96, 3.6, 0.118);

  float openBehindSil = smoothstep(0.08, 0.45, skyOpen);
  float riseOrigin = smoothstep(0.05, 0.24, uv.y);
  float riseBillow = smoothstep(0.72, 0.20, uv.y) * riseOrigin;
  float riseWisps  = smoothstep(0.78, 0.30, uv.y) * smoothstep(0.14, 0.32, uv.y) * smoothstep(0.32, 0.85, smokeWisp.x);

  float smokeScale = clamp(uSmoke / 1.35, 0.0, 1.18);
  float smokeAmt = clamp((smokeBack.x * riseBillow * 0.78 + riseWisps * 0.52) * smokeScale, 0.0, 0.92) * openBehindSil;

  vec3 smokeDeep  = vec3(0.06, 0.02, 0.14);
  vec3 smokeMid   = vec3(0.26, 0.09, 0.54);
  vec3 smokeCrest = mix(vec3(0.56, 0.22, 0.94), vec3(0.28, 0.58, 0.92), uAuroraTeal * 0.28 * smoothstep(0.30, 0.68, uv.y));
  smokeCrest = mix(smokeCrest, vec3(0.80, 0.12, 0.30), clamp(uSatsui * 0.38 + uSurge * 0.45, 0.0, 0.78));

  float lightGrad = clamp(smokeBack.y * 0.62 + smokeWisp.y * 0.48 + smoothstep(0.18, 0.62, uv.y) * 0.24, 0.0, 1.0);
  vec3 smokeCol = mix(smokeDeep, smokeMid, smoothstep(0.08, 0.50, lightGrad));
  smokeCol = mix(smokeCol, smokeCrest, smoothstep(0.42, 0.90, lightGrad));

  bgCol = mix(bgCol, smokeCol, smokeAmt * 0.86);
  bgCol += smokeCrest * smokeBack.y * riseBillow * openBehindSil * smokeScale * 0.22;

  // 6. Mask Anchor (Zero idle bobbing when still; subtle gyro depth parallax when phone moves)
  vec2 maskCenterUv = vec2(0.5 - uTilt.x * 0.018, 1.0 - uMaskY + uTilt.y * 0.014);
  vec2 maskCenterAspect = vec2((maskCenterUv.x - 0.5) * aspect, maskCenterUv.y - 0.5);

  float maskH = 0.385 * uMaskScale;
  float maskW = maskH * (544.0 / 744.0);
  vec2 maskLocal = (aspectUv - maskCenterAspect) / vec2(maskW, maskH);

  // 7. AURORA BOREALIS FORMS THE SHADOW COUNCIL DOJO MASK!
  vec2 maskUv = vec2(maskLocal.x + 0.5, 0.5 - maskLocal.y);

  vec3 col = bgCol;
  float maskAlpha = 0.0;

  if (maskUv.x > -0.22 && maskUv.x < 1.22 && maskUv.y > -0.52 && maskUv.y < 1.08) {
    float foldWarp = fbm(vec2(maskUv.x * 2.8 - uTime * 0.14, maskUv.y * 2.0 - uTime * 0.16));
    float waveA = sin(maskUv.x * 9.5 + uTime * 0.78 + foldWarp * 4.2);
    float waveB = sin(maskUv.x * 26.0 - uTime * 1.25 + foldWarp * 5.8 + sin(maskUv.y * 4.0 - uTime * 0.45) * 1.6);
    float rayStriations = pow(0.5 + 0.5 * waveB, 2.2);
    float verticalSheet = pow(0.5 + 0.5 * waveA, 1.45);
    float auroraCloud = fbm(vec2(maskUv.x * 3.4 - uTime * 0.12, maskUv.y * 2.6 - uTime * 0.21));
    float curtainMod = mix(0.10, 1.42, rayStriations * 0.46 + verticalSheet * 0.34 + auroraCloud * 0.20);

    float bodyStencil = 0.0;
    float eyeIris = 0.0;
    float reliefH = 0.0;
    if (maskUv.x > 0.0 && maskUv.x < 1.0 && maskUv.y > 0.0 && maskUv.y < 1.0) {
      vec3 mTex = texture(uMask, maskUv).rgb;
      bodyStencil = mTex.r;
      eyeIris     = mTex.g;
      reliefH     = mTex.b;
      maskAlpha   = clamp(bodyStencil + eyeIris, 0.0, 1.0);
    }

    // Silky Interleaved-Gradient Jittered 18-Step Upward Aurora Curtain Ray March
    float igNoise = fract(52.9829189 * fract(dot(gl_FragCoord.xy, vec2(0.06711056, 0.00583715))));
    vec3 rayAccum = vec3(0.0);
    float rayReach = 0.48 * uMaskFx;
    if (rayReach > 0.005) {
      const int STEPS = 18;
      for (int i = 0; i < STEPS; i++) {
        float frac = (float(i) + igNoise) / float(STEPS);
        float swayX = (sin(maskUv.x * 6.5 + frac * 3.2 + uTime * 0.78) * 0.024
                    + (vnoise(vec2(maskUv.x * 6.0 + uTime * 0.20, frac * 3.2 - uTime * 0.24)) - 0.5) * 0.030) * frac;
        vec2 sampleUv = vec2(maskUv.x + swayX, maskUv.y + frac * rayReach);
        if (sampleUv.x > 0.0 && sampleUv.x < 1.0 && sampleUv.y > 0.0 && sampleUv.y < 1.0) {
          float sMask = texture(uMask, sampleUv).r;
          if (sMask > 0.005) {
            vec3 rLow  = mix(vec3(0.46, 0.08, 1.00), vec3(0.00, 0.94, 0.56), uAuroraTeal * 0.94);
            vec3 rMid  = mix(vec3(0.52, 0.08, 1.00), vec3(0.14, 0.44, 0.98), uAuroraTeal * 0.35);
            vec3 rHigh = mix(vec3(0.86, 0.05, 0.50), vec3(0.96, 0.08, 0.20), clamp(uSatsui * 0.65 + uSurge * 0.78, 0.0, 1.0));
            vec3 stepCol = mix(rLow, rMid, smoothstep(0.0, 0.40, frac));
            stepCol = mix(stepCol, rHigh, smoothstep(0.35, 0.95, frac));

            float falloff = exp(-frac * 2.85) * (1.0 - frac * 0.18);
            rayAccum += stepCol * sMask * falloff;
          }
        }
      }
      rayAccum /= float(STEPS) * 0.32;
    }

    float maskAlt = clamp(1.0 - maskUv.y, 0.0, 1.0);
    float localRibbon = 0.5 + 0.5 * sin(maskUv.x * 8.2 - maskUv.y * 3.8 + uTime * 0.72 + foldWarp * 4.2);

    vec3 colTeal   = vec3(0.00, 0.94, 0.56);
    vec3 colCyan   = vec3(0.04, 0.68, 0.92);
    vec3 colViolet = vec3(0.46, 0.06, 1.00);
    vec3 colMagen  = mix(vec3(0.86, 0.05, 0.50), vec3(0.96, 0.08, 0.22), clamp(uSatsui * 0.65 + uSurge * 0.78, 0.0, 1.0));

    float ionEdge = smoothstep(0.36, 0.02, reliefH) * smoothstep(0.0, 0.09, reliefH);
    float tealAmt = uAuroraTeal * clamp((1.0 - maskAlt * 0.78) * 0.78 + ionEdge * 0.48 + (localRibbon - 0.5) * 0.38, 0.0, 1.0);

    vec3 bodyAurora = mix(colViolet, colTeal, tealAmt);
    bodyAurora = mix(bodyAurora, colCyan, uAuroraTeal * smoothstep(0.40, 0.88, localRibbon) * 0.22);
    bodyAurora = mix(bodyAurora, colMagen, smoothstep(0.48, 0.96, maskAlt + (auroraCloud - 0.5) * 0.40) * 0.82);

    float bodyEnergy = (0.10 + 0.72 * curtainMod + ionEdge * 0.36) * clamp(uMaskDarken, 0.2, 1.5);
    vec3 maskBodyGlow = bodyAurora * bodyStencil * bodyEnergy;

    float faceRadius = length((maskUv - vec2(0.5, 0.54)) * vec2(2.3, 2.2));
    float organicCavity = smoothstep(1.05, 0.45, faceRadius) * (1.0 - bodyStencil);
    float rayCavityMask = mix(1.0, 0.42, organicCavity * clamp(uMaskDarken * 0.75, 0.0, 1.0));

    float toriiDepth = mix(0.24, 1.0, skyOpen);
    vec3 totalAuroraMask = (rayAccum * (0.36 + 0.72 * curtainMod) * 0.80 * rayCavityMask + maskBodyGlow * 0.62) * uAurora * toriiDepth;
    col += totalAuroraMask;

    // Piercing Celestial Violet-White Eyes inside the dark starry eye sockets
    if (uEyeGlow > 0.01 && maskUv.x > 0.0 && maskUv.x < 1.0 && maskUv.y > 0.0 && maskUv.y < 1.0) {
      vec2 eyeL = vec2(0.3348, 0.5374);
      vec2 eyeR = vec2(0.6655, 0.5374);

      vec3 glowL = evalEyeGlow(maskUv, eyeL, uTime);
      vec3 glowR = evalEyeGlow(maskUv, eyeR, uTime);
      col += (glowL + glowR) * clamp(uEyeGlow, 0.0, 1.45) * 0.88 * toriiDepth;

      vec3 irisCol = vec3(0.96, 0.90, 1.0);
      col = mix(col, irisCol, eyeIris * clamp(uEyeGlow, 0.0, 1.0) * 0.95 * toriiDepth);
    }
  }

  // 8. Soft Upper Translucent Smoke Tendrils Curling Over Lower Mask ONLY (Zero Haze Over Black Bottom Silhouettes!)
  float upperMaskVeil = smoothstep(0.68, 0.34, uv.y) * smoothstep(0.24, 0.38, uv.y)
                      * smoothstep(0.38, 0.86, smokeWisp.x) * openBehindSil * clamp(uSmoke / 1.4, 0.0, 1.1) * 0.32;
  col = mix(col, smokeCol, upperMaskVeil);

  // 9. Satsui Rising Embers
  if (uShowEmbers > 0.5) {
    col += evalEmbers(aspectUv + vec2(uTilt.x * 0.04, -uTilt.y * 0.02), uTime, uSurge) * (0.45 + uSatsui * 0.65);
  }

  // 10. Website Drifting Dark Leaves
  if (uShowLeaves > 0.5) {
    float leafOcc = evalLeaves(uv + vec2(uTilt.x * 0.055, -uTilt.y * 0.028), uTime);
    col = mix(col, vec3(0.04, 0.015, 0.08), leafOcc * (1.0 - maskAlpha * 0.5));
  }

  // 11. Vignette + ACES Filmic Tone Mapping + Anti-Banding Film Grain
  float vig = smoothstep(1.16, 0.42, length((uv - 0.5) * vec2(1.15, 1.0)));
  col *= mix(0.64, 1.0, vig);

  col = mix(col, acesFilm(col * 1.18), 0.78);

  float grain = (hash12(gl_FragCoord.xy + fract(uTime) * 100.0) - 0.5) * 0.015;
  col = clamp(col + grain, 0.0, 1.0);

  fragColor = vec4(col, 1.0);
}
