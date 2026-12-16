#version 300 es
precision highp float;

in vec2 vUv;
out vec4 fragColor;

uniform vec2 uRes;
uniform float uTime;
uniform float uSwipe;        // 0..1 Android launcher page offset
uniform float uZoom;         // 0..1 Android 11+ system launcher zoom (app drawer / unlock / recents)
uniform vec2 uTilt;          // scaled gyro parallax tilt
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
uniform sampler2D uNoise;    // RG8 = 256x256 tileable cubic value-noise LUT (128 KB L2-resident)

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

const mat2 ROT = mat2(0.80, -0.60, 0.60, 0.80);

// Hardware-bilinear cubic value noise via 256x256 RG8 LUT (1 texture tap vs 4x hash12 ALU)
float vnoise(vec2 p) {
  vec2 i = floor(p);
  vec2 f = fract(p);
  vec2 u = f * f * (3.0 - 2.0 * f);
  return textureLod(uNoise, (i + u + 0.5) * (1.0 / 256.0), 0.0).r;
}

vec2 vnoise2(vec2 p) {
  vec2 i = floor(p);
  vec2 f = fract(p);
  vec2 u = f * f * (3.0 - 2.0 * f);
  return textureLod(uNoise, (i + u + 0.5) * (1.0 / 256.0), 0.0).rg;
}

vec2 fbm3_2(vec2 p) {
  vec2 v = vec2(0.0);
  float amp = 0.5;
  for (int i = 0; i < 3; i++) {
    v += amp * vnoise2(p);
    p = ROT * p * 2.03 + vec2(17.1, 31.7);
    amp *= 0.5;
  }
  return v + 0.046875;
}

// Octave-tuned FBM helpers preserving exact 5-octave mean (0.484375) without over-amplifying low octaves
float fbm3(vec2 p) {
  float v = 0.0;
  float amp = 0.5;
  for (int i = 0; i < 3; i++) {
    v += amp * vnoise(p);
    p = ROT * p * 2.03 + vec2(17.1, 31.7);
    amp *= 0.5;
  }
  return v + 0.046875; // Expected mean of omitted octaves 4+5: 0.5 * (0.0625 + 0.03125)
}

float fbm4(vec2 p) {
  float v = 0.0;
  float amp = 0.5;
  for (int i = 0; i < 4; i++) {
    v += amp * vnoise(p);
    p = ROT * p * 2.03 + vec2(17.1, 31.7);
    amp *= 0.5;
  }
  return v + 0.015625; // Expected mean of omitted octave 5: 0.5 * 0.03125
}

float ridgedFbm4(vec2 p) {
  float v = 0.0;
  float amp = 0.52;
  float prev = 1.0;
  for (int i = 0; i < 4; i++) {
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
mediump vec3 evalAurora(vec2 uv, float t, mediump float tealBlend) {
  mediump float skyEnv = smoothstep(0.30, 0.48, uv.y) * smoothstep(1.04, 0.86, uv.y);
  if (skyEnv <= 0.001) return vec3(0.0);

  mediump vec3 acc = vec3(0.0);
  vec2 p = vec2((uv.x - 0.5) * 1.45, uv.y);

  // Hoist loop-invariant palette colors
  const mediump vec3 dojoViolet = vec3(0.54, 0.22, 1.00);
  const mediump vec3 auroraTeal = vec3(0.10, 0.96, 0.78);
  const mediump vec3 highCol    = vec3(0.84, 0.13, 0.52);
  mediump vec3 lowColBright = mix(dojoViolet, auroraTeal, tealBlend * 0.92);
  mediump vec3 lowColSoft   = mix(dojoViolet, auroraTeal, tealBlend * 0.48);
  mediump vec3 midCol       = mix(vec3(0.58, 0.26, 0.98), vec3(0.28, 0.62, 0.98), tealBlend * 0.32);

  for (int c = 0; c < 4; c++) {
    float fc = float(c);
    float dir = (c == 1 || c == 3) ? -1.0 : 1.0;
    float speed = (0.09 + fc * 0.028) * dir;
    float baseH = 0.50 + fc * 0.105;
    // Analytic pre-reject before sin/vnoise: |fold1+fold2+foldNoise| <= 0.151, so p.y < baseH-0.24 guarantees dy < -0.09
    if (p.y < baseH - 0.24) continue;

    float fold1 = sin(p.x * (2.8 + fc * 0.85) + t * speed * 2.8 + fc * 1.9) * 0.075;
    float fold2 = sin(p.x * (6.2 - fc * 0.7) - t * speed * 1.9 + fc * 3.7) * 0.028;
    float foldNoise = (vnoise(vec2(p.x * 2.4 + t * 0.11 * dir, fc * 6.1 + t * 0.05)) - 0.5) * 0.095;
    float ribbonY = baseH + fold1 + fold2 + foldNoise;

    float dy = p.y - ribbonY;
    // Early-out before expensive shimmer/FBM when pixel is far below or above this curtain band
    if (dy < -0.09 || dy > 0.78) continue;

    float dy34 = dy * 34.0;
    float lowerRim = exp(-(dy34 * dy34)) * 0.85;
    float bottomEdge = smoothstep(-0.028, 0.012, dy);
    float topFade = exp(-max(dy, 0.0) * (5.6 - fc * 0.55));
    mediump float verticalMask = bottomEdge * topFade + lowerRim * 0.45;
    if (verticalMask <= 0.002) continue;

    float rayPhase = p.x * (16.0 + fc * 5.0) + sin(p.x * 4.5 + t * 0.35 + fc) * 1.8 + t * speed * 3.0;
    float sRay = 0.5 + 0.5 * sin(rayPhase);
    float rays = sRay * sqrt(sRay); // Fast approximation to pow(sRay, 1.6) avoiding log2/exp2
    float rayFine = vnoise(vec2(p.x * 26.0 + t * 0.22 * dir, p.y * 1.8 - t * 0.12 + fc * 4.0));
    mediump float shimmer = mix(0.28, 1.45, rays * 0.52 + rayFine * 0.48);

    mediump float arc = smoothstep(0.20, 0.82, fbm3(vec2(p.x * 1.7 - t * 0.08 * dir, fc * 5.3 + p.y * 1.1)));

    mediump float alt = clamp(dy * 4.2, 0.0, 1.0);
    mediump vec3 lowCol = (c < 2) ? lowColBright : lowColSoft;
    mediump vec3 curtainCol = mix(lowCol, midCol, smoothstep(0.0, 0.40, alt));
    curtainCol = mix(curtainCol, highCol, smoothstep(0.36, 0.95, alt));

    acc += curtainCol * verticalMask * shimmer * arc * (0.64 - fc * 0.09);
  }

  return acc * skyEnv;
}

// ── Domain-Warped Volumetric Smokey Shader ──
mediump vec2 evalSmokeField(vec2 uv, float t, float scale, float speed) {
  vec2 p = uv * scale;
  p.y -= t * speed;
  // Dual-channel RG hardware-bilinear LUT evaluates both warp components in a single 3-tap pass
  vec2 q = fbm3_2(p + vec2(0.0, t * 0.055));
  vec2 r = fbm3_2(p + 3.1 * q + vec2(1.7, 9.2 + t * 0.065));
  float density = fbm4(p + 2.35 * r);
  mediump float crest = smoothstep(0.46, 0.86, density) * smoothstep(0.28, 0.78, length(r));
  mediump float billow = smoothstep(0.26, 0.82, density);
  return vec2(billow, crest);
}

// ── Background Satsui no Hadou Aura (Strictly in Background Atmosphere) ──
void evalBackgroundSatsui(
  vec2 uv,
  vec2 aspectUv,
  float t,
  float surge,
  float skyOpen,
  out mediump vec3 addLight,
  out mediump float voidDarken
) {
  float verticalBand = smoothstep(0.05, 0.34, uv.y) * smoothstep(0.96, 0.42, uv.y);
  if (verticalBand <= 0.002 && surge <= 0.005) {
    addLight = vec3(0.0);
    voidDarken = 0.0;
    return;
  }

  vec2 flowUv = vec2((uv.x - 0.5) * 2.2, uv.y * 2.1 - t * (0.14 + surge * 0.12));
  vec2 warp = fbm3_2(flowUv * 1.35 + vec2(2.4, -t * 0.08));

  float kiField = fbm4(flowUv * 1.55 + (warp - 0.5) * 1.9);
  float kiVeins = ridgedFbm4(flowUv * 2.25 + (warp - 0.5) * 1.65);

  float breath = 0.82 + 0.18 * sin(t * 0.75 + uv.x * 2.0);

  voidDarken = (skyOpen > 0.005)
    ? smoothstep(0.42, 0.80, fbm3(flowUv * 2.0 - warp * 1.5)) * verticalBand * skyOpen * 0.42
    : 0.0;

  const mediump vec3 colDeepPurple = vec3(0.32, 0.06, 0.74);
  const mediump vec3 colCrimson    = vec3(0.76, 0.05, 0.16);
  const mediump vec3 colMagenta    = vec3(0.68, 0.14, 0.86);

  mediump float wash = smoothstep(0.24, 0.82, kiField) * verticalBand * breath;
  float kv = clamp(kiVeins, 0.0, 1.0);
  float kv2 = kv * kv;
  mediump float veins = kv2 * kv * sqrt(kv) * verticalBand * (0.65 + surge * 0.85);

  mediump vec3 washCol = mix(colDeepPurple, colCrimson, smoothstep(0.32, 0.78, warp.x * 0.7 + warp.y * 0.45 + surge * 0.25));
  mediump vec3 veinCol = mix(colMagenta, vec3(0.95, 0.14, 0.28), 0.48 + surge * 0.38);

  mediump float shock = 0.0;
  if (surge > 0.005) {
    float distFromTap = length(aspectUv - uSurgeOrigin);
    float waveR = (1.0 - surge) * 0.78;
    float dr = (distFromTap - waveR) * 18.0;
    float ring = exp(-(dr * dr));
    shock = ring * surge * smoothstep(0.60, 0.22, distFromTap) * 0.85;
  }

  addLight = (washCol * wash * 0.56 + veinCol * veins * 0.68 + mix(colCrimson, colMagenta, 0.5) * shock)
           * (0.35 + 0.65 * skyOpen)
           * (1.0 + surge * 0.55);
}

// ── Procedural Twinkling Night Stars ──
mediump float evalStars(vec2 uv, float t) {
  vec2 grid = uv * vec2(42.0, 88.0);
  vec2 id = floor(grid);
  vec2 rnd = hash22(id);
  if (rnd.x < 0.78) return 0.0;
  vec2 f = fract(grid) - 0.5;
  vec2 pos = (rnd - 0.5) * 0.65;
  float d = length(f - pos);
  if (d >= 0.08) return 0.0;
  float twinkle = 0.45 + 0.55 * sin(t * (1.5 + rnd.y * 3.8) + rnd.x * 62.0);
  float core = smoothstep(0.08, 0.0, d);
  return core * twinkle * (0.5 + 0.5 * rnd.y);
}

// ── Seamless Website Violet Shooting Star ──
mediump vec3 evalShootingStar(vec2 uv, float phase) {
  const vec2 startPos = vec2(0.92, 0.89);
  const vec2 endPos   = vec2(0.14, 0.58);
  vec2 head = mix(startPos, endPos, phase);
  vec2 rel = uv - head;
  // Cheap bounding reject: shooting star tail + halo never exceeds 0.24 UV radius
  if (dot(rel, rel) > 0.058) return vec3(0.0);

  vec2 dir  = normalize(endPos - startPos);
  const float tailLen = 0.19;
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
mediump vec3 acesFilm(mediump vec3 x) {
  const mediump float a = 2.51;
  const mediump float b = 0.03;
  const mediump float c = 2.43;
  const mediump float d = 0.59;
  const mediump float e = 0.14;
  return clamp((x * (a * x + b)) / (x * (c * x + d) + e), 0.0, 1.0);
}

// ── Steady Contained Purple Eye Glow ──
mediump vec3 evalEyeGlow(vec2 maskUv, vec2 eyeCenter, float pulse) {
  vec2 d = maskUv - eyeCenter;
  vec2 p = vec2(d.x * 17.857143, d.y * 22.727273); // 1/0.056, 1/0.044
  float r2 = dot(p, p);
  if (r2 > 9.0) return vec3(0.0);

  float softHalo = exp(-r2 * 1.35) * 0.55 * pulse;
  float irisCore = exp(-r2 * 5.2) * 0.82;

  const mediump vec3 colViolet = vec3(0.64, 0.28, 0.98);
  const mediump vec3 colCore   = vec3(0.92, 0.80, 1.00);
  return colViolet * softHalo + colCore * irisCore;
}

// ── Rising Satsui Embers ──
mediump vec3 evalEmbers(vec2 aspectUv, float t, float surge) {
  mediump vec3 col = vec3(0.0);
  for (int i = 0; i < 24; i++) {
    float fi = float(i);
    float seed = hash12(vec2(fi, 3.17));
    float speed = 0.085 + seed * 0.13 + surge * 0.06;
    float life = fract(t * speed + hash12(vec2(fi, 9.41)));
    float y = -0.52 + life * 1.12;
    float dy = aspectUv.y - y;
    if (abs(dy) > 0.055) continue;

    float xBase = (hash12(vec2(fi, 1.23)) - 0.5) * 1.15;
    float x = xBase + sin(t * (1.1 + seed * 1.8) + fi * 2.1) * 0.055;
    float dx = aspectUv.x - x;
    if (abs(dx) > 0.055) continue;

    float d = sqrt(dx * dx + dy * dy);
    float size = mix(0.0055, 0.0020, life);
    float glow = exp(-d / size) * sin(life * 3.14159);
    mediump vec3 eCol = (mod(fi, 3.0) < 1.3)
      ? vec3(1.0, 0.26, 0.24)
      : vec3(0.76, 0.45, 1.0);
    col += eCol * glow * (0.45 + 0.55 * seed);
  }
  return col;
}

// ── Website Drifting Dark Leaf Silhouettes ──
mediump float evalLeaves(vec2 uv, float t, float invAspect) {
  mediump float occ = 0.0;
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
    float sz = mix(0.032, 0.068, s1);
    vec2 rel = (uv - center) * vec2(1.0, invAspect);
    // Cheap AABB reject skips 98%+ of screen pixels before trig + texture fetch
    if (abs(rel.x) > sz * 0.75 || abs(rel.y) > sz * 0.75) continue;

    float ang = t * (0.35 + s2 * 0.5) * (mod(fi, 2.0) < 1.0 ? 1.0 : -1.0) + fi;
    float ca = cos(ang), sa = sin(ang);
    rel = mat2(ca, -sa, sa, ca) * rel / sz + 0.5;
    if (rel.x > 0.0 && rel.x < 1.0 && rel.y > 0.0 && rel.y < 1.0) {
      float a = texture(uLeaf, vec2(rel.x, 1.0 - rel.y)).a;
      float fade = sin(prog * 3.14159);
      occ = max(occ, a * fade * (0.28 + 0.35 * s2));
    }
  }
  return occ;
}

void main() {
  vec2 uv = vUv;
  float invAspect = uRes.y / max(uRes.x, 1.0);
  float aspect = uRes.x / max(uRes.y, 1.0);
  vec2 aspectUv = vec2((uv.x - 0.5) * aspect, uv.y - 0.5);

  // 1. Website breathing zoom (22s period), Android 11+ launcher zoom, & organic sway
  float zoomPush = 1.0 + uZoom * 0.065;
  float breathe = (1.0 + 0.5 * (sin(uTime * 0.28559933) + 1.0) * 0.022) * zoomPush;
  vec2 sway = vec2(
    sin(uTime * 0.22439948 + 0.3) * 0.008,
    sin(uTime * 0.33069396 + 1.2) * 0.004
  );

  // 2. Cover-fit 3:2 Dojo Sanctuary backdrop cleanly across portrait phones, foldables, and tablets
  const float bgAspect = 1.5;
  float viewSpanX = clamp(aspect / bgAspect * 1.42, 0.38, 0.96);
  float viewSpanY = clamp((viewSpanX * bgAspect) / max(aspect, 0.25) * 0.66, 0.58, 0.94);
  float panX = mix(0.02, max(0.02, 1.0 - viewSpanX - 0.02), uSwipe);
  vec2 bgUv = vec2(
    panX + ((uv.x - 0.5) / breathe + 0.5) * viewSpanX + sway.x + uTilt.x * 0.028,
    1.0 - clamp(((uv.y - 0.5) / breathe + 0.5) * viewSpanY + (1.0 - viewSpanY) * 0.5 + sway.y - uTilt.y * 0.018, 0.002, 0.998)
  );
  bgUv.x = clamp(bgUv.x, 0.002, 0.998);

  vec4 bgSample = texture(uBackdrop, bgUv);
  mediump vec3 bgCol = bgSample.rgb;
  mediump float skyOpen = bgSample.a;

  if (uAmoled > 0.002) {
    bgCol = mix(bgCol, pow(bgCol, vec3(1.38)) * 0.85, uAmoled);
  }

  // Website purple nebula pulse along misty mountain valley
  if (skyOpen > 0.005) {
    float dv = (uv.y - 0.34) * 5.2;
    float valleyBand = exp(-(dv * dv)) * skyOpen;
    float valleyPulse = 0.75 + 0.25 * sin(uTime * 0.55);
    bgCol += vec3(0.28, 0.08, 0.54) * valleyBand * 0.22 * valleyPulse * (1.0 - uAmoled * 0.55);
  }

  // Live twinkling cosmic stars in open sky
  if (skyOpen > 0.005 && uv.y > 0.32) {
    mediump float stars = evalStars(uv + vec2(uSwipe * 0.08 + uTilt.x * 0.016, -uTilt.y * 0.010), uTime);
    bgCol += vec3(0.88, 0.80, 1.0) * stars * skyOpen * smoothstep(0.32, 0.62, uv.y) * 0.65;
  }

  // 3. Ambient Polar Aurora Curtains Flowing Into the Sky (occluded behind Torii gates & temple)
  if (uAurora > 0.005 && skyOpen > 0.005 && uv.y > 0.30) {
    vec2 auroraUv = uv + vec2((uSwipe - 0.5) * 0.12 + uTilt.x * 0.032, -uTilt.y * 0.020);
    mediump vec3 ambientAurora = evalAurora(auroraUv, uTime, uAuroraTeal) * uAurora;
    mediump float upperSkyMask = skyOpen * smoothstep(0.24, 0.50, uv.y);
    bgCol += ambientAurora * (upperSkyMask * 0.44);
  }

  // Occasional Website Shooting Star
  if (uStarPhase >= 0.0 && uStarPhase <= 1.0 && skyOpen > 0.005) {
    bgCol += evalShootingStar(uv, uStarPhase) * skyOpen;
  }

  // 4. Background Satsui no Hadou Aura (Strictly skipped when uSatsui == 0!)
  if (uSatsui > 0.005) {
    mediump vec3 satsuiLight;
    mediump float satsuiVoid;
    evalBackgroundSatsui(uv, aspectUv, uTime, uSurge, skyOpen, satsuiLight, satsuiVoid);
    bgCol *= (1.0 - satsuiVoid * clamp(uSatsui, 0.0, 1.35));
    bgCol += satsuiLight * uSatsui;
  } else if (uSurge > 0.005 && skyOpen > 0.005) {
    // Lightweight zero-FBM violet-teal Aurora ripple on Home Screen tap / unlock flare at default settings
    float distTap = length(aspectUv - uSurgeOrigin);
    float waveR = (1.0 - uSurge) * 0.72;
    float dr = (distTap - waveR) * 14.0;
    mediump float ring = exp(-(dr * dr)) * uSurge * smoothstep(0.65, 0.12, distTap) * skyOpen;
    mediump vec3 rippleCol = mix(vec3(0.54, 0.22, 1.00), vec3(0.10, 0.94, 0.74), uAuroraTeal * 0.45);
    bgCol += rippleCol * ring * 0.34;
  }

  // 5. Rising Volumetric Smoke Emerging UPWARD From the Black Silhouettes (Strictly Behind Black Parts!)
  mediump float openBehindSil = smoothstep(0.08, 0.45, skyOpen);
  mediump float riseBillow = smoothstep(0.72, 0.20, uv.y) * smoothstep(0.05, 0.24, uv.y);
  mediump float wispBand   = smoothstep(0.78, 0.30, uv.y) * smoothstep(0.14, 0.32, uv.y);
  mediump vec2 smokeWisp = vec2(0.0);
  mediump vec3 smokeCol  = vec3(0.0);
  bool hasSmokeWisp = false;

  if (uSmoke > 0.005 && openBehindSil > 0.002 && (riseBillow > 0.002 || wispBand > 0.002)) {
    mediump vec2 smokeBack = vec2(0.0);
    if (riseBillow > 0.002) {
      vec2 smokeUvBack = vec2(uv.x * aspect + (uSwipe - 0.5) * 0.25 + uTilt.x * 0.048, uv.y - uTilt.y * 0.022);
      smokeBack = evalSmokeField(smokeUvBack, uTime * 0.72, 2.6, 0.095);
    }
    if (wispBand > 0.002) {
      vec2 smokeUvWisp = vec2(uv.x * aspect * 1.42 + uTime * 0.022 + uTilt.x * 0.072, uv.y * 1.32 + 1.7 - uTilt.y * 0.032);
      smokeWisp = evalSmokeField(smokeUvWisp, uTime * 0.96, 3.6, 0.118);
      hasSmokeWisp = true;
    }

    mediump float riseWisps = wispBand * smoothstep(0.32, 0.85, smokeWisp.x);
    mediump float smokeScale = clamp(uSmoke * 0.7407407, 0.0, 1.18);
    mediump float smokeAmt = clamp((smokeBack.x * riseBillow * 0.78 + riseWisps * 0.52) * smokeScale, 0.0, 0.92) * openBehindSil;

    const mediump vec3 smokeDeep = vec3(0.06, 0.02, 0.14);
    const mediump vec3 smokeMid  = vec3(0.26, 0.09, 0.54);
    mediump vec3 smokeCrest = mix(vec3(0.56, 0.22, 0.94), vec3(0.28, 0.58, 0.92), uAuroraTeal * 0.28 * smoothstep(0.30, 0.68, uv.y));
    smokeCrest = mix(smokeCrest, vec3(0.80, 0.12, 0.30), clamp(uSatsui * 0.38 + uSurge * 0.45, 0.0, 0.78));

    mediump float lightGrad = clamp(smokeBack.y * 0.62 + smokeWisp.y * 0.48 + smoothstep(0.18, 0.62, uv.y) * 0.24, 0.0, 1.0);
    smokeCol = mix(smokeDeep, smokeMid, smoothstep(0.08, 0.50, lightGrad));
    smokeCol = mix(smokeCol, smokeCrest, smoothstep(0.42, 0.90, lightGrad));

    bgCol = mix(bgCol, smokeCol, smokeAmt * 0.86);
    bgCol += smokeCrest * smokeBack.y * riseBillow * openBehindSil * smokeScale * 0.22;
  }

  // 6. Mask Anchor (Zero idle bobbing when still; subtle gyro depth parallax + launcher zoom depth)
  vec2 maskCenterUv = vec2(0.5 - uTilt.x * 0.018, 1.0 - uMaskY + uTilt.y * 0.014);
  vec2 maskCenterAspect = vec2((maskCenterUv.x - 0.5) * aspect, maskCenterUv.y - 0.5);

  float maskH = min(0.385 * uMaskScale * (1.0 - uZoom * 0.035), (0.96 * aspect) / 0.7311828);
  float maskW = maskH * 0.7311828; // 544 / 744
  vec2 maskLocal = (aspectUv - maskCenterAspect) / vec2(maskW, maskH);

  // 7. AURORA BOREALIS FORMS THE SHADOW COUNCIL DOJO MASK!
  vec2 maskUv = vec2(maskLocal.x + 0.5, 0.5 - maskLocal.y);

  mediump vec3 col = bgCol;
  mediump float maskAlpha = 0.0;

  if (maskUv.x > -0.06 && maskUv.x < 1.06 && maskUv.y > -0.52 && maskUv.y < 1.04 && (uAurora > 0.005 || uEyeGlow > 0.01)) {
    mediump float bodyStencil = 0.0;
    mediump float eyeIris = 0.0;
    mediump float reliefH = 0.0;
    bool inMaskRect = (maskUv.x > 0.0 && maskUv.x < 1.0 && maskUv.y > 0.0 && maskUv.y < 1.0);
    if (inMaskRect) {
      vec3 mTex = texture(uMask, maskUv).rgb;
      bodyStencil = mTex.r;
      eyeIris     = mTex.g;
      reliefH     = mTex.b;
      maskAlpha   = clamp(bodyStencil + eyeIris, 0.0, 1.0);
    }

    mediump float toriiDepth = mix(0.24, 1.0, skyOpen);

    if (uAurora > 0.005) {
      float foldWarp = fbm3(vec2(maskUv.x * 2.8 - uTime * 0.14, maskUv.y * 2.0 - uTime * 0.16));
      float waveA = sin(maskUv.x * 9.5 + uTime * 0.78 + foldWarp * 4.2);
      float waveB = sin(maskUv.x * 26.0 - uTime * 1.25 + foldWarp * 5.8 + sin(maskUv.y * 4.0 - uTime * 0.45) * 1.6);
      float sB = 0.5 + 0.5 * waveB;
      float sA = 0.5 + 0.5 * waveA;
      float rayStriations = sB * sB;
      float verticalSheet = sA * sqrt(sA);
      float auroraCloud = fbm3(vec2(maskUv.x * 3.4 - uTime * 0.12, maskUv.y * 2.6 - uTime * 0.21));
      mediump float curtainMod = mix(0.10, 1.42, rayStriations * 0.46 + verticalSheet * 0.34 + auroraCloud * 0.20);

      // Silky Interleaved-Gradient Jittered Upward Aurora Curtain Ray March (hoisted colors + early bounds break)
      mediump vec3 rayAccum = vec3(0.0);
      float rayReach = 0.48 * uMaskFx;
      if (rayReach > 0.005 && (maskUv.y + rayReach) > 0.0 && maskUv.y < 1.0) {
        float igNoise = fract(52.9829189 * fract(dot(gl_FragCoord.xy, vec2(0.06711056, 0.00583715))));
        mediump float satMix = clamp(uSatsui * 0.65 + uSurge * 0.78, 0.0, 1.0);
        mediump vec3 rLow  = mix(vec3(0.46, 0.08, 1.00), vec3(0.00, 0.94, 0.56), uAuroraTeal * 0.94);
        mediump vec3 rMid  = mix(vec3(0.52, 0.08, 1.00), vec3(0.14, 0.44, 0.98), uAuroraTeal * 0.35);
        mediump vec3 rHigh = mix(vec3(0.86, 0.05, 0.50), vec3(0.96, 0.08, 0.20), satMix);

        const int STEPS = 18;
        const float INV_STEPS = 1.0 / 18.0;
        float stepDy = rayReach * INV_STEPS;
        // Jump directly past empty upper-sky steps where sy <= 0.0 (100% bit-exact)
        int iStart = (maskUv.y < 0.0) ? clamp(int(floor(-maskUv.y / stepDy)), 0, STEPS) : 0;
        float basePhase1 = maskUv.x * 6.5 + uTime * 0.78;
        float basePhase2 = maskUv.x * 11.3 - uTime * 0.92;
        for (int i = iStart; i < STEPS; i++) {
          float frac = (float(i) + igNoise) * INV_STEPS;
          float sy = maskUv.y + frac * rayReach;
          if (sy >= 1.0) break;
          if (sy <= 0.0) continue;
          float swayX = (sin(basePhase1 + frac * 3.2) * 0.024
                      + sin(basePhase2 + frac * 4.7) * 0.014) * frac;
          float sx = maskUv.x + swayX;
          if (sx > 0.0 && sx < 1.0) {
            mediump float sMask = textureLod(uMask, vec2(sx, sy), 0.0).r;
            if (sMask > 0.005) {
              mediump vec3 stepCol = mix(rLow, rMid, smoothstep(0.0, 0.40, frac));
              stepCol = mix(stepCol, rHigh, smoothstep(0.35, 0.95, frac));
              mediump float falloff = exp(-frac * 2.85) * (1.0 - frac * 0.18);
              rayAccum += stepCol * sMask * falloff;
            }
          }
        }
        rayAccum *= (INV_STEPS / 0.32);
      }

      mediump vec3 maskBodyGlow = vec3(0.0);
      if (bodyStencil > 0.004) {
        float maskAlt = clamp(1.0 - maskUv.y, 0.0, 1.0);
        float localRibbon = 0.5 + 0.5 * sin(maskUv.x * 8.2 - maskUv.y * 3.8 + uTime * 0.72 + foldWarp * 4.2);

        const mediump vec3 colTeal   = vec3(0.00, 0.94, 0.56);
        const mediump vec3 colCyan   = vec3(0.04, 0.68, 0.92);
        const mediump vec3 colViolet = vec3(0.46, 0.06, 1.00);
        mediump vec3 colMagen = mix(vec3(0.86, 0.05, 0.50), vec3(0.96, 0.08, 0.22), clamp(uSatsui * 0.65 + uSurge * 0.78, 0.0, 1.0));

        mediump float ionEdge = smoothstep(0.36, 0.02, reliefH) * smoothstep(0.0, 0.09, reliefH);
        mediump float tealAmt = uAuroraTeal * clamp((1.0 - maskAlt * 0.78) * 0.78 + ionEdge * 0.48 + (localRibbon - 0.5) * 0.38, 0.0, 1.0);

        mediump vec3 bodyAurora = mix(colViolet, colTeal, tealAmt);
        bodyAurora = mix(bodyAurora, colCyan, uAuroraTeal * smoothstep(0.40, 0.88, localRibbon) * 0.22);
        bodyAurora = mix(bodyAurora, colMagen, smoothstep(0.48, 0.96, maskAlt + (auroraCloud - 0.5) * 0.40) * 0.82);

        mediump float bodyEnergy = (0.10 + 0.72 * curtainMod + ionEdge * 0.36) * clamp(uMaskDarken, 0.2, 1.5);
        maskBodyGlow = bodyAurora * bodyStencil * bodyEnergy;
      }

      float faceRadius = length((maskUv - vec2(0.5, 0.54)) * vec2(2.3, 2.2));
      mediump float organicCavity = smoothstep(1.05, 0.45, faceRadius) * (1.0 - bodyStencil);
      mediump float rayCavityMask = mix(1.0, 0.42, organicCavity * clamp(uMaskDarken * 0.75, 0.0, 1.0));

      mediump vec3 totalAuroraMask = (rayAccum * (0.36 + 0.72 * curtainMod) * 0.80 * rayCavityMask + maskBodyGlow * 0.62) * uAurora * toriiDepth;
      col += totalAuroraMask;
    }

    // Piercing Celestial Violet-White Eyes inside the dark starry eye sockets
    if (uEyeGlow > 0.01 && inMaskRect) {
      const vec2 eyeL = vec2(0.3348, 0.5374);
      const vec2 eyeR = vec2(0.6655, 0.5374);
      float eyePulse = 0.90 + 0.10 * sin(uTime * 1.8);

      mediump vec3 glowL = evalEyeGlow(maskUv, eyeL, eyePulse);
      mediump vec3 glowR = evalEyeGlow(maskUv, eyeR, eyePulse);
      col += (glowL + glowR) * clamp(uEyeGlow, 0.0, 1.45) * 0.88 * toriiDepth;

      if (eyeIris > 0.004) {
        const mediump vec3 irisCol = vec3(0.96, 0.90, 1.0);
        col = mix(col, irisCol, eyeIris * clamp(uEyeGlow, 0.0, 1.0) * 0.95 * toriiDepth);
      }
    }
  }

  // 8. Soft Upper Translucent Smoke Tendrils Curling Over Lower Mask ONLY (Zero Haze Over Black Bottom Silhouettes!)
  if (hasSmokeWisp) {
    mediump float upperMaskVeil = smoothstep(0.68, 0.34, uv.y) * smoothstep(0.24, 0.38, uv.y)
                                * smoothstep(0.38, 0.86, smokeWisp.x) * openBehindSil * clamp(uSmoke * 0.7142857, 0.0, 1.1) * 0.32;
    col = mix(col, smokeCol, upperMaskVeil);
  }

  // 9. Satsui Rising Embers
  if (uShowEmbers > 0.5) {
    col += evalEmbers(aspectUv + vec2(uTilt.x * 0.04, -uTilt.y * 0.02), uTime, uSurge) * (0.45 + uSatsui * 0.65);
  }

  // 10. Website Drifting Dark Leaves
  if (uShowLeaves > 0.5) {
    mediump float leafOcc = evalLeaves(uv + vec2(uTilt.x * 0.055, -uTilt.y * 0.028), uTime, invAspect);
    if (leafOcc > 0.002) {
      col = mix(col, vec3(0.04, 0.015, 0.08), leafOcc * (1.0 - maskAlpha * 0.5));
    }
  }

  // 11. Vignette + Launcher Zoom Dim + ACES Filmic Tone Mapping + Anti-Banding Film Grain
  mediump float vig = smoothstep(1.16, 0.42, length((uv - 0.5) * vec2(1.15, 1.0)));
  col *= mix(0.64, 1.0, vig) * mix(1.0, 0.88, uZoom);

  col = mix(col, acesFilm(col * 1.18), 0.78);

  mediump float grain = (hash12(gl_FragCoord.xy + fract(uTime) * 100.0) - 0.5) * 0.015;
  col = clamp(col + grain, 0.0, 1.0);

  fragColor = vec4(col, 1.0);
}
