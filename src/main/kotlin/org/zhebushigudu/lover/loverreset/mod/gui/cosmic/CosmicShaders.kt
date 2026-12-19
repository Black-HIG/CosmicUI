package org.zhebushigudu.lover.loverreset.mod.gui.cosmic

/**
 * SkSL ports of the prototype's WebGL programs (post.js). Coordinates: Skia passes pixel centres
 * with a top-left origin. The main pass converts to the prototype's GL convention (bottom-left)
 * internally so the black hole maths (disk tilt, Doppler side, vortex direction) stays verbatim.
 *
 * Child shaders are image shaders evaluated in their own pixel space.
 */
internal object CosmicShaders {
    /**
     * Part layer values are stored scaled by this factor so additive HDR light survives even if
     * the backend clamps BlendMode.PLUS to 1; the main pass multiplies back.
     */
    const val PART_SCALE = 0.25f

    private const val NOISE = """
float hash(float2 p){ p = fract(p*float2(123.34,456.21)); p += dot(p,p+45.32); return fract(p.x*p.y); }
float noise(float2 p){ float2 i=floor(p); float2 f=fract(p); float2 u=f*f*(3.-2.*f);
  return mix(mix(hash(i),hash(i+float2(1,0)),u.x), mix(hash(i+float2(0,1)),hash(i+float2(1,1)),u.x), u.y); }
float fbm(float2 p){ float s=0.; float a=.5; for(int i=0;i<5;i++){ s+=a*noise(p); p=p*2.03+float2(1.7,9.2); a*=.5;} return s; }
float2 rot(float2 v, float a){ float c=cos(a); float s=sin(a); return float2(c*v.x-s*v.y, s*v.x+c*v.y); }
"""

    /** Background + scene + particles, lensing, open vortex and the black hole (ray traced or analytic). */
    const val MAIN = """
uniform shader uA;
uniform shader uP;
uniform shader uT0;
uniform shader uT1;
uniform shader uT2;
uniform shader uNeb;
uniform float2 uRes;
uniform float3 uBH;
uniform float uTime;
uniform float uContent;
uniform float uHunger;
uniform float uSearch;
uniform float uReal;
uniform float uLensK;
uniform float uPartK;
uniform float uRT;
uniform float uRTSteps;
uniform float uRTRad;
uniform float uRTStep;
uniform float4 uTile0;
uniform float4 uTile1;
uniform float4 uTile2;
uniform float4 uNebRect;
uniform float2 uNebSize;
uniform float uNebA;
uniform float3 uBase;
uniform float4 uGlow;
uniform float3 uGlowCol;
uniform float4 uHaze;
uniform float3 uHazeCol;
uniform float4 uCore;
uniform float3 uCoreCol;
uniform float uPY;
uniform float4 uGrid;
uniform float4 uGrid2;
""" + NOISE + """
float glowProfile(float t){ t = clamp(t, 0., 1.); return (1. - t)*(1. - t)*exp(-3.2*t); }

// P: scene px, y down
float3 background(float2 P){
  float3 c = uBase;
  if(uGlow.w > 0.) c += uGlowCol*glowProfile(length(P - uGlow.xy)/uGlow.z)*uGlow.w;
  if(uNebA > 0.){
    float2 nuv = (P - uNebRect.xy)/uNebRect.zw;
    if(nuv.x > 0. && nuv.y > 0. && nuv.x < 1. && nuv.y < 1.){
      float4 n = float4(uNeb.eval(nuv*uNebSize));
      c = c*(1. - n.a*uNebA) + n.rgb*uNebA;
    }
  }
  c += float3(uT0.eval(P*uTile0.x + uTile0.yz).rgb)*uTile0.w;
  c += float3(uT1.eval(P*uTile1.x + uTile1.yz).rgb)*uTile1.w;
  c += float3(uT2.eval(P*uTile2.x + uTile2.yz).rgb)*uTile2.w;
  if(uHaze.w > 0.){
    float2 d = (P - uHaze.xy)/float2(uHaze.z, uHaze.z*uPY);
    c += uHazeCol*glowProfile(length(d))*uHaze.w;
    float2 d2 = (P - uCore.xy)/float2(uCore.z, uCore.z*uPY);
    c += uCoreCol*glowProfile(length(d2))*uCore.w;
  }
  if(uGrid2.y > 0.){
    // holo polar grid in the tilted plane; analytic pixel footprints replace fwidth
    float2 d = P - uGrid.xy;
    float2 n = float2(d.x, d.y/uGrid.w);
    float rn = max(length(n), 1e-3);
    float sp = uGrid.z;
    float k = floor(rn/sp + .5);
    float dist = abs(rn - k*sp);
    float fw = max((abs(n.x) + abs(n.y)/uGrid.w)/rn, 1e-3);
    float ring = (1. - smoothstep(0., fw*1.2, dist))*step(.5, k);
    float bold = mod(k, 4.) < .5 ? 1. : 0.;
    float ang = atan(n.y, n.x) - uGrid2.x;
    float seg = 6.28318/24.;
    float ka = floor(ang/seg + .5);
    float da = abs(ang - ka*seg)*rn;
    float fwa = max((abs(n.y) + abs(n.x)/uGrid.w)/rn, 1e-3);
    float spoke = (1. - smoothstep(0., fwa*1.2, da))*step(sp*.6, rn);
    float sbold = mod(ka + 240., 6.) < .5 ? 1. : 0.;
    float3 gc = float3(90., 170., 255.)/255.;
    c += gc*(ring*mix(.045, .09, bold) + spoke*mix(.03, .07, sbold))*uGrid2.y;
  }
  return c;
}

// px: GL convention (origin bottom-left)
float3 scene(float2 px){
  if(px.x < 0. || px.y < 0. || px.x > uRes.x || px.y > uRes.y) return float3(0.004, 0.006, 0.012);
  float2 sp = float2(px.x, uRes.y - px.y);
  float4 cv = float4(uA.eval(sp));
  float3 a = background(sp)*(1. - cv.a) + cv.rgb;
  a += max(float3(uP.eval(sp).rgb)*uPartK, float3(0.));
  return a;
}

float3 content(float2 q){
  float2 c = uBH.xy;
  float rs = uBH.z;
  float e = uContent;
  if(e < .999){
    float2 dq = q - c;
    float rq = length(dq);
    float ang = (1. - e)*4.0*(max(rs, 8.)*5.)/(rq + max(rs, 8.)*1.5);
    q = c + rot(dq, ang)/max(e, .002);
  }
  return scene(q)*smoothstep(0., .25, e);
}

float3 diskColor(float t){
  float3 hot = float3(1.4, 1.28, 1.1);
  float3 mid = float3(1.3, 0.62, 0.22);
  float3 cold = float3(0.5, 0.12, 0.05);
  float3 c = mix(hot, mid, smoothstep(0., .35, t));
  return mix(c, cold, smoothstep(.35, 1., t));
}

float3 blackbody(float t){
  t = clamp(t, .05, 3.);
  float3 c = float3(1., .78*pow(t, .85), .58*pow(t, 1.9));
  return c/max(c.r, max(c.g, c.b));
}

float3 traceHole(float2 p){
  float2 c = uBH.xy;
  float rsPx = uBH.z;
  float u = rsPx/2.598;
  float2 q = rot(p - c, .05)/u;
  float se = .27;
  float ce = sqrt(1. - se*se);
  float D = 40.;
  float3 cam = float3(0., D*se, -D*ce);
  float3 f = float3(0., -se, ce);
  float3 rx = float3(1., 0., 0.);
  float3 uy = float3(0., ce, se);
  float3 pos = cam + rx*q.x + uy*q.y;
  float3 v = f;
  float3 hv = cross(pos, v);
  float h2 = dot(hv, hv);
  float3 acc = float3(0.);
  float alpha = 0.;
  bool captured = false;
  bool escaped = false;
  float hunger = 1. - .78*uHunger;
  for(int i = 0; i < 400; i++){
    if(float(i) >= uRTSteps) break;
    float r2 = dot(pos, pos);
    float rl = sqrt(r2);
    if(rl < 1.) { captured = true; break; }
    if(rl > D*1.25 && dot(pos, v) > 0.) { escaped = true; break; }
    float dt = clamp(uRTStep*rl*mix(.45, 1., smoothstep(1.8, 6., rl)), .01, 2.5);
    float3 prev = pos;
    v += (-1.5*h2*pos/(r2*r2*rl))*dt;
    pos += v*dt;
    if(prev.y*pos.y < 0.){
      float3 hp = mix(prev, pos, prev.y/(prev.y - pos.y));
      float rd = length(hp.xz);
      if(rd > 2.9 && rd < 10.5){
        float phi = atan(hp.z, hp.x) - uTime*.8*pow(3./rd, 1.5);
        float2 np = float2(cos(phi), sin(phi))*rd*.38 + float2(rd*.3, 0.);
        float tb = noise(np)*.6 + noise(np*2.07 + 3.1)*.3 + noise(np*4.3 + 7.7)*.1;
        tb = .55 + .8*tb*tb;
        tb *= .85 + .15*sin(rd*4.5 + tb*3.);
        float x = 3./rd;
        float temp = pow(max(x*x*x*(1. - sqrt(x)), 0.), .25)/.488;
        float3 vel = normalize(float3(-hp.z, 0., hp.x))*sqrt(.5/(rd - 1.));
        float beta2 = dot(vel, vel);
        float dop = sqrt(1. - beta2)/(1. - dot(vel, -normalize(v)));
        float g = dop*sqrt(1. - 1./rd);
        float gv = mix(1., g, .55);
        float I = pow(temp, 4.)*pow(gv, 3.)*tb*hunger;
        float edge = smoothstep(2.9, 3.2, rd)*(1. - smoothstep(6.5, 10.5, rd));
        float op = .92*edge;
        acc += (1. - alpha)*op*blackbody(temp*mix(1., g, .5)*1.08)*I*1.45;
        alpha += (1. - alpha)*op;
        if(alpha > .985) break;
      }
    }
  }
  float3 bg = float3(0.);
  if(escaped && !captured && alpha < .985){
    float3 vd = normalize(v);
    float2 defl = float2(dot(vd, rx), dot(vd, uy));
    float rE = rsPx*uLensK;
    float2 off = rot(defl, -.05)*(rE*rE/(2.*u));
    bg = content(p + off);
  }
  return acc*(1. + .35*uSearch) + bg*(1. - alpha);
}

half4 main(float2 fragCoord){
  float2 p = float2(fragCoord.x, uRes.y - fragCoord.y);
  float2 c = uBH.xy;
  float rs = uBH.z;
  float2 d = p - c;
  float r = length(d) + 1e-4;

  float2 q = p;
  if(rs > .5){
    float rE = rs*uLensK;
    q = p - d/r*(rE*rE/max(r, rs*.6));
  }
  float3 col = content(q);

  if(rs > .5 && uRT > .5){
    float rtR = rs*uRTRad;
    if(r < rtR) col = mix(col, traceHole(p), smoothstep(rtR, rtR*.8, r));
  } else if(rs > .5){
    float rr = r/rs;
    float shadow = smoothstep(.97, 1.03, rr);
    col *= shadow;
    float hunger = 1. - .78*uHunger;
    float tiltC = .27;
    float2 dd = rot(d, -.05);
    float2 qd = float2(dd.x, dd.y/tiltC);
    float rd = length(qd);
    float rin = rs*1.55;
    float rout = rs*3.35;
    float prof = smoothstep(rin, rin*1.12, rd)*(1. - smoothstep(rout*.5, rout, rd))*pow(rin/max(rd, rin), 1.25);
    float phi = atan(qd.y, qd.x) - uTime*.55*pow(rin/max(rd, rin), 1.5);
    float2 np = float2(cos(phi), sin(phi))*(rd/rs)*1.7;
    float tb = fbm(np*1.15 + float2(0., rd/rs*.6));
    tb = .35 + 1.1*tb*tb;
    float dop = 1. + .55*(-qd.x/max(rd, 1.));
    float I = prof*tb*dop*dop*hunger*mix(.85, 1., uReal);
    float3 dc = diskColor((rd - rin)/(rout - rin))*I;
    bool front = dd.y < 0.;
    if(!front) col += dc*shadow;

    float ang = atan(dd.y, dd.x);
    float up = dd.y/r;
    float hTop = smoothstep(1.03, 1.13, rr)*(1. - smoothstep(1.3, 2.05, rr));
    float hBot = smoothstep(1.03, 1.1, rr)*(1. - smoothstep(1.12, 1.42, rr));
    float wTop = smoothstep(-.45, .6, up);
    float wBot = .55*smoothstep(-.1, -.85, up);
    float ph = ang - uTime*.5;
    float tbh = fbm(float2(cos(ph), sin(ph))*2.2 + float2(rr*1.3, 0.));
    float doph = 1. + .5*(-dd.x/r);
    float halo = (hTop*wTop + hBot*wBot)*(.35 + 1.05*tbh)*doph*doph*hunger;
    col += diskColor(clamp((rr - 1.05)/1.1, 0., 1.)*.9)*halo*.85*shadow;

    float pr = exp(-pow((rr - 1.03)/.02, 2.))*(1.1 + .5*doph) + exp(-pow((rr - 1.08)/.05, 2.))*.18;
    col += float3(1.25, 1.0, .78)*pr*(1. + .9*uSearch)*hunger;

    if(front) col += dc;
  }
  return half4(half3(col), 1.);
}
"""

    /** Bloom prefilter: 4 taps around the source position, soft knee threshold. */
    const val PREFILTER = """
uniform shader uTex;
uniform float2 uScale;
uniform float uThr;
half4 main(float2 p){
  float2 s = p*uScale;
  float3 c = float3(uTex.eval(s + float2(-.5, -.5)).rgb) + float3(uTex.eval(s + float2(.5, -.5)).rgb)
           + float3(uTex.eval(s + float2(-.5, .5)).rgb) + float3(uTex.eval(s + float2(.5, .5)).rgb);
  c *= .25;
  float br = max(c.r, max(c.g, c.b));
  float knee = uThr*.5;
  float soft = clamp(br - uThr + knee, 0., 2.*knee);
  soft = soft*soft/(4.*knee + 1e-4);
  float contrib = max(soft, br - uThr)/max(br, 1e-4);
  return half4(half3(c*contrib), 1.);
}
"""

    const val DOWN = """
uniform shader uTex;
uniform float2 uScale;
half4 main(float2 p){
  float2 s = p*uScale;
  float3 o = float3(uTex.eval(s).rgb)*4.;
  o += float3(uTex.eval(s - float2(.5, .5)).rgb) + float3(uTex.eval(s + float2(.5, .5)).rgb);
  o += float3(uTex.eval(s + float2(.5, -.5)).rgb) + float3(uTex.eval(s - float2(.5, -.5)).rgb);
  return half4(half3(o/8.), 1.);
}
"""

    const val UP = """
uniform shader uTex;
uniform shader uBase;
uniform float2 uScale;
half4 main(float2 p){
  float2 s = p*uScale;
  float3 o = float3(uTex.eval(s + float2(-1., 0.)).rgb);
  o += float3(uTex.eval(s + float2(-.5, .5)).rgb)*2.;
  o += float3(uTex.eval(s + float2(0., 1.)).rgb);
  o += float3(uTex.eval(s + float2(.5, .5)).rgb)*2.;
  o += float3(uTex.eval(s + float2(1., 0.)).rgb);
  o += float3(uTex.eval(s + float2(.5, -.5)).rgb)*2.;
  o += float3(uTex.eval(s + float2(0., -1.)).rgb);
  o += float3(uTex.eval(s + float2(-.5, -.5)).rgb)*2.;
  return half4(half3(o/12. + float3(uBase.eval(p).rgb)), 1.);
}
"""

    /** Tonemap + bloom + vignette + grain + CA, output premultiplied with the open alpha. */
    const val FINAL = """
uniform shader uMain;
uniform shader uBloom;
uniform float2 uRes;
uniform float2 uMainSize;
uniform float2 uBloomSize;
uniform float uBloomI;
uniform float uHasBloom;
uniform float uReal;
uniform float uGrain;
uniform float uCA;
uniform float uAlpha;
uniform float uTime;
uniform float uBHr;
uniform float2 uBHc;
float3 aces(float3 x){ return clamp((x*(2.51*x + .03))/(x*(2.43*x + .59) + .14), 0., 1.); }
float hash(float2 p){ p = fract(p*float2(443.897, 441.423)); p += dot(p, p.yx + 19.19); return fract((p.x + p.y)*p.x); }
half4 main(float2 p){
  float2 uv = p/uRes;
  float3 c;
  if(uCA > .5){
    float2 off = (uv - .5)*.0016;
    c = float3(uMain.eval((uv + off)*uMainSize).r, uMain.eval(uv*uMainSize).g, uMain.eval((uv - off)*uMainSize).b);
  } else c = float3(uMain.eval(uv*uMainSize).rgb);
  if(uHasBloom > .5){
    float d = length((uv - uBHc)*uRes);
    float hole = smoothstep(uBHr*.82, uBHr*1.08, d);
    c += float3(uBloom.eval(uv*uBloomSize).rgb)*uBloomI*mix(.06, 1., hole);
  }
  float3 tmReal = aces(c*1.08);
  float3 tmHolo = 1. - exp(-c*1.35);
  c = mix(tmHolo, tmReal, uReal);
  float v = smoothstep(1.25, .35, length((uv - .5)*float2(1.15, 1.)));
  c *= mix(1., v, mix(.35, .75, uReal));
  if(uGrain > .5) c += (hash(p + fract(uTime)*91.7) - .5)*.035*uReal;
  c = max(c, float3(0.));
  return half4(half3(c*uAlpha), half(uAlpha));
}
"""

    /**
     * Galaxy sprite quad (drawVertices, local coords = sprite px). Vertex colour (MODULATE) carries
     * the per-galaxy alpha; [uGain] folds the sprite encoding gain, vertex prescale and PART_SCALE.
     */
    const val SPRITE = """
uniform shader uTex;
uniform float uGain;
half4 main(float2 t){ return half4(half3(float3(uTex.eval(t).rgb)*uGain), 1.); }
"""

    /**
     * Procedural points: module stars, comet tails and plane field stars in one program
     * (prototype FS_STAR + FS_PART). Per-quad parameters ride in the texture coordinates:
     * t = u + 64 * cell, |u| < 32, where cell.x = glowQ * 32 + sizeQ and
     * cell.y = (((hoverQ * 16 + flashQ) * 2 + layer) * 4 + kind).
     * kind 0 star, 1 tail, 2 field point. layer 0 returns the coefficient of the vertex colour
     * (the star tint), layer 1 an absolute colour scaled by the vertex grey (alpha).
     */
    const val POINTS = """
uniform float uHolo;
uniform float uGain;
half4 main(float2 t){
  float cx = floor(t.x/64. + .5);
  float cy = floor(t.y/64. + .5);
  float2 u = t - 64.*float2(cx, cy);
  float gq = floor(cx/32.);
  float glow = gq/31.;
  float size = (cx - gq*32.)*.375;
  float kind = cy - 4.*floor(cy/4.);
  float rest = floor(cy/4.);
  float layer = rest - 2.*floor(rest/2.);
  rest = floor(rest/2.);
  float hq = floor(rest/16.);
  float flash = (rest - hq*16.)/15.;
  float hover = hq/15.;
  float r = length(u);
  float3 c = float3(0.);
  if(kind > 1.5){
    float r2 = dot(u, u);
    c = r2 > 1. ? float3(0.) : float3(exp(-r2*3.5));
  } else if(kind > .5){
    c = float3(exp(-r*r*1.6));
  } else {
    float A = 0.;
    float3 B = float3(0.);
    if(uHolo > .5){
      float aa = 1.2*(abs(u.x) + abs(u.y))/max(r, 1e-3)/max(size, .5);
      float disc = (1. - smoothstep(.72 - aa, .72 + aa, r))*(.25 + .75*glow);
      float ring = (1. - smoothstep(.08, .08 + aa*1.5, abs(r - 1.45)))*glow*.85;
      float hollow = (1. - smoothstep(.06, .06 + aa*1.5, abs(r - .72)))*(1. - glow);
      float hr = (1. - smoothstep(.06, .06 + aa*1.5, abs(r - 2.2)))*hover*.7;
      A = .6*disc*glow + ring + .5*hr;
      B = float3(.4*disc*glow + .5*hr) + float3(.59, .67, .76)*hollow*.8;
    } else {
      float spikeAmt = smoothstep(2., 4.5, size)*glow;
      float core = exp(-r*r*2.6);
      float halo = exp(-r*1.15)*.55 + exp(-r*r*.09)*.1;
      float sx = exp(-abs(u.y)*7.)*exp(-abs(u.x)*.42);
      float sy = exp(-abs(u.x)*7.)*exp(-abs(u.y)*.42);
      float sd = exp(-abs(u.x - u.y)*9.)*exp(-r*.9) + exp(-abs(u.x + u.y)*9.)*exp(-r*.9);
      float spikes = (sx + sy)*.55 + sd*.12;
      float cg = core*(.8 + 1.8*glow);
      A = .3*cg + halo*glow*1.6 + .55*spikes*spikeAmt;
      float3 ember = float3(.62, .34, .27);
      B = float3(.7*cg + .45*spikes*spikeAmt) + ember*(exp(-r*r*1.3)*1.5 + exp(-r*.95)*.3)*(1. - glow);
      // fade the outer fifth of the quad (u = ±9) so no halo or spike ends in a hard edge
      float edge = 1. - smoothstep(7.2, 9., max(abs(u.x), abs(u.y)));
      A *= (1. + .6*hover)*edge;
      B *= (1. + .6*hover)*edge;
    }
    if(flash > 0.){
      float k = flash*flash;
      float fl = exp(-r*r*.5)*k*.9;
      A = A*(1. + k*1.2) + .4*fl;
      B = B*(1. + k*1.2) + float3(.6*fl);
    }
    c = layer > .5 ? B : float3(A);
  }
  // premultiplied light with zero coverage: adds under any blend mode, never hides what is below
  return half4(half3(c*uGain), 0.);
}
"""
}
