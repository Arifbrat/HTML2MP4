#version 300 es
precision highp float;
out vec4 outColor;

uniform vec2 uRes;
uniform float uTime;
uniform vec2 uPointer;
uniform float uPointerActive;
uniform float uPlaying;
uniform float uBass;
uniform sampler2D uCoverTex;
uniform float uFlipCoverY;
uniform vec2 uCoverSize;
uniform sampler2D uBgTex;
uniform float uFlipBgY;
uniform vec2 uBgSize;
uniform vec3 uAccent;
uniform float uVertical;
uniform float uLrcMode;
uniform vec4 uCardRect;
uniform float uCardRad;
uniform vec4 uArtRect;
uniform float uArtRad;
uniform vec4 uVolRect;
uniform vec4 uRipple;
uniform float uScale;
uniform float uCssScale;
uniform float uStageScale;
uniform vec2 uStageCenter;
uniform float uStageOffsetY;
uniform float uCardAlpha;
uniform float uCardBlur;
uniform vec4 uLrcArtRect;
uniform float uLrcArtRad;
uniform vec4 uLrcInnerArtRect;
uniform float uLrcInnerArtRad;
uniform vec4 uLrcMetaRect;
uniform float uLrcMetaRad;
uniform float uLrcZoom;
uniform sampler2D uBackdropBlurTex;
uniform sampler2D uBackdropBlur12Tex;
uniform float uUseBackdropBlur;
uniform float uBackdropPass;
uniform float uStageOnlyPass;
uniform vec4 uLrcEqRect;
uniform float uLrcEqRadius;

vec2 orientTextureUv(vec2 uv, float flipY) {
  return vec2(uv.x, mix(uv.y, 1.0 - uv.y, step(0.5, flipY)));
}
vec4 sampleCoverTexture(vec2 uv, float lod) {
  return textureLod(uCoverTex, orientTextureUv(uv, uFlipCoverY), lod);
}
vec4 sampleBackgroundTexture(vec2 uv, float lod) {
  return textureLod(uBgTex, orientTextureUv(uv, uFlipBgY), lod);
}

float hash12(vec2 p) {
  vec3 p3 = fract(vec3(p.xyx) * 0.1031);
  p3 += dot(p3, p3.yzx + 33.33);
  return fract((p3.x + p3.y) * p3.z);
}

vec2 coverUV(vec2 uv, vec2 boxSize, vec2 texSize, float zoom) {
  float bA = boxSize.x / max(boxSize.y, 1.0);
  float tA = texSize.x / max(texSize.y, 1.0);
  vec2 sc = (bA > tA) ? vec2(1.0, tA / bA) : vec2(bA / tA, 1.0);
  return (uv - 0.5) * sc / max(zoom, 0.01) + 0.5;
}

vec3 boostSat(vec3 col, float sat) {
  float l = dot(col, vec3(0.299, 0.587, 0.114));
  return max(mix(vec3(l), col, sat), 0.0);
}

vec3 cssSaturate(vec3 col, float sat) {
  float l = dot(col, vec3(0.213, 0.715, 0.072));
  return max(mix(vec3(l), col, sat), 0.0);
}

vec3 blurBg(vec2 uv, float radiusUv, float lod) {
  vec3 acc = sampleBackgroundTexture(uv, lod).rgb * 0.16;
  const vec2 k[12] = vec2[12](
    vec2( 0.440,  0.000), vec2(-0.415,  0.376), vec2( 0.056, -0.660),
    vec2( 0.484,  0.576), vec2(-0.818, -0.146), vec2( 0.720, -0.542),
    vec2(-0.220,  0.930), vec2(-0.620, -0.785), vec2( 0.996,  0.088),
    vec2(-0.910,  0.414), vec2( 0.258,  0.966), vec2( 0.360, -0.933)
  );
  for (int i = 0; i < 12; i++) {
    float w = (i < 6) ? 0.09 : 0.05;
    float rScale = (i < 6) ? 0.62 : 1.0;
    acc += sampleBackgroundTexture(uv + k[i] * radiusUv * rScale, lod).rgb * w;
  }
  return acc;
}

float sdRoundedBox(vec2 p, vec2 b, float r) {
  float rr = min(r, min(b.x, b.y));
  vec2 q = abs(p) - b + rr;
  return min(max(q.x, q.y), 0.0) + length(max(q, 0.0)) - rr;
}

vec2 boxGrad(vec2 p, vec2 b, float r) {
  float e = 1.0;
  vec2 g = vec2(
    sdRoundedBox(p + vec2(e, 0.0), b, r) - sdRoundedBox(p - vec2(e, 0.0), b, r),
    sdRoundedBox(p + vec2(0.0, e), b, r) - sdRoundedBox(p - vec2(0.0, e), b, r)
  );
  float len = length(g);
  return len > 1e-5 ? g / len : vec2(0.0, 1.0);
}

vec3 squircleNormal(vec2 grad2, float d, float bezel, float slope) {
  float u = clamp(-d / max(bezel, 1.0), 0.0, 1.0);
  float w = 1.0 - u; float w2 = w * w; float w3 = w2 * w; float w4 = w2 * w2;
  float z = sqrt(sqrt(max(1.0 - w4, 0.0)));
  return normalize(vec3(grad2 * (w3 * slope), max(z * z * z, 1e-4)));
}

float fresnelSchlick(float cosT, float f0) {
  float x = clamp(1.0 - cosT, 0.0, 1.0); float x2 = x * x;
  return f0 + (1.0 - f0) * (x2 * x2 * x);
}

float specSharp(vec3 n, vec3 l, vec3 v, float steps) {
  vec3 h = normalize(l + v);
  float ndh = clamp(dot(n, h), 0.0, 1.0);
  float s = ndh * ndh; s = s * s; s = s * s;
  if (steps > 0.5) s = s * s;
  if (steps > 1.5) s = s * s;
  return s;
}

vec3 postAmbient(vec2 px, vec2 uv, vec3 col) {
  vec2 bAspect = vec2(uRes.x / max(uRes.y, 1.0), 1.0);
  vec2 bp = (uv - 0.5) * bAspect;
  float moteGlow = 0.0;
  for (int i = 0; i < 6; i++) {
    float fi = float(i);
    vec2 center = vec2(
      sin(uTime * (0.09 + fi * 0.017) + fi * 2.13) * 0.46 * bAspect.x,
      fract(fi * 0.193 + uTime * (0.014 + fi * 0.004)) * 1.26 - 0.63
    );
    float rad = 0.036 + mod(fi * 0.021, 0.044);
    moteGlow += smoothstep(rad, rad * 0.12, length(bp - center)) * (0.045 + 0.032 * sin(uTime * 0.8 + fi * 1.7));
  }
  col += mix(uAccent, vec3(0.95, 0.98, 1.0), 0.35) * moteGlow * (0.62 + uBass * 0.58 * uPlaying);
  vec2 pN = (px - 0.5 * uRes) / max(uRes.y, 1.0);
  float aspect = uRes.x / max(uRes.y, 1.0);
  float vig = smoothstep(0.32, 1.32, length(pN / vec2(max(aspect * 0.72, 0.55), 0.92)));
  return max(col * mix(1.0, 0.34, vig), 0.0);
}

vec3 ambientField(vec2 px, float lodShift, float bright) {
  vec2 uv = px / max(uRes, vec2(1.0));
  vec2 drift = vec2(sin(uTime * 0.09), cos(uTime * 0.07)) * 0.011;
  float zoom = 1.08 + uBass * 0.036 * uPlaying;
  vec2 cuv = coverUV(uv + drift, uRes, uBgSize, zoom);
  float lod = clamp(3.35 + lodShift, 1.8, 5.6);
  float radUv = clamp(0.016 * (lod / 3.35), 0.006, 0.032);
  float beatBright = bright * (1.0 + uBass * 0.14 * uPlaying);
  return postAmbient(px, uv, boostSat(blurBg(cuv, radUv, lod), 1.24) * beatBright);
}

/* Single-tap LOD-matched sample for cheap prismatic R/B dispersion on glass bevels */
vec3 fastBgSample(vec2 px, float lodShift, float bright) {
  vec2 uv = px / max(uRes, vec2(1.0));
  vec2 drift = vec2(sin(uTime * 0.09), cos(uTime * 0.07)) * 0.011;
  float zoom = 1.08 + uBass * 0.036 * uPlaying;
  vec2 cuv = coverUV(uv + drift, uRes, uBgSize, zoom);
  float lod = clamp(3.85 + lodShift, 2.0, 5.8);
  float beatBright = bright * (1.0 + uBass * 0.14 * uPlaying);
  return postAmbient(px, uv, boostSat(sampleBackgroundTexture(cuv, lod).rgb, 1.24) * beatBright);
}

vec3 smokedColor(vec3 bg) {
  float luma = dot(bg, vec3(0.299, 0.587, 0.114));
  return mix(bg, vec3(0.032, 0.036, 0.048), mix(0.38, 0.64, smoothstep(0.20, 0.76, luma)));
}

vec3 sampleArtBox(vec2 pxCard, vec4 artRect, float zoom, float lod) {
  vec2 artMin = artRect.xy - artRect.zw;
  vec2 artSize = max(artRect.zw * 2.0, vec2(1.0));
  vec2 cuv = coverUV((pxCard - artMin) / artSize, artSize, uCoverSize, zoom);
  return boostSat(sampleCoverTexture(cuv, lod).rgb, 1.06);
}

vec3 sampleArt(vec2 pxCard, float zoom, float lod) {
  return sampleArtBox(pxCard, uArtRect, zoom, lod);
}

vec4 sampleLrcArt(vec2 pxCard, float zoom, float lod) {
  vec2 artMin = uLrcInnerArtRect.xy - uLrcInnerArtRect.zw;
  vec2 artSize = max(uLrcInnerArtRect.zw * 2.0, vec2(1.0));
  vec2 cuv = coverUV((pxCard - artMin) / artSize, artSize, uCoverSize, zoom);
  return textureLod(uCoverTex, orientTextureUv(cuv, uFlipCoverY), lod);
}

vec3 blurLrcBackdrop(vec2 px, float blurBoost) {
  if (uUseBackdropBlur > 0.5) {
    vec2 uv = px / max(uRes, vec2(1.0));
    return texture(uBackdropBlurTex, uv).rgb;
  }
  return ambientField(px, 0.0, 0.50);
}

vec3 shadeLrcGlassIsland(vec2 px, vec2 pxCard, vec4 rect, float rad, float d, float cs, float blurBoost) {
  vec3 blurred = cssSaturate(blurLrcBackdrop(px, blurBoost), 1.60);
  vec3 glass = mix(blurred, vec3(12.0, 16.0, 26.0) / 255.0, 0.48);

  vec2 boxSize = max(rect.zw * 2.0, vec2(1.0));
  vec2 localUv = (pxCard - (rect.xy - rect.zw)) / boxSize;
  vec2 cssUv = vec2(localUv.x, 1.0 - localUv.y);
  /* CSS linear-gradient(160deg, rgba(255,255,255,.12), rgba(255,255,255,.03) 55%, rgba(255,255,255,.05)) */
  vec2 dir = vec2(0.34202014, 0.93969262);
  float halfProj = 0.5 * (abs(dir.x) * boxSize.x + abs(dir.y) * boxSize.y);
  float gt = clamp((dot((cssUv - 0.5) * boxSize, dir) + halfProj) / max(2.0 * halfProj, 1.0), 0.0, 1.0);
  float gradAlpha = gt < 0.55 ? mix(0.12, 0.03, gt / 0.55) : mix(0.03, 0.05, (gt - 0.55) / 0.45);
  glass = mix(glass, vec3(1.0), gradAlpha);

  /* border: 1px solid rgba(255,255,255,.20) */
  float borderMask = 1.0 - smoothstep(0.55 * cs, 1.25 * cs, -d);
  glass = mix(glass, vec3(1.0), borderMask * 0.20);

  /* inset 0 1px 0 rgba(255,255,255,.34), inset 0 -1px 0 rgba(255,255,255,.08) */
  vec2 g = boxGrad(pxCard - rect.xy, rect.zw, rad);
  float insetBand = exp(-abs(d + 1.15 * cs) / max(0.65 * cs, 0.45));
  glass = mix(glass, vec3(1.0), insetBand * max(g.y, 0.0) * 0.34);
  glass = mix(glass, vec3(1.0), insetBand * max(-g.y, 0.0) * 0.08);
  return glass;
}

vec3 drawLrcIslands(vec3 baseCol, vec2 px, vec2 scenePx) {
  float cs = max(uCssScale, 0.5);
  float alpha = clamp(uCardAlpha, 0.0, 1.0);
  if (alpha <= 0.001) return baseCol;
  float blurBoost = clamp(uCardBlur, 0.0, 10.0);
  float aa = max(0.9 / max(uStageScale, 0.1), 0.6);
  vec3 col = baseCol;

  /* Outer drop shadows matching box-shadow: 0 26px 70px rgba(0,0,0,.50) */
  float dArtSh = sdRoundedBox((scenePx - uLrcArtRect.xy) - vec2(0.0, -26.0 * cs), uLrcArtRect.zw, uLrcArtRad);
  float dMetaSh = sdRoundedBox((scenePx - uLrcMetaRect.xy) - vec2(0.0, -26.0 * cs), uLrcMetaRect.zw, uLrcMetaRad);
  float shadowSigma = max(35.0 * cs, 1.0);
  float artShadowDistance = max(dArtSh, 0.0);
  float metaShadowDistance = max(dMetaSh, 0.0);
  float shArt = exp(-(artShadowDistance * artShadowDistance) / (2.0 * shadowSigma * shadowSigma)) * 0.25;
  float shMeta = exp(-(metaShadowDistance * metaShadowDistance) / (2.0 * shadowSigma * shadowSigma)) * 0.25;
  col *= (1.0 - shArt * alpha);
  col *= (1.0 - shMeta * alpha);

  /* Island 1: Album art glass island + crisp album cover frame */
  float dArt = sdRoundedBox(scenePx - uLrcArtRect.xy, uLrcArtRect.zw, uLrcArtRad);
  float artMask = 1.0 - smoothstep(-aa, aa, dArt);
  if (artMask > 0.001) {
    vec3 islandCol = shadeLrcGlassIsland(px, scenePx, uLrcArtRect, uLrcArtRad, dArt, cs, blurBoost);
    float dInner = sdRoundedBox(scenePx - uLrcInnerArtRect.xy, uLrcInnerArtRect.zw, uLrcInnerArtRad);
    float innerMask = 1.0 - smoothstep(-aa, aa, dInner);
    if (innerMask > 0.001) {
      vec3 coverBg = mix(islandCol, vec3(10.0, 14.0, 22.0) / 255.0, 0.45);
      float lod = blurBoost * 0.35;
      float artZoom = max(uLrcZoom, 1.0);
      vec4 coverSample = sampleLrcArt(scenePx, artZoom, lod);
      islandCol = mix(islandCol, mix(coverBg, coverSample.rgb, coverSample.a), innerMask);
    }
    col = mix(col, islandCol, artMask * alpha);
  }

  /* Island 2: Track metadata glass island */
  float dMeta = sdRoundedBox(scenePx - uLrcMetaRect.xy, uLrcMetaRect.zw, uLrcMetaRad);
  float metaMask = 1.0 - smoothstep(-aa, aa, dMeta);
  if (metaMask > 0.001) {
    vec3 metaCol = shadeLrcGlassIsland(px, scenePx, uLrcMetaRect, uLrcMetaRad, dMeta, cs, blurBoost);
    col = mix(col, metaCol, metaMask * alpha);
  }

  return col;
}

void main() {
  vec2 px = gl_FragCoord.xy;
  if (uBackdropPass > 0.5) {
    vec3 backdrop = ambientField(px, 0.0, mix(0.56, 0.50, uLrcMode));
    outColor = vec4(backdrop, 1.0);
    return;
  }
  vec3 col = ambientField(px, 0.0, mix(0.56, 0.50, uLrcMode));
  vec3 stageCardColor = vec3(0.0);
  float stageCardCoverage = 0.0;
  float stageShadowAmount = 0.0;
  float stageAlpha = 0.0;

  float stageSc = max(uStageScale, 0.01);
  vec2 scenePx = uStageCenter + (px - (uStageCenter + vec2(0.0, uStageOffsetY))) / stageSc;
  float cardAlpha = clamp(uCardAlpha, 0.0, 1.0);
  float aa = max(0.9 / stageSc, 0.6);

  if (uLrcMode < 0.5 && cardAlpha > 0.001) {
    float s = max(uScale, 0.4);
    float blurLod = clamp(uCardBlur, 0.0, 10.0) * 0.30;
    vec3 viewDir = vec3(0.0, 0.0, 1.0);
    float autoT = uTime * 0.34;
    vec2 autoPtr = vec2(sin(autoT) * 0.86, cos(autoT * 0.67) * 0.52);
    vec2 ptrN = mix(autoPtr, clamp((uPointer - uCardRect.xy) / max(uCardRect.zw, vec2(1.0)), vec2(-1.4), vec2(1.4)), uPointerActive);
    float glintStr = mix(0.78, 1.0, uPointerActive);
    vec3 keyDir = normalize(vec3(-0.36 + ptrN.x * 0.42, 0.68 + ptrN.y * 0.28, 0.72));
    vec3 rimDir = normalize(vec3( 0.52 - ptrN.x * 0.22, -0.50 - ptrN.y * 0.16, 0.60));

    vec2 cRel = scenePx - uCardRect.xy;
    float dCard = sdRoundedBox(cRel, uCardRect.zw, uCardRad);
    float dShadow = sdRoundedBox(cRel - vec2(0.0, -24.0 * s), uCardRect.zw, uCardRad);
    float shadowAmt = max(exp(-max(dShadow, 0.0) / max(60.0 * s, 1.0)) * 0.62, exp(-max(dCard + 2.0 * s, 0.0) / max(16.0 * s, 1.0)) * 0.36);
    col *= (1.0 - shadowAmt * cardAlpha);
    col += uAccent * exp(-max(dCard, 0.0) / max(46.0 * s, 1.0)) * (0.04 + uBass * 0.14) * uPlaying * cardAlpha;

    float cardMask = 1.0 - smoothstep(-aa, aa, dCard);
    stageCardCoverage = cardMask;
    stageShadowAmount = shadowAmt;
    stageAlpha = max(shadowAmt, cardMask) * cardAlpha;
    if (cardMask > 0.001) {
      vec2 gCard = boxGrad(cRel, uCardRect.zw, uCardRad);
      float cBezel = clamp(min(uCardRect.z, uCardRect.w) * 0.105, 14.0 * s, 36.0 * s);
      float cEdgeU = clamp(-dCard / max(cBezel, 1.0), 0.0, 1.0);
      vec3 nCard = squircleNormal(gCard, dCard, cBezel, 1.68);

      float rAge = uRipple.z;
      float rActive = 0.0;
      if (uRipple.w > 0.001 && rAge > 0.0 && rAge < 2.2) {
        vec2 rd = scenePx - uRipple.xy;
        float rDist = length(rd);
        float front = rAge * 360.0 * s;
        float rf = (rDist - front) / max(44.0 * s, 1.0);
        float ring = exp(-(rf * rf)) * exp(-rAge * 2.2) * uRipple.w;
        vec2 rDir = rDist > 1.0 ? rd / rDist : vec2(0.0, 1.0);
        nCard = normalize(nCard + vec3(rDir * sin((rDist - front) * 0.09 / max(s, 0.5)) * ring * 0.30, 0.0));
        rActive = ring;
      }

      float bevelSharp = (1.0 - cEdgeU) * (1.0 - cEdgeU);
      float bgLodShift = mix(0.28, -1.35, bevelSharp) + blurLod;
      float bgBright = mix(0.72, 0.94, bevelSharp);
      vec3 panelCol;
      if (cEdgeU < 0.98 || rActive > 0.004) {
        float bend = mix(34.0 * s, 0.0, cEdgeU * cEdgeU) + rActive * 19.0 * s;
        vec2 rr = refract(-viewDir, nCard, 1.0 / 1.46).xy * bend;
        vec2 rg = refract(-viewDir, nCard, 1.0 / 1.50).xy * bend;
        vec2 rb = refract(-viewDir, nCard, 1.0 / 1.55).xy * bend;
        vec3 gCol = ambientField(px + rg, bgLodShift, bgBright);
        float rCh = fastBgSample(px + rr, bgLodShift, bgBright).r;
        float bCh = fastBgSample(px + rb, bgLodShift, bgBright).b;
        panelCol = vec3(rCh, gCol.g, bCh);
      } else {
        panelCol = ambientField(px, bgLodShift, bgBright);
      }

      panelCol = smokedColor(panelCol);
      vec2 pNorm = cRel / max(uCardRect.zw, vec2(1.0));
      panelCol += vec3(0.96, 0.98, 1.0) * (exp(-((1.0 - pNorm.y) * (1.0 - pNorm.y)) * 14.0) * 0.056);
      vec2 glintCenter = mix(uCardRect.xy + autoPtr * uCardRect.zw, uPointer, uPointerActive);
      vec2 pd = (scenePx - glintCenter) / max(uCardRect.w * 0.92, 1.0);
      panelCol += mix(vec3(0.95, 0.97, 1.0), uAccent, 0.18) * (exp(-dot(pd, pd) * 2.8) * 0.068 * glintStr);
      float frC = fresnelSchlick(clamp(dot(nCard, viewDir), 0.0, 1.0), 0.04);
      float spC = specSharp(nCard, keyDir, viewDir, 2.0) * 0.50 + specSharp(nCard, rimDir, viewDir, 1.0) * 0.18;
      panelCol += vec3(0.95, 0.98, 1.0) * (frC * 0.32 + spC) * (1.0 - cEdgeU * 0.78);
      float cardRim = exp(-abs(dCard + 0.75 * s) / max(0.92 * s, 0.7));
      float rimLight = 0.36 + 0.64 * clamp(gCard.y * 0.58 - gCard.x * 0.22 + 0.52, 0.0, 1.0);
      panelCol += mix(vec3(0.96, 0.98, 1.0), uAccent, uBass * 0.16 * uPlaying) * cardRim * (0.68 * rimLight);

      /* Volume Pill Liquid Glass */
      vec2 vRel = scenePx - uVolRect.xy;
      float vRad = uVolRect.w;
      float dVol = sdRoundedBox(vRel, uVolRect.zw, vRad);
      panelCol *= (1.0 - exp(-max(sdRoundedBox(vRel - vec2(0.0, -7.0 * s), uVolRect.zw, vRad), 0.0) / max(16.0 * s, 1.0)) * 0.34 * smoothstep(-1.0, 1.0, dVol));
      float vMask = 1.0 - smoothstep(-aa, aa, dVol);
      if (vMask > 0.001) {
        vec2 gV = boxGrad(vRel, uVolRect.zw, vRad);
        float vBezel = max(vRad * 0.85, 6.0);
        float vU = clamp(-dVol / vBezel, 0.0, 1.0);
        vec3 nV = squircleNormal(gV, dVol, vBezel, 1.48);
        vec3 vBg;
        if (vU < 0.95) {
          float vb = mix(20.0 * s, 0.0, vU * vU);
          vec3 vg = smokedColor(ambientField(px + refract(-viewDir, nV, 1.0 / 1.50).xy * vb, -0.55 + blurLod, 0.92));
          float vr = smokedColor(fastBgSample(px + refract(-viewDir, nV, 1.0 / 1.46).xy * vb, -0.55 + blurLod, 0.92)).r;
          float vbl = smokedColor(fastBgSample(px + refract(-viewDir, nV, 1.0 / 1.55).xy * vb, -0.55 + blurLod, 0.92)).b;
          vBg = vec3(vr, vg.g, vbl);
        } else {
          vBg = smokedColor(fastBgSample(px, -0.25 + blurLod, 0.86));
        }
        vec3 vCol = mix(vBg * 1.12, vec3(0.05, 0.06, 0.08), 0.24) + vec3(0.96, 0.98, 1.0) * 0.044;
        float vFr = fresnelSchlick(clamp(dot(nV, viewDir), 0.0, 1.0), 0.055);
        float vSp = specSharp(nV, keyDir, viewDir, 2.0) * 0.44;
        float vRim = exp(-abs(dVol + 0.7 * s) / max(0.9 * s, 0.65));
        float vRimDir = 0.36 + 0.64 * clamp(gV.y * 0.56 - gV.x * 0.18 + 0.50, 0.0, 1.0);
        vCol += vec3(0.96, 0.98, 1.0) * (vFr * 0.28 * (1.0 - vU * 0.7) + vSp * 0.38 + vRim * 0.52 * vRimDir);
        panelCol = mix(panelCol, vCol, vMask);
      }

      /* Album Cover Crystal Tile */
      vec2 aRel = scenePx - uArtRect.xy;
      float dArt = sdRoundedBox(aRel, uArtRect.zw, uArtRad);
      float shDir = mix(smoothstep(4.0 * s, -2.0 * s, aRel.x), smoothstep(4.0 * s, -2.0 * s, aRel.y), uVertical);
      panelCol *= (1.0 - exp(-max(dArt, 0.0) / max(24.0 * s, 1.0)) * 0.38 * shDir * smoothstep(-1.0, 1.0, dArt));
      panelCol += uAccent * exp(-max(dArt, 0.0) / max(32.0 * s, 1.0)) * smoothstep(-1.0, 1.0, dArt) * (0.04 + uBass * 0.20) * uPlaying;

      float artMask = 1.0 - smoothstep(-aa, aa, dArt);
      if (artMask > 0.001) {
        vec2 gArt = boxGrad(aRel, uArtRect.zw, uArtRad);
        float aBezel = clamp(min(uArtRect.z, uArtRect.w) * 0.088, 10.0 * s, 26.0 * s);
        float aEdgeU = clamp(-dArt / max(aBezel, 1.0), 0.0, 1.0);
        vec3 nArt = squircleNormal(gArt, dArt, aBezel, 1.45);
        float aZoom = 1.012 + uPlaying * 0.028 + uBass * 0.026;
        float aLod = mix(0.0, 0.65, (1.0 - aEdgeU) * (1.0 - aEdgeU)) + blurLod;
        vec3 artCol = aEdgeU < 0.98
          ? vec3(
              sampleArt(scenePx + refract(-viewDir, nArt, 1.0 / 1.46).xy * mix(18.0 * s, 0.0, aEdgeU * aEdgeU), aZoom, aLod).r,
              sampleArt(scenePx + refract(-viewDir, nArt, 1.0 / 1.50).xy * mix(18.0 * s, 0.0, aEdgeU * aEdgeU), aZoom, aLod).g,
              sampleArt(scenePx + refract(-viewDir, nArt, 1.0 / 1.54).xy * mix(18.0 * s, 0.0, aEdgeU * aEdgeU), aZoom, aLod).b
            )
          : sampleArt(scenePx, aZoom, blurLod);
        vec2 aUv = (scenePx - (uArtRect.xy - uArtRect.zw)) / max(uArtRect.zw * 2.0, vec2(1.0));
        float ag = (1.0 - aUv.x) * 1.35 + (1.0 - aUv.y) * 1.25;
        artCol += vec3(0.96, 0.98, 1.0) * (exp(-(ag * ag) * 6.5) * 0.10);
        artCol *= mix(0.84, 1.0, smoothstep(0.0, 0.26, aUv.y));
        float aFr = fresnelSchlick(clamp(dot(nArt, viewDir), 0.0, 1.0), 0.04);
        float aRim = exp(-abs(dArt + 0.7 * s) / max(0.92 * s, 0.7));
        float aRimLight = 0.50 + 0.50 * clamp(gArt.y * 0.45 - gArt.x * 0.35 + 0.46, 0.0, 1.0);
        artCol += mix(vec3(0.96, 0.99, 1.0), uAccent, uBass * 0.22 * uPlaying) * (aFr * 0.22 * (1.0 - aEdgeU * 0.8) + aRim * 0.74 * aRimLight);
        panelCol = mix(panelCol, artCol, artMask);
      }
      stageCardColor = panelCol;
      col = mix(col, panelCol, cardMask * cardAlpha);
    }
  } else if (uLrcMode >= 0.5) {
    stageCardColor = drawLrcIslands(vec3(0.0), px, scenePx);
    col = drawLrcIslands(col, px, scenePx);
    float lrcCs = max(uCssScale, 0.5);
    float artDistance = sdRoundedBox(scenePx - uLrcArtRect.xy, uLrcArtRect.zw, uLrcArtRad);
    float metaDistance = sdRoundedBox(scenePx - uLrcMetaRect.xy, uLrcMetaRect.zw, uLrcMetaRad);
    float artMask = 1.0 - smoothstep(-aa, aa, artDistance);
    float metaMask = 1.0 - smoothstep(-aa, aa, metaDistance);
    float artShadowDistance = max(sdRoundedBox(
      (scenePx - uLrcArtRect.xy) - vec2(0.0, -26.0 * lrcCs),
      uLrcArtRect.zw, uLrcArtRad
    ), 0.0);
    float metaShadowDistance = max(sdRoundedBox(
      (scenePx - uLrcMetaRect.xy) - vec2(0.0, -26.0 * lrcCs),
      uLrcMetaRect.zw, uLrcMetaRad
    ), 0.0);
    float shadowSigma = max(35.0 * lrcCs, 1.0);
    float islandShadow = max(
      exp(-(artShadowDistance * artShadowDistance) / (2.0 * shadowSigma * shadowSigma)) * 0.25,
      exp(-(metaShadowDistance * metaShadowDistance) / (2.0 * shadowSigma * shadowSigma)) * 0.25
    );
    float islandCoverage = max(artMask, metaMask);
    stageCardCoverage = max(stageCardCoverage, islandCoverage);
    stageShadowAmount = islandShadow;
    stageAlpha = max(islandCoverage, islandShadow) * cardAlpha;
    if (uUseBackdropBlur > 0.5) {
      float eqDistance = sdRoundedBox(px - uLrcEqRect.xy, uLrcEqRect.zw, uLrcEqRadius);
      float eqMask = 1.0 - smoothstep(-aa, aa, eqDistance);
      vec3 eqBackdrop = texture(uBackdropBlur12Tex, px / max(uRes, vec2(1.0))).rgb;
      col = mix(col, eqBackdrop, eqMask * cardAlpha);
      stageCardColor = mix(stageCardColor, eqBackdrop, eqMask);
      stageCardCoverage = max(stageCardCoverage, eqMask);
      stageAlpha = max(stageAlpha, eqMask * cardAlpha);
    }
  }

  float n1 = hash12(px + fract(uTime) * 17.0);
  float n2 = hash12(px * 1.37 + fract(uTime) * 31.0);
  if (uStageOnlyPass > 0.5) {
    float cardCoverage = clamp(stageCardCoverage, 0.0, 1.0);
    float insideAlpha = cardCoverage * cardAlpha;
    float shadowAlpha = clamp(stageShadowAmount, 0.0, 1.0) * cardAlpha * (1.0 - cardCoverage);
    float alpha = insideAlpha + shadowAlpha * (1.0 - insideAlpha);
    outColor = vec4(clamp(stageCardColor, 0.0, 1.0) * insideAlpha, alpha);
  } else {
    col += (n1 - n2) * (2.2 / 255.0);
    outColor = vec4(clamp(col, 0.0, 1.0), 1.0);
  }
}