#version 300 es
precision mediump float;

in highp vec2 vUv;
out mediump vec4 fragColor;

// Zero-loop, zero-sqrt-vignette, zero-division native composite (stars/leaves/embers moved to Pass 3 sprites)
uniform highp float uAspect;       // CPU-hoisted width / height
uniform highp float uTime;
uniform highp float uZoom;         // 0..1 Android 11+ system launcher zoom
uniform mediump float uSatsui;     // 0..1.5
uniform mediump float uAurora;     // 0..1.5
uniform mediump float uAuroraTeal; // 0..1
uniform mediump float uSmoke;      // 0..1.5
uniform mediump float uMaskDarken; // 0.20..1.50 aurora mask crispness
uniform mediump float uEyeGlow;    // 0..1.5
uniform mediump float uSurge;      // 0..1 decaying touch surge
uniform highp vec2 uSurgeOrigin;   // aspect-corrected UV of tap
uniform mediump float uStarPhase;  // -1 idle, 0..1 active shooting star
uniform mediump float uAmoled;     // 0..1 black floor boost
uniform int uSkipMaskNoise;        // 1 on Potato tiers to save vnoise2/sin inside mask body

// CPU-hoisted frame-constant transforms & pulses
uniform highp vec4 uBgXform;       // (scaleX, offsetX, scaleY, offsetY) -> bgUv
uniform highp vec4 uMaskXform;     // (scaleX, offsetX, scaleY, offsetY) -> maskUv
uniform mediump vec3 uFrameAux;    // (valleyPulse, eyePulse, grainPhase)

uniform sampler2D uBackdrop;       // RGB = website dojo sanctuary, A = sky openness matte
uniform sampler2D uMask;           // R = white-only Dojo mask stencil, G = isolated eyes, B = 3D relief heightfield
uniform sampler2D uNoise;          // RG8 = 256x256 tileable value-noise LUT
uniform sampler2D uAtmosSky;       // Pass-1 adaptive half-res MRT0: ambient aurora + Satsui aura
uniform sampler2D uAtmosSmoke;     // Pass-1 adaptive half-res MRT1: premultiplied volumetric rising smoke
uniform sampler2D uAtmosRay;       // Pass-1 adaptive half-res MRT2: upward aurora curtain ray-march + curtainMod

mediump vec2 vnoise2(highp vec2 p) {
  highp vec2 i = floor(p);
  mediump vec2 f = fract(p);
  mediump vec2 u = f * f * (3.0 - 2.0 * f);
  return textureLod(uNoise, (i + vec2(u) + 0.5) * (1.0 / 256.0), 0.0).rg;
}

// ── Seamless Website Violet Shooting Star ──
mediump vec3 evalShootingStar(highp vec2 uv, mediump float phase) {
  const highp vec2 startPos = vec2(0.92, 0.89);
  const highp vec2 endPos   = vec2(0.14, 0.58);
  highp vec2 head = mix(startPos, endPos, float(phase));
  highp vec2 rel = uv - head;
  if (dot(rel, rel) > 0.058) return vec3(0.0);

  highp vec2 dir = normalize(endPos - startPos);
  const highp float tailLen = 0.19;
  highp float tProj = clamp(dot(rel, -dir), 0.0, tailLen);
  highp vec2 closest = -dir * tProj;
  mediump float segDist = float(length(rel - closest));
  mediump float taper = 1.0 - float(tProj / tailLen);
  taper = taper * taper;

  mediump float core = exp(-segDist * 390.0) * taper;
  mediump float halo = exp(-segDist * 68.0) * taper * 0.52;
  mediump float headGlow = exp(-float(length(rel)) * 145.0) * 0.95;
  mediump float fade = sin(phase * 3.14159265);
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
mediump vec3 evalEyeGlow(highp vec2 maskUv, highp vec2 eyeCenter, mediump float pulse) {
  mediump vec2 d = vec2(maskUv - eyeCenter);
  mediump vec2 p = vec2(d.x * 17.857143, d.y * 22.727273);
  mediump float r2 = dot(p, p);
  if (r2 > 9.0) return vec3(0.0);

  mediump float softHalo = exp(-r2 * 1.35) * 0.55 * pulse;
  mediump float irisCore = exp(-r2 * 5.2) * 0.82;

  const mediump vec3 colViolet = vec3(0.64, 0.28, 0.98);
  const mediump vec3 colCore   = vec3(0.92, 0.80, 1.00);
  return colViolet * softHalo + colCore * irisCore;
}

void main() {
  highp vec2 uv = vUv;

  // 1. Native-resolution Dojo Sanctuary backdrop with CPU-hoisted breathing/sway/pan/tilt UV
  highp vec2 bgUv = clamp(uv * uBgXform.xz + uBgXform.yw, 0.002, 0.998);
  mediump vec4 bgSample = texture(uBackdrop, bgUv);
  mediump vec3 bgCol = bgSample.rgb;
  mediump float skyOpen = bgSample.a;

  if (uAmoled > 0.002) {
    bgCol = mix(bgCol, pow(bgCol, vec3(1.38)) * 0.85, uAmoled);
  }

  // Website purple nebula pulse along misty mountain valley (guarded to skip exp() on 55% of sky)
  if (skyOpen > 0.005) {
    mediump float dv = (float(uv.y) - 0.34) * 5.2;
    if (abs(dv) < 2.6) {
      mediump float valleyBand = exp(-(dv * dv)) * skyOpen;
      bgCol += vec3(0.28, 0.08, 0.54) * valleyBand * 0.22 * uFrameAux.x * (1.0 - uAmoled * 0.55);
    }
  }

  // 2. Composite Pass-1 Ambient Aurora & Satsui no Hadou behind crisp Torii/temple matte
  if ((uAurora > 0.005 && skyOpen > 0.005 && uv.y > 0.30) || uSatsui > 0.005) {
    mediump vec4 skyAtmos = textureLod(uAtmosSky, uv, 0.0);
    if (uSatsui > 0.005) {
      bgCol *= (1.0 - skyAtmos.a * skyOpen * clamp(uSatsui, 0.0, 1.35));
      mediump float satsuiMask = mix(skyOpen, 0.35 + 0.65 * skyOpen, clamp(uSatsui, 0.0, 1.0));
      bgCol += (skyAtmos.rgb * 2.0) * satsuiMask;
    } else {
      bgCol += (skyAtmos.rgb * 2.0) * skyOpen;
    }
  }

  // Occasional Website Shooting Star
  if (uStarPhase >= 0.0 && uStarPhase <= 1.0 && skyOpen > 0.005) {
    bgCol += evalShootingStar(uv, uStarPhase) * skyOpen;
  }

  // Lightweight zero-FBM violet-teal Aurora ripple on tap / unlock flare when Satsui == 0
  if (uSatsui <= 0.005 && uSurge > 0.005 && skyOpen > 0.005) {
    highp vec2 aspectUv = vec2((uv.x - 0.5) * uAspect, uv.y - 0.5);
    mediump float distTap = float(length(aspectUv - uSurgeOrigin));
    mediump float waveR = (1.0 - uSurge) * 0.72;
    mediump float dr = (distTap - waveR) * 14.0;
    mediump float ring = exp(-(dr * dr)) * uSurge * smoothstep(0.65, 0.12, distTap) * skyOpen;
    mediump vec3 rippleCol = mix(vec3(0.54, 0.22, 1.00), vec3(0.10, 0.94, 0.74), uAuroraTeal * 0.45);
    bgCol += rippleCol * ring * 0.34;
  }

  // 3. Composite Pass-1 Volumetric Rising Smoke Strictly Behind Crisp Full-Res Black Silhouettes
  mediump float openBehindSil = smoothstep(0.08, 0.45, skyOpen);
  mediump vec4 smokeAtmos = vec4(0.0);
  if (uSmoke > 0.005 && openBehindSil > 0.002 && uv.y > 0.05 && uv.y < 0.78) {
    smokeAtmos = textureLod(uAtmosSmoke, uv, 0.0);
    bgCol = bgCol * (1.0 - smokeAtmos.a * openBehindSil) + smokeAtmos.rgb * openBehindSil;
  }

  // 4. Native Full-Res Dojo Oni Mask + Pass-1 Upward Aurora Curtain Rays (CPU-hoisted maskUv)
  highp vec2 maskUv = uv * uMaskXform.xz + uMaskXform.yw;
  mediump vec3 col = bgCol;

  if (maskUv.x > -0.06 && maskUv.x < 1.06 && maskUv.y > -0.52 && maskUv.y < 1.04 && (uAurora > 0.005 || uEyeGlow > 0.01)) {
    mediump float bodyStencil = 0.0;
    mediump float eyeIris = 0.0;
    mediump float reliefH = 0.0;
    bool inMaskRect = (maskUv.x > 0.0 && maskUv.x < 1.0 && maskUv.y > 0.0 && maskUv.y < 1.0);
    if (inMaskRect) {
      // Explicit LOD 0 eliminates non-uniform branch dFdx/dFdy mip-level border seams on Mali/ANGLE/SwiftShader
      mediump vec3 mTex = textureLod(uMask, maskUv, 0.0).rgb;
      bodyStencil = mTex.r;
      eyeIris     = mTex.g;
      reliefH     = mTex.b;
    }

    mediump float toriiDepth = mix(0.24, 1.0, skyOpen);

    if (uAurora > 0.005) {
      mediump vec4 rayAtmos = textureLod(uAtmosRay, uv, 0.0);
      mediump vec3 rayScaled = rayAtmos.rgb * 2.0;
      mediump float curtainMod = rayAtmos.a * 2.0;

      mediump vec3 maskBodyGlow = vec3(0.0);
      if (bodyStencil > 0.004) {
        mediump float maskAlt = clamp(1.0 - float(maskUv.y), 0.0, 1.0);
        mediump float localRibbon;
        mediump float cloudBias;
        if (uSkipMaskNoise != 0) {
          // Potato fast path: reuse Pass-1 curtainMod directly (0 extra LUT taps or trig inside mask)
          localRibbon = clamp(curtainMod * 0.7, 0.0, 1.0);
          cloudBias = (curtainMod - 0.72) * 0.28;
        } else {
          mediump vec2 mNoise = vnoise2(vec2(maskUv.x * 3.0 - uTime * 0.14, maskUv.y * 2.2 - uTime * 0.18));
          localRibbon = 0.5 + 0.5 * sin(float(mod(maskUv.x * 8.2 - maskUv.y * 3.8 + uTime * 0.72, 6.2831853)) + mNoise.x * 4.2);
          cloudBias = (mNoise.y - 0.5) * 0.40;
        }

        const mediump vec3 colTeal   = vec3(0.00, 0.94, 0.56);
        const mediump vec3 colCyan   = vec3(0.04, 0.68, 0.92);
        const mediump vec3 colViolet = vec3(0.46, 0.06, 1.00);
        mediump vec3 colMagen = mix(vec3(0.86, 0.05, 0.50), vec3(0.96, 0.08, 0.22), clamp(uSatsui * 0.65 + uSurge * 0.78, 0.0, 1.0));

        mediump float ionEdge = smoothstep(0.36, 0.02, reliefH) * smoothstep(0.0, 0.09, reliefH);
        mediump float tealAmt = uAuroraTeal * clamp((1.0 - maskAlt * 0.78) * 0.78 + ionEdge * 0.48 + (localRibbon - 0.5) * 0.38, 0.0, 1.0);

        mediump vec3 bodyAurora = mix(colViolet, colTeal, tealAmt);
        bodyAurora = mix(bodyAurora, colCyan, uAuroraTeal * smoothstep(0.40, 0.88, localRibbon) * 0.22);
        bodyAurora = mix(bodyAurora, colMagen, smoothstep(0.48, 0.96, maskAlt + cloudBias) * 0.82);

        mediump float bodyEnergy = (0.10 + 0.72 * curtainMod + ionEdge * 0.36) * clamp(uMaskDarken, 0.2, 1.5);
        maskBodyGlow = bodyAurora * bodyStencil * bodyEnergy;
      }

      mediump vec2 fd = vec2((maskUv - vec2(0.5, 0.54)) * vec2(2.3, 2.2));
      mediump float organicCavity = smoothstep(1.1025, 0.2025, dot(fd, fd)) * (1.0 - bodyStencil);
      mediump float rayCavityMask = mix(1.0, 0.42, organicCavity * clamp(uMaskDarken * 0.75, 0.0, 1.0));

      mediump vec3 totalAuroraMask = (rayScaled * rayCavityMask + maskBodyGlow * 0.62) * uAurora * toriiDepth;
      col += totalAuroraMask;
    }

    // Piercing Celestial Violet-White Eyes inside the dark starry eye sockets
    if (uEyeGlow > 0.01 && inMaskRect) {
      const highp vec2 eyeL = vec2(0.3348, 0.5374);
      const highp vec2 eyeR = vec2(0.6655, 0.5374);

      mediump vec3 glowL = evalEyeGlow(maskUv, eyeL, uFrameAux.y);
      mediump vec3 glowR = evalEyeGlow(maskUv, eyeR, uFrameAux.y);
      col += (glowL + glowR) * clamp(uEyeGlow, 0.0, 1.45) * 0.88 * toriiDepth;

      if (eyeIris > 0.004) {
        const mediump vec3 irisCol = vec3(0.96, 0.90, 1.0);
        col = mix(col, irisCol, eyeIris * clamp(uEyeGlow, 0.0, 1.0) * 0.95 * toriiDepth);
      }
    }
  }

  // 5. Soft Upper Translucent Smoke Tendrils Curling Over Lower Mask ONLY (Zero Haze Over Black Bottom Silhouettes!)
  if (smokeAtmos.a > 0.002 && uv.y > 0.24 && uv.y < 0.68) {
    mediump float veilMask = smoothstep(0.68, 0.34, float(uv.y)) * smoothstep(0.24, 0.38, float(uv.y)) * openBehindSil * 0.34;
    mediump float veilAmt = clamp(smokeAtmos.a * veilMask, 0.0, 0.35);
    col = col * (1.0 - veilAmt) + smokeAtmos.rgb * veilMask;
  }

  // 6. Squared-Distance Vignette (0 sqrt) + Launcher Zoom Dim + ACES Filmic + Interleaved-Gradient Dither
  mediump vec2 vv = vec2((uv - 0.5) * vec2(1.15, 1.0));
  mediump float vig = smoothstep(1.3456, 0.1764, dot(vv, vv));
  col *= mix(0.64, 1.0, vig) * mix(1.0, 0.88, float(uZoom));

  col = mix(col, acesFilm(col * 1.18), 0.78);

  highp float igDither = fract(52.9829189 * fract(dot(gl_FragCoord.xy, vec2(0.06711056, 0.00583715)) + float(uFrameAux.z)));
  col = clamp(col + (float(igDither) - 0.5) * 0.014, 0.0, 1.0);

  fragColor = vec4(col, 1.0);
}
