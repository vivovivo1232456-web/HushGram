/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 *
 * The shaders and the numbers that feed them come from COUI-Kit by ItosEO
 * (https://github.com/ItosEO/COUI-Kit, commit a57f766):
 * effect/CouiFloatingShader.kt, effect/CouiFloatingGeometry.kt, effect/CouiCausticShader.kt,
 * effect/CouiFloatingSurfaces.kt and navigation/CouiNavigationBarDefaults.kt.
 * Changes: rewritten from Kotlin to Java, reduced to a single capsule, shader comments
 * removed, and the halo drawn without reading the colour under it.
 */
package app.hushgram.extension.instagram.misc;

import android.graphics.BlendMode;
import android.graphics.BlendModeColorFilter;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RenderEffect;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.os.Build;

import androidx.annotation.RequiresApi;

/**
 * The frosted glass of the ColorOS 17 floating bar: blur, two blend layers, edge light, inner glow and halo. Its
 * shader is an ES 3 one, so it needs Android 14.
 */
@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
final class CouiGlass {
    private static final String SHADER = "#version 300\n"
            + "float lum(float3 color) {\n"
            + "return dot(color, float3(0.3, 0.59, 0.11));\n"
            + "}\n"
            + "float3 luminosity(float3 source, float3 destination) {\n"
            + "float destinationLum = lum(destination);\n"
            + "float sourceLum = lum(source);\n"
            + "float3 color = destination + (sourceLum - destinationLum);\n"
            + "float minColor = min(min(color.x, color.y), color.z);\n"
            + "float maxColor = max(max(color.x, color.y), color.z);\n"
            + "if (minColor < 0.0) {\n"
            + "return sourceLum + ((color - sourceLum) * sourceLum) / (sourceLum - minColor);\n"
            + "} else if (maxColor > 1.0) {\n"
            + "return sourceLum + ((color - sourceLum) * (1.0 - sourceLum)) / (maxColor - sourceLum);\n"
            + "}\n"
            + "return color;\n"
            + "}\n"
            + "half3 applyCouiThemeTint(half3 rgb, half4 tint) {\n"
            + "float3 clamped = clamp(float3(rgb), 0.0, 1.0);\n"
            + "return half3(mix(clamped, luminosity(clamped, float3(tint.rgb)), float(tint.a)));\n"
            + "}\n"
            + "float overlay(float source, float destination) {\n"
            + "return destination < 0.5\n"
            + "? 2.0 * source * destination\n"
            + ": 1.0 - 2.0 * (1.0 - source) * (1.0 - destination);\n"
            + "}\n"
            + "float3 overlay(float3 source, float3 destination) {\n"
            + "return float3(\n"
            + "overlay(source.x, destination.x),\n"
            + "overlay(source.y, destination.y),\n"
            + "overlay(source.z, destination.z)\n"
            + ");\n"
            + "}\n"
            + "half materialOverlay(half source, half destination) {\n"
            + "return destination < 0.5\n"
            + "? 2.0 * source * destination\n"
            + ": 1.0 - 2.0 * (1.0 - source) * (1.0 - destination);\n"
            + "}\n"
            + "half3 materialOverlay(half3 source, half3 destination) {\n"
            + "return half3(\n"
            + "materialOverlay(source.r, destination.r),\n"
            + "materialOverlay(source.g, destination.g),\n"
            + "materialOverlay(source.b, destination.b)\n"
            + ");\n"
            + "}\n"
            + "half4 couiMaterial(half4 inColor, float4 mixColor, float4 blendColor) {\n"
            + "half4 tint = half4(mixColor);\n"
            + "half4 blend = half4(blendColor);\n"
            + "half3 luminosityColor = luminosity(tint.rgb, inColor.rgb);\n"
            + "inColor.rgb = mix(inColor.rgb, luminosityColor, tint.a);\n"
            + "inColor.rgb = mix(inColor.rgb, materialOverlay(blend.rgb, inColor.rgb), blend.a);\n"
            + "return inColor;\n"
            + "}\n"
            + "uniform shader u_originShader;\n"
            + "uniform float2 u_size;\n"
            + "uniform float u_alpha;\n"
            + "uniform float uUseMenuLightEdge;\n"
            + "uniform float u_commonArray[12];\n"
            + "layout(color) uniform half4 u_color;\n"
            + "layout(color) uniform half4 u_themeTint;\n"
            + "uniform float u_baseShapeCtxArray[12];\n"
            + "uniform float u_shadowArray[28];\n"
            + "uniform float u_shadowShapeCtxArray[24];\n"
            + "uniform float u_edgeArray[28];\n"
            + "struct CommonDataRect{\n"
            + "vec2 halfResolution;\n"
            + "vec2 pos;\n"
            + "vec2 halfSize;\n"
            + "vec2 invScale;\n"
            + "float coner;\n"
            + "float weight;\n"
            + "}\n"
            + ";\n"
            + "struct ShapeResult {\n"
            + "float sdf;\n"
            + "float mixC;\n"
            + "}\n"
            + ";\n"
            + "struct RectCorner {\n"
            + "float2 center;\n"
            + "float2 halfSize;\n"
            + "float coner;\n"
            + "float weight;\n"
            + "}\n"
            + ";\n"
            + "const float EPS = 1e-6;\n"
            + "const float PI = 3.1415926;\n"
            + "const float ANTIALIASING = 2.0;\n"
            + "const float BLEND_EDGE_FADE_RANGE_X = 0.0;\n"
            + "const float BLEND_EDGE_FADE_RANGE_Y = 5.0;\n"
            + "const float BLEND_SHAPE_CHANGE = 5.0;\n"
            + "const float BLEND_EDGE_FADE = 50.0;\n"
            + "const float BLEND_STRENGTH_SMOOTH = 26.0;\n"
            + "const float BLEND_STRENGTH = 25.0;\n"
            + "const float BLEND_COLOR_SPEED_PIXEL = 20.0;\n"
            + "const float BLEND_COLOR_RANGE = 50.0;\n"
            + "const float BLEND_COLOR_FADE = 0.883;\n"
            + "const float BLEND_PROCESS_CONTROL = 0.3;\n"
            + "const float BLEND_ARC_END = 0.85;\n"
            + "const float BLEND_ARC_START = 1.0;\n"
            + "const float BLEND_ARC_RANGE = 12.5;\n"
            + "float RBox(float2 p,float2 b,float r){\n"
            + "float2 q=abs(p)-b+r;\n"
            + "return min(max(q.x,q.y),0.)+length(max(q,0.))-r;\n"
            + "}\n"
            + "struct ShapeCtx{\n"
            + "float2 halfSize;\n"
            + "float weight;\n"
            + "float r;\n"
            + "bool isVert;\n"
            + "float2 hs;\n"
            + "float a;\n"
            + "float kMaxEff;\n"
            + "float xBandEff;\n"
            + "float yBandEff;\n"
            + "float transitionPixels;\n"
            + "}\n"
            + ";\n"
            + "const float DEFAULT_TRANSITION_PIXELS = 4.0;\n"
            + "const float kAbs = 1.0;\n"
            + "const float rRef = 80.0;\n"
            + "const float kMax = 26.6;\n"
            + "const float junctionXBand = 70.0;\n"
            + "const float junctionYBand = 60.0;\n"
            + "const float junctionPower = 1.0;\n"
            + "float smoothAbs(float x, float k) {\n"
            + "return sqrt(x * x + k * k);\n"
            + "}\n"
            + "float smoothMaxSqrt(float a, float b, float k) {\n"
            + "float d = a - b;\n"
            + "return 0.5 * (a + b + sqrt(d * d + k * k));\n"
            + "}\n"
            + "ShapeCtx shapeCtxFromValues(float2 halfSize, float weight, float r, float isVert,float2 hs, float a, float kMaxEff,float xBandEff, float yBandEff, float transitionPixels) {\n"
            + "ShapeCtx ctx;\n"
            + "ctx.halfSize = halfSize;\n"
            + "ctx.weight = weight;\n"
            + "ctx.r = r;\n"
            + "ctx.isVert = isVert > 0.5;\n"
            + "ctx.hs = hs;\n"
            + "ctx.a = a;\n"
            + "ctx.kMaxEff = kMaxEff;\n"
            + "ctx.xBandEff = xBandEff;\n"
            + "ctx.yBandEff = yBandEff;\n"
            + "ctx.transitionPixels = transitionPixels;\n"
            + "return ctx;\n"
            + "}\n"
            + "ShapeCtx shapeCtxFromArray(float data[12]) {\n"
            + "return shapeCtxFromValues(float2(data[0], data[1]), data[2], data[3], data[4],float2(data[5], data[6]), data[7], data[8],data[9], data[10], data[11]);\n"
            + "}\n"
            + "ShapeCtx shadowShapeCtxFromArray(float data[24], int offset) {\n"
            + "if (offset == 0) {\n"
            + "return shapeCtxFromValues(float2(data[0], data[1]), data[2], data[3], data[4], float2(data[5], data[6]), data[7], data[8], data[9], data[10], data[11]);\n"
            + "}\n"
            + "return shapeCtxFromValues(float2(data[12], data[13]), data[14], data[15], data[16], float2(data[17], data[18]), data[19], data[20], data[21], data[22], data[23]);\n"
            + "}\n"
            + "float sdCapsule(float2 pLocal, ShapeCtx ctx, inout float zoneCap) {\n"
            + "float2 pl = ctx.isVert ? pLocal.yx : pLocal;\n"
            + "float2 q = float2(smoothAbs(pl.x, kAbs), smoothAbs(pl.y, kAbs));\n"
            + "float r = ctx.hs.y;\n"
            + "zoneCap = abs(pl.x) - ctx.a;\n"
            + "float s = q.x - ctx.a;\n"
            + "float xHard = max(s, 0.0);\n"
            + "float xSoft = (ctx.kMaxEff > 0.0) ? smoothMaxSqrt(s, 0.0, ctx.kMaxEff) : xHard;\n"
            + "float wx = 1.0 - smoothstep(0.0, max(ctx.xBandEff, 1e-3), abs(s));\n"
            + "float wy = smoothstep(r - max(ctx.yBandEff, 1e-3), r, q.y);\n"
            + "float w = clamp(wx * wy, 0.0, 1.0);\n"
            + "float x = mix(xHard, xSoft, w);\n"
            + "return length(float2(x, q.y)) - r;\n"
            + "}\n"
            + "float powFast(float x, float n) {\n"
            + "x = max(x, 1e-8);\n"
            + "return exp2(log2(x) * n);\n"
            + "}\n"
            + "float lpNorm(float2 v, float n) {\n"
            + "v = abs(v);\n"
            + "if (n < 2.0 + EPS) {\n"
            + "return length(v);\n"
            + "}\n"
            + "float m = max(v.x, v.y);\n"
            + "if (m < 1e-8) return 0.0;\n"
            + "float2 u = v / m;\n"
            + "float s = powFast(u.x, n) + powFast(u.y, n);\n"
            + "return m * exp2(log2(max(s, EPS)) / n);\n"
            + "}\n"
            + "float sdRoundRect(float2 p, float2 halfSize, float r, float n, inout float2 q) {\n"
            + "q = abs(p) - halfSize + float2(r);\n"
            + "float dCorner = lpNorm(max(q, 0.0), n);\n"
            + "if (q.x > 0.0 && q.y > 0.0) return dCorner - r;\n"
            + "else return max(q.x, q.y) - r;\n"
            + "}\n"
            + "float smoothSdfD(float2 p, ShapeCtx ctx, inout float aaFactor){\n"
            + "float rectSdf = 0.0;\n"
            + "float cornerZone = 0.0;\n"
            + "float2 qRect = float2(0.0, 0.0);\n"
            + "float transitionPixels = DEFAULT_TRANSITION_PIXELS;\n"
            + "if (ctx.weight  < 2.0) {\n"
            + "transitionPixels = ctx.transitionPixels;\n"
            + "float zoneCap = 0.0;\n"
            + "if(ctx.weight  > 1.005){\n"
            + "float t = smoothstep(2.0, 1.0, ctx.weight);\n"
            + "float dG2 = sdRoundRect( p, ctx.halfSize, ctx.r, 2.0, qRect);\n"
            + "float zoneG2 = min(qRect.x, qRect.y);\n"
            + "float dCapsule = sdCapsule( p, ctx, zoneCap);\n"
            + "rectSdf = mix(dG2, dCapsule, t);\n"
            + "cornerZone = mix(zoneG2, zoneCap, t);\n"
            + "}\n"
            + "else {\n"
            + "rectSdf = sdCapsule( p, ctx, zoneCap);\n"
            + "cornerZone = zoneCap;\n"
            + "}\n"
            + "}\n"
            + "else {\n"
            + "rectSdf = sdRoundRect( p, ctx.halfSize, ctx.r, ctx.weight, qRect);\n"
            + "cornerZone = min(qRect.x, qRect.y);\n"
            + "}\n"
            + "aaFactor = smoothstep(-transitionPixels - 2.0, -transitionPixels * 0.2, cornerZone);\n"
            + "return rectSdf;\n"
            + "}\n"
            + "float colorDodge(float s, float d) {\n"
            + "return d / (1.0 - s + 0.00000001);\n"
            + "}\n"
            + "float3 colorDodge(float3 s, float3 d) {\n"
            + "return float3(colorDodge(s.x, d.x), colorDodge(s.y, d.y), colorDodge(s.z, d.z));\n"
            + "}\n"
            + "half4 lightEdgeReferenceColor(half4 color) {\n"
            + "color = couiMaterial(color,\n"
            + "float4(0.0, 0.0, 0.0, 146.0 / 255.0),\n"
            + "float4(float3(153.0 / 255.0), 102.0 / 255.0));\n"
            + "color.rgb = mix(color.rgb, luminosity(float3(64.0 / 255.0), color.rgb), 25.0 / 255.0);\n"
            + "color.rgb = mix(color.rgb, colorDodge(float3(115.0 / 255.0), color.rgb), 77.0 / 255.0);\n"
            + "return color;\n"
            + "}\n"
            + "half4 couiEdgeColor(half4 rawColor, float3 lineColor, bool limitHighlights) {\n"
            + "float gray = clamp(dot(float3(0.2126, 0.7152, 0.0722), rawColor.rgb)*1.2,0.0,1.0);\n"
            + "float edgeImprove = (1.0 - gray);\n"
            + "edgeImprove *= edgeImprove;\n"
            + "edgeImprove *= edgeImprove;\n"
            + "edgeImprove *= 0.1;\n"
            + "half4 color = clamp(rawColor + half4(float3(edgeImprove), 0.0), 0.0, 1.0);\n"
            + "color.rgb = mix(2.0 * color.rgb * lineColor, 1.0 - 2.0 * (1.0 - color.rgb) * (1.0 - lineColor), step(lineColor, float3(0.5)));\n"
            + "if (limitHighlights) {\n"
            + "float peak = max(max(color.r, color.g), color.b);\n"
            + "color.rgb /= max(1.0, peak);\n"
            + "}\n"
            + "return color;\n"
            + "}\n"
            + "float random(float2 st){\n"
            + "return fract(sin(dot(st.yx,float2(79.1214,78.233)))*43760.5453);\n"
            + "}\n"
            + "float softLight(float A,float B){\n"
            + "float l=B-(1.-2.*A)*B*(1.-B);\n"
            + "float h=B+(2.*A-1.)*(sqrt(B)-B);\n"
            + "return mix(l,h,step(.5,A));\n"
            + "}\n"
            + "float getShadowAlpha(float fadeLine, float fadeSdf, float d, float para1, float para2){\n"
            + "float alpha = smoothstep(fadeLine,0.0,fadeSdf)*smoothstep(fadeLine, 0.0, d);\n"
            + "if(para2>EPS){\n"
            + "alpha = pow(alpha, para1)*para2+(1.0-para2)*alpha;\n"
            + "}\n"
            + "return alpha;\n"
            + "}\n"
            + "half4 blendShadowColor(float2 coords, CommonDataRect rectData, half4 color, float d, bool useMenuLightEdge){\n"
            + "float3 uFadeAlpha = float3(u_shadowArray[3], u_shadowArray[4], u_shadowArray[5]);\n"
            + "float fadeAlpha = 0.0;\n"
            + "vec3 fadeAlphaVec3 = uFadeAlpha;\n"
            + "float gray = clamp((dot(vec3(0.2126, 0.7152, 0.0722), color.rgb) - 0.6) * 1.6, 0.0, 1.0);\n"
            + "fadeAlphaVec3 =  fadeAlphaVec3*(1.0 - gray)*(1.0-gray);\n"
            + "if(all(lessThanEqual(fadeAlphaVec3, vec3(EPS)))){\n"
            + "return color;\n"
            + "}\n"
            + "if(any(greaterThan(fadeAlphaVec3.xy, float2(EPS)))){\n"
            + "float uFadeIn = u_shadowArray[6];\n"
            + "float2 uFadeOffset = float2(u_shadowArray[7], u_shadowArray[8]);\n"
            + "float uFadeInPara1 =  u_shadowArray[11];\n"
            + "float uFadeInPara2 =  u_shadowArray[12];\n"
            + "float2 posNew = (rectData.pos-uFadeOffset);\n"
            + "float fadeLine = uFadeIn*-1.0;\n"
            + "float fadeSdf = fadeLine;\n"
            + "float2 halfSizeFade = float2(u_shadowArray[16], u_shadowArray[17]);\n"
            + "float fadeConerX = u_shadowArray[18];\n"
            + "if(rectData.weight<2.0 || any(greaterThan(abs(posNew), float2(u_shadowArray[24], u_shadowArray[25])))){\n"
            + "float aaFactor = 0.0;\n"
            + "fadeSdf = smoothSdfD(posNew, shadowShapeCtxFromArray(u_shadowShapeCtxArray, 0), aaFactor);\n"
            + "float alpha = getShadowAlpha(fadeLine, fadeSdf, d, uFadeInPara1, uFadeInPara2);\n"
            + "alpha = alpha*(fadeAlphaVec3.x-fadeAlphaVec3.y) + fadeAlphaVec3.y ;\n"
            + "fadeAlpha = alpha;\n"
            + "}\n"
            + "else{\n"
            + "fadeAlpha = fadeAlphaVec3.y;\n"
            + "}\n"
            + "}\n"
            + "if(fadeAlphaVec3.z>EPS){\n"
            + "float uFadeOut = u_shadowArray[13];\n"
            + "float uFadeOutPara1 =  u_shadowArray[14];\n"
            + "float uFadeOutPara2 = u_shadowArray[15];\n"
            + "float fadeConerY = u_shadowArray[20];\n"
            + "float fadeLine =  uFadeOut *-1.0;\n"
            + "float fadeSdf = fadeLine;\n"
            + "if(rectData.weight<2.0 || any(greaterThan(abs(rectData.pos), float2(u_shadowArray[26], u_shadowArray[27])))){\n"
            + "if(u_shadowArray[22] > 0.5){\n"
            + "fadeSdf = d;\n"
            + "}\n"
            + "else{\n"
            + "float aaFactor = 0.0;\n"
            + "fadeSdf = smoothSdfD(rectData.pos, shadowShapeCtxFromArray(u_shadowShapeCtxArray, 12), aaFactor);\n"
            + "}\n"
            + "float alpha = getShadowAlpha(fadeLine, fadeSdf, d, uFadeOutPara1, uFadeOutPara2);\n"
            + "alpha *= fadeAlphaVec3.z ;\n"
            + "fadeAlpha = mix(fadeAlpha, 1.0,alpha);\n"
            + "}\n"
            + "}\n"
            + "if(fadeAlpha > EPS){\n"
            + "float2 uvPos=coords.xy*0.000925;\n"
            + "float n=clamp((random(uvPos)-.5)*0.008+.5,0.,1.);\n"
            + "fadeAlpha=clamp(softLight(n,fadeAlpha),0.0,1.0);\n"
            + "}\n"
            + "float3 uFadeColor = float3(u_shadowArray[0], u_shadowArray[1], u_shadowArray[2]);\n"
            + "half4 fadeColor = half4(uFadeColor, fadeAlpha);\n"
            + "if (!useMenuLightEdge) fadeColor.rgb += color.rgb;\n"
            + "return half4(clamp(mix(color.rgb, fadeColor.rgb, fadeColor.a), 0.0,1.0),1.0);\n"
            + "}\n"
            + "float getDis(float2 pos,float2 halfsize){\n"
            + "float2 rect=abs(pos-halfsize);\n"
            + "return rect.x+rect.y;\n"
            + "}\n"
            + "half4 blendEdge(CommonDataRect rectData, half4 color, half4 rawColor, float d, bool useMenuLightEdge){\n"
            + "float2 uRectLineAlpha = float2(u_edgeArray[7], u_edgeArray[8]);\n"
            + "if(all(lessThanEqual(uRectLineAlpha, float2(EPS)))){\n"
            + "return color;\n"
            + "}\n"
            + "float2 uRectLineNear = float2(u_edgeArray[3], u_edgeArray[4]);\n"
            + "float2 uRectLineFar = float2(u_edgeArray[5], u_edgeArray[6]);\n"
            + "if(d<-u_edgeArray[27]){\n"
            + "return color;\n"
            + "}\n"
            + "float3 uRectLineColor = float3(u_edgeArray[0], u_edgeArray[1], u_edgeArray[2]);\n"
            + "float uRectLinePara1 = u_edgeArray[14];\n"
            + "float uRectLinePara2 = u_edgeArray[15];\n"
            + "float distanceAll = u_edgeArray[16];\n"
            + "float2 halfSize = rectData.halfSize;\n"
            + "float2 dirPos= normalize(rectData.pos);\n"
            + "float2 dirAbsPos = abs(dirPos);\n"
            + "float2 posN = min(float2(dirAbsPos.xy*halfSize.yx/max(float2(.001),dirAbsPos.yx)),halfSize)*sign(dirPos);\n"
            + "float2 halfSizeSymbol = float2(u_edgeArray[24], u_edgeArray[25]);\n"
            + "float flag = u_edgeArray[19]*dot(halfSizeSymbol,posN);\n"
            + "float disPoint = u_edgeArray[18];\n"
            + "float disPos = getDis(posN,halfSize);\n"
            + "float distanceNear = mix(disPoint+disPos,abs(disPoint-disPos),step(0.,flag));\n"
            + "distanceNear=min(u_edgeArray[26]-distanceNear,distanceNear);\n"
            + "float lineNearAlpha = uRectLineAlpha.x*smoothstep(u_edgeArray[20], u_edgeArray[21], distanceNear);\n"
            + "float lineFarAlpha = uRectLineAlpha.y*smoothstep(u_edgeArray[22], u_edgeArray[23], distanceAll-distanceNear);\n"
            + "float lineNearSdf=smoothstep(-uRectLineNear.y,-uRectLineNear.x,d);\n"
            + "float lineFarSdf=smoothstep(-uRectLineFar.y,-uRectLineFar.x,d);\n"
            + "if(uRectLinePara2 > EPS){\n"
            + "lineNearSdf = pow(lineNearSdf, uRectLinePara1)*uRectLinePara2+(1.0-uRectLinePara2)*lineNearSdf;\n"
            + "lineFarSdf = pow(lineFarSdf, uRectLinePara1)*uRectLinePara2+(1.0-uRectLinePara2)*lineFarSdf;\n"
            + "}\n"
            + "float rimWidth = u_edgeArray[9];\n"
            + "if (rimWidth > 0.0) {\n"
            + "lineFarSdf = mix(1.0, 0.6 * lineFarSdf, smoothstep(0.0, rimWidth, -d));\n"
            + "}\n"
            + "lineNearAlpha*=lineNearSdf;\n"
            + "lineFarAlpha*=lineFarSdf;\n"
            + "float lineAlpha = clamp(lineNearAlpha+lineFarAlpha,0.,1.);\n"
            + "if (useMenuLightEdge) rawColor = lightEdgeReferenceColor(rawColor);\n"
            + "return mix(color, couiEdgeColor(rawColor, uRectLineColor, useMenuLightEdge), lineAlpha);\n"
            + "}\n"
            + "CommonDataRect getCommonDataRect(float2 coords) {\n"
            + "CommonDataRect rectData;\n"
            + "rectData.halfResolution = vec2(u_commonArray[0], u_commonArray[1]);\n"
            + "rectData.invScale = vec2(u_commonArray[8], u_commonArray[9]);\n"
            + "rectData.pos = (coords.xy - vec2(u_commonArray[2], u_commonArray[3])) * rectData.invScale;\n"
            + "rectData.halfSize = vec2(u_commonArray[4], u_commonArray[5]);\n"
            + "rectData.coner = u_commonArray[6];\n"
            + "rectData.weight = u_commonArray[7];\n"
            + "return rectData;}\n"
            + "half4 main(float2 position) {\n"
            + "float2 coords = float2(position.x, u_commonArray[10]-position.y);\n"
            + "CommonDataRect rectData = getCommonDataRect(coords);\n"
            + "float aaFactor = 1.0;\n"
            + "float sdf = smoothSdfD(rectData.pos, shapeCtxFromArray(u_baseShapeCtxArray), aaFactor);\n"
            + "float pixelWidth = fwidth(sdf);\n"
            + "float aa = max(EPS, mix(EPS, pixelWidth, aaFactor));\n"
            + "if (u_edgeArray[9] > 0.0) {\n"
            + "float fromTop = rectData.halfSize.y - rectData.pos.y;\n"
            + "float top = 1.0 - smoothstep(0.0, max(1.0, rectData.coner), fromTop);\n"
            + "aa = mix(aa, 0.65 * pixelWidth, top);\n"
            + "}\n"
            + "float shape = smoothstep(aa, -aa, sdf);\n"
            + "if(shape < EPS){\n"
            + "return half4(0.0);\n"
            + "}\n"
            + "half4 originCol = u_originShader.eval(min(max(position, float2(2.0)), u_size));\n"
            + "half4 outputCol = clamp(vec4(originCol.rgb/max(originCol.a, EPS), 1.0), 0.0, 1.0);\n"
            + "half4 rawCol = outputCol;\n"
            + "outputCol = mix(outputCol, half4(u_color.rgb, 1.0), u_color.a);\n"
            + "bool useMenuLightEdge = uUseMenuLightEdge > 0.5;\n"
            + "outputCol = blendShadowColor(coords, rectData, outputCol, sdf, useMenuLightEdge);\n"
            + "outputCol = blendEdge(rectData, outputCol, rawCol, sdf, useMenuLightEdge);\n"
            + "outputCol = clamp(outputCol, 0.0, 1.0);\n"
            + "if(u_themeTint.a > 0.0){\n"
            + "outputCol.rgb = applyCouiThemeTint(outputCol.rgb, u_themeTint);\n"
            + "}\n"
            + "outputCol *= shape*originCol.a;\n"
            + "outputCol.rgb = clamp(outputCol.rgb, vec3(0.0), vec3(outputCol.a));\n"
            + "return outputCol * u_alpha;\n"
            + "}\n";

    private static final String HALO =
            "uniform float2 center;\n"
            + "uniform float2 inv;\n"
            + "uniform float2 ext;\n"
            + "uniform float corner;\n"
            + "uniform float lower;\n"
            + "uniform float reach;\n"
            + "uniform float strength;\n"
            + "float box(float2 p, float2 b, float r) {\n"
            + "  float2 q = abs(p) - b + r;\n"
            + "  return min(max(q.x, q.y), 0.0) + length(max(q, float2(0.0))) - r;\n"
            + "}\n"
            + "half4 main(float2 position) {\n"
            + "  float2 p = (position - center) * inv - float2(0.0, lower);\n"
            + "  float2 h = ext + float2(0.0, lower);\n"
            + "  if (abs(p.x) > h.x || abs(p.y) > h.y) {\n"
            + "    return half4(0.0);\n"
            + "  }\n"
            + "  float s = min(reach, min(ext.x, ext.y));\n"
            + "  float2 inner = max(h - s, float2(0.0));\n"
            + "  float c = min(corner, min(inner.x, inner.y));\n"
            + "  float value = 1.0 - smoothstep(0.0, s, box(p, inner, c));\n"
            + "  value *= pow(smoothstep(-inner.y - s, inner.y + s, p.y), 18.0);\n"
            + "  value = pow(value, 0.6) * 0.6 + 0.4 * value;\n"
            + "  return half4(strength * value);\n"
            + "}\n";

    private final RuntimeShader shader = new RuntimeShader(SHADER);
    private final RuntimeShader halo = new RuntimeShader(HALO);
    private final Paint haloPaint = new Paint(1);
    private final float density;
    private RenderEffect layers;      // blur and the two blend layers of one theme
    private boolean layersDark;

    CouiGlass(float density) {
        this.density = density;
    }

    /**
     * The whole effect for a patch of pw x ph pixels. ball describes the capsule in it:
     * {centre x, centre y counted from the bottom, half width, half height, corner radius,
     * corner weight, 1 / scale x, 1 / scale y}.
     */
    RenderEffect effect(float[] ball, float pw, float ph, boolean dark) {
        shader.setFloatUniform("u_size", pw, ph);
        shader.setFloatUniform("u_alpha", 1f);
        shader.setFloatUniform("uUseMenuLightEdge", 0f);
        shader.setFloatUniform("u_commonArray", new float[] {pw * 0.5f, ph * 0.5f, ball[0], ball[1], ball[2],
                ball[3], ball[4], ball[5], ball[6], ball[7], ph, 0f});
        shader.setFloatUniform("u_baseShapeCtxArray", shape(ball[2], ball[3], ball[5], ball[4]));
        float[] glow = glow(ball, dark ? 0.03f : 0.1f);
        shader.setFloatUniform("u_edgeArray", edge(ball, 2.5f * density, dark ? 0.8f : 0.25f));
        shader.setFloatUniform("u_shadowArray", glow);
        shader.setFloatUniform("u_shadowShapeCtxArray", shadowShape(ball, glow));
        shader.setColorUniform("u_color", 0);
        shader.setColorUniform("u_themeTint", 0);
        return RenderEffect.createChainEffect(
                RenderEffect.createRuntimeShaderEffect(shader, "u_originShader"), layers(dark));
    }

    private RenderEffect layers(boolean dark) {
        if (layers == null || layersDark != dark) {
            RenderEffect blur = RenderEffect.createBlurEffect(25f, 25f, Shader.TileMode.MIRROR);
            RenderEffect first = RenderEffect.createColorFilterEffect(new BlendModeColorFilter(
                    dark ? 0x80666666 : 0xb3666666, dark ? BlendMode.OVERLAY : BlendMode.COLOR_DODGE), blur);
            layers = RenderEffect.createColorFilterEffect(new BlendModeColorFilter(
                    dark ? 0xb3262626 : 0x99f5f5f5, BlendMode.LUMINOSITY), first);
            layersDark = dark;
        }
        return layers;
    }

    /** The light that gathers along the bottom of the capsule; drawn under the glass. */
    void halo(Canvas canvas, float cx, float cy, float halfW, float halfH, float sx, float sy, boolean dark) {
        float lower = (int) (4.9f * density);
        halo.setFloatUniform("center", cx, cy);
        halo.setFloatUniform("inv", 1f / sx, 1f / sy);
        halo.setFloatUniform("ext", halfW, halfH);
        halo.setFloatUniform("corner", Math.min(halfW, halfH));
        halo.setFloatUniform("lower", lower * 0.5f);
        halo.setFloatUniform("reach", (float) (int) (10.4f * density));
        // the original fades it over bright ground: full on the dark theme, 0.45 on white
        halo.setFloatUniform("strength", 66f / 255f * (dark ? 1f : 0.45f));
        haloPaint.setShader(halo);
        haloPaint.setBlendMode(BlendMode.PLUS);
        canvas.drawRect(cx - halfW * sx, cy - halfH * sy, cx + halfW * sx, cy + (halfH + lower) * sy, haloPaint);
    }

    static float[] shape(float halfX, float halfY, float weight, float radius) {
        float smaller = Math.min(halfX, halfY);
        float larger = Math.max(halfX, halfY);
        float xBand = smaller / 80f * 70f;
        return new float[] {halfX, halfY, weight, radius, halfX < halfY ? 1f : 0f, larger, smaller,
                Math.max(larger - smaller, 0f), smaller / 80f * 26.6f, xBand, smaller / 80f * 60f,
                Math.max(xBand, 4f)};
    }

    static float[] shadowShape(float[] ball, float[] glow) {
        float[] out = new float[24];
        float[] a = shape(glow[16], glow[17], ball[5], glow[18]);
        float[] b = shape(ball[2], ball[3], ball[5], glow[20]);
        for (int i = 0; i < 12; i++) {
            out[i] = a[i];
            out[i + 12] = b[i];
        }
        return out;
    }

    static float[] edge(float[] ball, float width, float alpha) {
        float halfX = ball[2];
        float halfY = ball[3];
        float round = Math.max(2f * (halfX + halfY), 1f);     // half of the perimeter
        float phase = halfX / round * 0.5f + 0.5f;           // between 0.5 and 0.75 for a capsule
        float wide = halfX * 2f / ball[6];
        float tall = halfY * 2f / ball[7];
        float[] near = fade(wide, tall, 0.2f, 0.35f);
        float[] far = fade(wide, tall, 0.15f, 0.35f);
        float start = width * 0.2f;
        return new float[] {1f, 1f, 1f, start, width, start, width * 0.5f, 0.7f * alpha, alpha, 0f, 0f, 0f,
                0f, 0f, 4f, 0.8f, round, phase, round * Math.min(phase, 1f - phase) * 2f,
                phase > 0.5f ? -1f : 1f, near[1] * round, near[0] * round, far[1] * round, far[0] * round,
                -halfY, halfX, round * 2f, width};
    }

    /** Where the edge light fades out, mapped from a 400 x 100 reference capsule. */
    private static float[] fade(float width, float height, float start, float length) {
        float perimeter = 2f * (Math.max(width, 1f) + Math.max(height, 1f));
        float referenceLength = 1000f * (start + length);
        float from;
        float span;
        if (referenceLength <= 400f) {
            float total = (Math.max(width, 1f) + referenceLength - 400f) / perimeter;
            from = start * total / (start + length);
            span = length * total / (start + length);
        } else {
            span = length * 1000f / perimeter;
            from = (Math.max(width, 1f) + referenceLength - 400f - length * 1000f) / perimeter;
        }
        return new float[] {from, from + span};
    }

    static float[] glow(float[] ball, float alpha) {
        float halfX = ball[2];
        float halfY = ball[3];
        float corner = ball[4];
        float scaleX = 1f + 400f * 0.3f / Math.max(2f * halfX / ball[6], 1f);
        float scaleY = 1f + 100f * 0.15f / Math.max(2f * halfY / ball[7], 1f);
        float fadeX = halfX * scaleX;
        float fadeY = halfY * scaleY;
        float smaller = Math.min(halfX, halfY);
        float fadeCorner = Math.min(Math.max(120f * 1.2f, corner), Math.min(fadeX, fadeY));
        float outerCorner = Math.min(Math.max(corner, 20f * 1.2f), smaller);
        return new float[] {1f, 1f, 1f, 0.5f * alpha, 0f, 0f, 120f, 0f, 20f, scaleX, scaleY, 4f, 0.9f,
                20f, 4f, 0.7f, fadeX, fadeY, fadeCorner, smaller, outerCorner, Math.min(fadeCorner, smaller),
                Math.abs(outerCorner - corner) < 0.000001f ? 1f : 0f, Math.min(outerCorner, smaller),
                fadeX - fadeCorner, fadeY - fadeCorner, halfX - outerCorner, halfY - outerCorner};
    }
}
