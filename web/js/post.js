// WebGL2 post-processing: black hole + gravitational lensing + bloom + tonemap.
// The 2D scene canvas is uploaded as a texture every frame.
(function () {
  'use strict';
  const CG = window.CG;

  const VS = `#version 300 es
  in vec2 aPos;
  out vec2 vUv;
  void main(){ vUv = aPos*0.5+0.5; gl_Position = vec4(aPos,0.,1.); }`;

  const COMMON = `#version 300 es
  precision highp float;
  in vec2 vUv;
  out vec4 o;
  `;

  const FS_MAIN = COMMON + `
  uniform sampler2D uA;      // current style scene
  uniform sampler2D uB;      // previous style scene (during style transition)
  uniform sampler2D uP;      // GPU galaxy particles (HDR, additive)
  uniform vec2  uRes;
  uniform vec3  uBH;         // center (px, GL origin) + shadow radius (px)
  uniform float uTime, uContent, uHunger, uSearch, uReal, uWave, uWaveOn, uLens, uLensK;
  uniform float uPOn, uPIn, uPOut;              // particle layer weight inside / outside the style wave
  uniform float uRT, uRTSteps, uRTRad, uRTStep; // ray traced black hole
  // GPU background (replaces the expensive full-screen canvas fills)
  uniform float uBgOn;
  uniform sampler2D uT0, uT1, uT2, uNeb;
  uniform vec4 uTile[3];      // k, bx, by, alpha : uv = (P*k + b)/1024
  uniform vec4 uNebRect;      // x, y, w, h (scene px, y down)
  uniform float uNebA;
  uniform vec3 uBase;
  uniform vec4 uGlow; uniform vec3 uGlowCol;      // center xy, radius, alpha (holo backdrop)
  uniform vec4 uHaze; uniform vec3 uHazeCol;      // center xy, rx, alpha (real plane haze)
  uniform vec4 uCore; uniform vec3 uCoreCol;      // center xy, rx, alpha
  uniform float uPY;
  uniform vec4 uGrid; uniform vec4 uGrid2;        // anchor xy, spacing, squash | rot, alpha, -, -

  float hash(vec2 p){ p = fract(p*vec2(123.34,456.21)); p += dot(p,p+45.32); return fract(p.x*p.y); }
  float noise(vec2 p){ vec2 i=floor(p), f=fract(p); vec2 u=f*f*(3.-2.*f);
    return mix(mix(hash(i),hash(i+vec2(1,0)),u.x), mix(hash(i+vec2(0,1)),hash(i+vec2(1,1)),u.x), u.y); }
  float fbm(vec2 p){ float s=0., a=.5; for(int i=0;i<5;i++){ s+=a*noise(p); p=p*2.03+vec2(1.7,9.2); a*=.5;} return s; }
  vec2 rot(vec2 v, float a){ float c=cos(a), s=sin(a); return vec2(c*v.x-s*v.y, s*v.x+c*v.y); }

  float glowProfile(float t){ t = clamp(t, 0., 1.); return (1. - t)*(1. - t)*exp(-3.2*t); }

  // background computed on the GPU (P in scene px, y down)
  vec3 background(vec2 P){
    vec3 c = uBase;
    if(uGlow.w > 0.) c += uGlowCol*glowProfile(length(P - uGlow.xy)/uGlow.z)*uGlow.w;
    if(uNebA > 0.){
      vec2 nuv = (P - uNebRect.xy)/uNebRect.zw;
      if(nuv.x > 0. && nuv.y > 0. && nuv.x < 1. && nuv.y < 1.){
        vec4 n = texture(uNeb, nuv);
        c = c*(1. - n.a*uNebA) + n.rgb*uNebA;
      }
    }
    c += texture(uT0, (P*uTile[0].x + uTile[0].yz)/1024.).rgb*uTile[0].w;
    c += texture(uT1, (P*uTile[1].x + uTile[1].yz)/1024.).rgb*uTile[1].w;
    c += texture(uT2, (P*uTile[2].x + uTile[2].yz)/1024.).rgb*uTile[2].w;
    if(uHaze.w > 0.){
      vec2 d = (P - uHaze.xy)/vec2(uHaze.z, uHaze.z*uPY);
      c += uHazeCol*glowProfile(length(d))*uHaze.w;
      vec2 d2 = (P - uCore.xy)/vec2(uCore.z, uCore.z*uPY);
      c += uCoreCol*glowProfile(length(d2))*uCore.w;
    }
    if(uGrid2.y > 0.){
      // holo polar grid in the (tilted) plane
      vec2 d = P - uGrid.xy;
      vec2 n = vec2(d.x, d.y/uGrid.w);
      float rn = length(n);
      float sp = uGrid.z;
      float k = floor(rn/sp + .5);
      float dist = abs(rn - k*sp);
      float fw = max(fwidth(rn), 1e-3);
      float ring = (1. - smoothstep(0., fw*1.2, dist))*step(.5, k);
      float bold = mod(k, 4.) < .5 ? 1. : 0.;
      float ang = atan(n.y, n.x) - uGrid2.x;
      float seg = 6.28318/24.;
      float ka = floor(ang/seg + .5);
      float da = abs(ang - ka*seg)*rn;
      float fwa = max(fwidth(ang)*rn, 1e-3);
      float spoke = (1. - smoothstep(0., fwa*1.2, da))*step(sp*.6, rn);
      float sbold = mod(ka + 240., 6.) < .5 ? 1. : 0.;
      vec3 gc = vec3(90., 170., 255.)/255.;
      c += gc*(ring*mix(.045, .09, bold) + spoke*mix(.03, .07, sbold))*uGrid2.y;
    }
    return c;
  }

  vec3 scene(vec2 px){
    vec2 uv = px/uRes;
    if(uv.x<0.||uv.y<0.||uv.x>1.||uv.y>1.) return vec3(0.004,0.006,0.012);
    vec3 a;
    if(uBgOn > .5){
      // transparent canvas (premultiplied) over the GPU background
      vec4 cv = texture(uA, uv);
      a = background(vec2(px.x, uRes.y - px.y))*(1. - cv.a) + cv.rgb;
    } else a = texture(uA, uv).rgb;
    float inside = 1.;
    if(uWaveOn > .5){
      vec3 b = texture(uB, uv).rgb;
      float r = length(px-uBH.xy);
      float m = smoothstep(uWave-4., uWave+4., r);
      a = mix(a, b, m);
      inside = 1. - m;
    }
    if(uPOn > .5) a += max(texture(uP, uv).rgb, 0.) * mix(uPOut, uPIn, inside);
    return a;
  }

  // open/close vortex + content fade applied to a background sample position
  vec3 content(vec2 q){
    vec2 c = uBH.xy;
    float rs = uBH.z, e = uContent;
    if(e < .999){
      vec2 dq = q - c;
      float rq = length(dq);
      float ang = (1.-e)*4.0*(max(rs,8.)*5.)/(rq+max(rs,8.)*1.5);
      q = c + rot(dq, ang)/max(e, .002);
    }
    return scene(q) * smoothstep(0., .25, e);
  }

  vec3 diskColor(float t){
    vec3 hot = vec3(1.4,1.28,1.1), mid = vec3(1.3,0.62,0.22), cold = vec3(0.5,0.12,0.05);
    vec3 c = mix(hot, mid, smoothstep(0.,.35,t));
    return mix(c, cold, smoothstep(.35,1.,t));
  }

  // approximate blackbody tint for a normalised temperature (1 ~ warm white)
  vec3 blackbody(float t){
    t = clamp(t, .05, 3.);
    vec3 c = vec3(1., .78*pow(t, .85), .58*pow(t, 1.9));
    return c / max(c.r, max(c.g, c.b));
  }

  // ---------------------------------------------------------------- ray traced hole
  // Photons are integrated in Schwarzschild geometry (units: Schwarzschild
  // radius = 1) with the classic a = -1.5 h^2 r / |r|^5 formulation. The disk
  // lies in the y = 0 plane; the camera sits slightly above it. Rays that cross
  // the disk pick up emission (Doppler beaming + gravitational redshift);
  // rays that escape sample the scene behind, displaced by their deflection.
  vec3 traceHole(vec2 p){
    vec2 c = uBH.xy;
    float rsPx = uBH.z;
    float u = rsPx/2.598;                 // shadow edge = critical impact parameter 3*sqrt(3)/2
    vec2 q = rot(p - c, .05)/u;
    float se = .27, ce = sqrt(1. - se*se);
    float D = 40.;
    vec3 cam = vec3(0., D*se, -D*ce);
    vec3 f = vec3(0., -se, ce);
    vec3 rx = vec3(1., 0., 0.), uy = vec3(0., ce, se);
    vec3 pos = cam + rx*q.x + uy*q.y;
    vec3 v = f;
    vec3 hv = cross(pos, v);
    float h2 = dot(hv, hv);
    vec3 acc = vec3(0.);
    float alpha = 0.;
    bool captured = false, escaped = false;
    float hunger = 1. - .78*uHunger;
    for(int i = 0; i < 400; i++){
      if(float(i) >= uRTSteps) break;
      float r2 = dot(pos, pos);
      float rl = sqrt(r2);
      if(rl < 1.) { captured = true; break; }
      if(rl > D*1.25 && dot(pos, v) > 0.) { escaped = true; break; }
      // finer steps close to the photon sphere, where rays are most sensitive
      float dt = clamp(uRTStep*rl*mix(.45, 1., smoothstep(1.8, 6., rl)), .01, 2.5);
      vec3 prev = pos;
      v += (-1.5*h2*pos/(r2*r2*rl))*dt;
      pos += v*dt;
      if(prev.y*pos.y < 0.){
        vec3 hp = mix(prev, pos, prev.y/(prev.y - pos.y));
        float rd = length(hp.xz);
        if(rd > 2.9 && rd < 10.5){
          float phi = atan(hp.z, hp.x) - uTime*.8*pow(3./rd, 1.5);
          // low-frequency, low-contrast turbulence: lensed (compressed) images of
          // the disk would otherwise alias into sparkly noise
          vec2 np = vec2(cos(phi), sin(phi))*rd*.38 + vec2(rd*.3, 0.);
          float tb = noise(np)*.6 + noise(np*2.07 + 3.1)*.3 + noise(np*4.3 + 7.7)*.1;
          tb = .55 + .8*tb*tb;
          tb *= .85 + .15*sin(rd*4.5 + tb*3.);
          float x = 3./rd;
          float temp = pow(max(x*x*x*(1. - sqrt(x)), 0.), .25)/.488;
          vec3 vel = normalize(vec3(-hp.z, 0., hp.x))*sqrt(.5/(rd - 1.));
          float beta2 = dot(vel, vel);
          float dop = sqrt(1. - beta2)/(1. - dot(vel, -normalize(v)));
          float g = dop*sqrt(1. - 1./rd);
          // physical beaming is extreme at v ~ 0.5c (one side blows out, the other
          // turns brown): keep the asymmetry, but tame it for a UI centerpiece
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
    vec3 bg = vec3(0.);
    // rays that ran out of steps are skimming the photon sphere: treat them as
    // captured instead of sampling the sky in a garbage direction (edge sparkle)
    if(escaped && !captured && alpha < .985){
      vec3 vd = normalize(v);
      vec2 defl = vec2(dot(vd, rx), dot(vd, uy));
      float rE = rsPx*uLensK;
      vec2 off = rot(defl, -.05)*(rE*rE/(2.*u));
      bg = content(p + off);
    }
    return acc*(1. + .35*uSearch) + bg*(1. - alpha);
  }

  void main(){
    vec2 p = gl_FragCoord.xy;
    vec2 c = uBH.xy;
    float rs = uBH.z;
    vec2 d = p - c;
    float r = length(d) + 1e-4;

    // ---- gravitational lensing (thin lens / point mass) ----
    vec2 q = p;
    if(uLens > .5 && rs > .5){
      float rE = rs*uLensK;
      q = p - d/r * (rE*rE/max(r, rs*.6));
    }
    vec3 col = content(q);

    if(rs > .5 && uRT > .5){
      float rtR = rs*uRTRad;
      if(r < rtR) col = mix(col, traceHole(p), smoothstep(rtR, rtR*.8, r));
    } else if(rs > .5){
      float rr = r/rs;
      float shadow = smoothstep(.97, 1.03, rr);
      col *= shadow;

      float hunger = 1.-.78*uHunger;
      // ---- accretion disk (tilted thin ring) ----
      float tiltC = .27;
      vec2 dd = rot(d, -.05);
      vec2 qd = vec2(dd.x, dd.y/tiltC);
      float rd = length(qd);
      float rin = rs*1.55, rout = rs*3.35;
      float prof = smoothstep(rin, rin*1.12, rd) * (1.-smoothstep(rout*.5, rout, rd)) * pow(rin/max(rd,rin), 1.25);
      float phi = atan(qd.y, qd.x) - uTime*.55*pow(rin/max(rd,rin), 1.5);
      vec2 np = vec2(cos(phi), sin(phi))*(rd/rs)*1.7;
      float tb = fbm(np*1.15 + vec2(0., rd/rs*.6));
      tb = .35 + 1.1*tb*tb;
      float dop = 1. + .55*(-qd.x/max(rd,1.));
      float I = prof*tb*dop*dop*hunger*mix(.85, 1., uReal);
      vec3 dc = diskColor((rd-rin)/(rout-rin))*I;
      bool front = dd.y < 0.;
      if(!front) col += dc*shadow;

      float ang = atan(dd.y, dd.x);
      float up = dd.y/r;
      float hTop = smoothstep(1.03, 1.13, rr)*(1.-smoothstep(1.3, 2.05, rr));
      float hBot = smoothstep(1.03, 1.1, rr)*(1.-smoothstep(1.12, 1.42, rr));
      float wTop = smoothstep(-.45, .6, up);
      float wBot = .55*smoothstep(-.1, -.85, up);
      float ph = ang - uTime*.5;
      float tbh = fbm(vec2(cos(ph), sin(ph))*2.2 + vec2(rr*1.3, 0.));
      float doph = 1. + .5*(-dd.x/r);
      float halo = (hTop*wTop + hBot*wBot)*(.35+1.05*tbh)*doph*doph*hunger;
      col += diskColor(clamp((rr-1.05)/1.1, 0., 1.)*.9)*halo*.85*shadow;

      float pr = exp(-pow((rr-1.03)/.02, 2.))*(1.1 + .5*doph) + exp(-pow((rr-1.08)/.05, 2.))*.18;
      col += vec3(1.25,1.0,.78)*pr*(1. + .9*uSearch)*hunger;

      if(front) col += dc;
    }

    // style transition wave front
    if(uWaveOn > .5){
      float w = exp(-pow((r-uWave)/5., 2.));
      col += vec3(.45,.8,1.2)*w*.9;
    }
    o = vec4(col, 1.);
  }`;

  // ---- GPU galaxy particles
  const VS_PART = `#version 300 es
  in vec3 aPos;     // disk coords (galaxy radius = 1), z = height
  in vec4 aCol;     // rgb (HDR), size (galaxy radii)
  in vec2 aWob;     // wobble amplitude (rad), phase
  uniform vec2 uRes;
  uniform vec2 uCenter;   // px, y down
  uniform mat2 uM;        // disk plane -> px (tilt, perspective scale, zoom)
  uniform vec2 uNz;       // height -> px
  uniform float uSpin, uTime, uAlpha, uSize;
  out vec3 vCol;
  void main(){
    float ang = uSpin + aWob.x*sin(uTime*.7 + aWob.y);
    float c = cos(ang), s = sin(ang);
    vec2 pl = vec2(c*aPos.x - s*aPos.y, s*aPos.x + c*aPos.y);
    vec2 sp = uCenter + uM*pl + uNz*aPos.z;
    vec2 ndc = sp/uRes*2. - 1.;
    gl_Position = vec4(ndc.x, -ndc.y, 0., 1.);
    float size = aCol.a*uSize;
    float a = uAlpha;
    // sub-pixel points keep their energy instead of shrinking below a pixel
    if(size < 1.6){ a *= size*size/2.56; size = 1.6; }
    gl_PointSize = min(size, 96.);
    vCol = aCol.rgb*a;
  }`;
  // universe-plane star field as GPU points
  const VS_FIELD = `#version 300 es
  in vec3 aPos;     // r, angle, brightness
  in vec4 aCol;     // colour index, size seed, -, -
  uniform vec2 uRes, uCenter;
  uniform float uZoom, uPY, uRot, uFade, uPr, uSizeK, uN;
  uniform vec3 uCols[3];
  out vec3 vCol;
  void main(){
    if(float(gl_VertexID) >= uN){ gl_Position = vec4(2., 2., 0., 1.); gl_PointSize = 0.; vCol = vec3(0.); return; }
    float a = aPos.y + uRot;
    vec2 sp = uCenter + vec2(cos(a), sin(a)*uPY)*aPos.x*uZoom*uPr;
    vec2 ndc = sp/uRes*2. - 1.;
    gl_Position = vec4(ndc.x, -ndc.y, 0., 1.);
    float size = (.7 + aCol.y*1.1)*(1. + .25*sin(a))*uSizeK*uPr;
    int ci = int(aCol.x + .5);
    vec3 col = ci == 0 ? uCols[0] : ci == 1 ? uCols[1] : uCols[2];
    float b = aPos.z > .6 ? .95 : .5;
    float s = max(size*1.8, 1.6);
    gl_PointSize = s;
    vCol = col*b*uFade*min(1., size*size/2.);
  }`;

  // ---- HUD text from the label atlas, composited over the final image
  const VS_TEXT = `#version 300 es
  in vec2 aPos; in vec2 aUv; in float aAlpha;
  uniform vec2 uRes;
  out vec2 vUv; out float vA;
  void main(){
    vec2 ndc = aPos/uRes*2. - 1.;
    gl_Position = vec4(ndc.x, -ndc.y, 0., 1.);
    vUv = aUv; vA = aAlpha;
  }`;
  const FS_TEXT = `#version 300 es
  precision highp float;
  in vec2 vUv; in float vA;
  uniform sampler2D uTex;
  out vec4 o;
  void main(){ o = texture(uTex, vUv)*vA; }`;

  // ---- module stars (+ search comet tails) as procedural GPU point sprites
  // per instance: aA = x, y, size, alpha | aB = r, g, b, glow | aC = flash, hover, kind, extent
  const VS_STAR = `#version 300 es
  in vec4 aA; in vec4 aB; in vec4 aC;
  uniform vec2 uRes;
  out vec4 vA; out vec4 vB; out vec4 vC;
  void main(){
    vec2 ndc = aA.xy/uRes*2. - 1.;
    gl_Position = vec4(ndc.x, -ndc.y, 0., 1.);
    gl_PointSize = min(aA.z*aC.w*2., 256.);
    vA = aA; vB = aB; vC = aC;
  }`;
  const FS_STAR = `#version 300 es
  precision highp float;
  in vec4 vA; in vec4 vB; in vec4 vC;
  uniform float uHolo, uTime;
  out vec4 o;
  void main(){
    float E = vC.w;                                   // half extent in star radii
    vec2 u = (gl_PointCoord - .5)*2.*E;               // star-radius units
    float r = length(u);
    float size = vA.z, alpha = vA.w, glow = vB.w, flash = vC.x, hover = vC.y, kind = vC.z;
    vec3 col = vB.rgb;
    vec3 c = vec3(0.);
    if(kind > 1.5){
      // comet tail grain
      c = col*exp(-r*r*1.6)*alpha;
    } else if(uHolo > .5){
      float aa = fwidth(r)*1.2;
      float disc = (1. - smoothstep(.72 - aa, .72 + aa, r))*(.25 + .75*glow);
      float ring = (1. - smoothstep(.08, .08 + aa*1.5, abs(r - 1.45)))*glow*.85;
      float hollow = (1. - smoothstep(.06, .06 + aa*1.5, abs(r - .72)))*(1. - glow);
      vec3 grey = vec3(.59, .67, .76);
      c = (mix(col, vec3(1.), .4)*disc*glow + col*ring + grey*hollow*.8)*alpha;
      c += mix(col, vec3(1.), .5)*hover*(1. - smoothstep(.06, .06 + aa*1.5, abs(r - 2.2)))*.7*alpha;
    } else {
      // a real star: white-hot core, coloured halo, diffraction spikes
      float spikeAmt = smoothstep(2., 4.5, size)*glow;
      float core = exp(-r*r*2.6);
      float halo = exp(-r*1.15)*.55 + exp(-r*r*.09)*.1;
      float sx = exp(-abs(u.y)*7.)*exp(-abs(u.x)*.42);
      float sy = exp(-abs(u.x)*7.)*exp(-abs(u.y)*.42);
      float sd = exp(-abs(u.x - u.y)*9.)*exp(-length(u)*.9) + exp(-abs(u.x + u.y)*9.)*exp(-length(u)*.9);
      float spikes = (sx + sy)*.55 + sd*.12;
      vec3 hot = mix(col, vec3(1.), .7);
      vec3 ember = vec3(.62, .34, .27);
      float tw = 1. + .06*sin(uTime*2.3 + vA.x*.07 + vA.y*.05);
      c = (hot*core*(.8 + 1.8*glow) + col*halo*glow*1.6 + mix(col, vec3(1.), .45)*spikes*spikeAmt)*tw;
      // disabled: a dim red ember, still clearly a star you can find and click
      c += ember*exp(-r*r*1.3)*(1. - glow)*1.5 + ember*exp(-r*.95)*.3*(1. - glow);
      c *= alpha*(1. + .6*hover);
    }
    // toggle flash: expanding shock ring + bright bloom
    // ignition: the star swells in brightness and settles (no expanding ring)
    if(flash > 0.){
      float k = flash*flash;
      c *= 1. + k*1.2;
      c += mix(col, vec3(1.), .6)*exp(-r*r*.5)*k*.9*alpha;
    }
    o = vec4(c, 1.);
  }`;

  // galaxy sprites (holo / low quality) as GPU quads: uploaded once with mipmaps
  const VS_SPRITE = `#version 300 es
  in vec2 aPos;           // unit quad corner (-1..1)
  uniform vec2 uRes, uCenter;
  uniform mat2 uM;        // corner -> px offset (tilt, spin, scale)
  out vec2 vUv;
  void main(){
    vUv = aPos*.5 + .5;
    vec2 sp = uCenter + uM*aPos;
    vec2 ndc = sp/uRes*2. - 1.;
    gl_Position = vec4(ndc.x, -ndc.y, 0., 1.);
  }`;
  const FS_SPRITE = `#version 300 es
  precision highp float;
  in vec2 vUv;
  uniform sampler2D uTex;
  uniform float uAlpha;
  out vec4 o;
  void main(){ o = vec4(texture(uTex, vUv).rgb*uAlpha, 1.); }`;

  const FS_PART = `#version 300 es
  precision highp float;
  in vec3 vCol;
  out vec4 o;
  void main(){
    vec2 d = gl_PointCoord*2. - 1.;
    float r2 = dot(d, d);
    if(r2 > 1.) discard;
    o = vec4(vCol*exp(-r2*3.5), 1.);
  }`;

  const FS_PREFILTER = COMMON + `
  uniform sampler2D uTex; uniform vec2 uTexel; uniform float uThr;
  void main(){
    vec3 c = texture(uTex, vUv + uTexel*vec2(-.5,-.5)).rgb + texture(uTex, vUv + uTexel*vec2(.5,-.5)).rgb
           + texture(uTex, vUv + uTexel*vec2(-.5,.5)).rgb + texture(uTex, vUv + uTexel*vec2(.5,.5)).rgb;
    c *= .25;
    float br = max(c.r, max(c.g, c.b));
    float knee = uThr*.5;
    float soft = clamp(br - uThr + knee, 0., 2.*knee);
    soft = soft*soft/(4.*knee + 1e-4);
    float contrib = max(soft, br - uThr)/max(br, 1e-4);
    o = vec4(c*contrib, 1.);
  }`;

  const FS_DOWN = COMMON + `
  uniform sampler2D uTex; uniform vec2 uTexel;
  void main(){
    vec2 h = uTexel*.5;
    vec3 s = texture(uTex, vUv).rgb*4.;
    s += texture(uTex, vUv - h).rgb + texture(uTex, vUv + h).rgb;
    s += texture(uTex, vUv + vec2(h.x,-h.y)).rgb + texture(uTex, vUv - vec2(h.x,-h.y)).rgb;
    o = vec4(s/8., 1.);
  }`;

  const FS_UP = COMMON + `
  uniform sampler2D uTex; uniform sampler2D uBase; uniform vec2 uTexel;
  void main(){
    vec2 h = uTexel*.5;
    vec3 s = texture(uTex, vUv + vec2(-h.x*2.,0.)).rgb;
    s += texture(uTex, vUv + vec2(-h.x,h.y)).rgb*2.;
    s += texture(uTex, vUv + vec2(0.,h.y*2.)).rgb;
    s += texture(uTex, vUv + vec2(h.x,h.y)).rgb*2.;
    s += texture(uTex, vUv + vec2(h.x*2.,0.)).rgb;
    s += texture(uTex, vUv + vec2(h.x,-h.y)).rgb*2.;
    s += texture(uTex, vUv + vec2(0.,-h.y*2.)).rgb;
    s += texture(uTex, vUv + vec2(-h.x,-h.y)).rgb*2.;
    o = vec4(s/12. + texture(uBase, vUv).rgb, 1.);
  }`;

  const FS_FINAL = COMMON + `
  uniform sampler2D uMain; uniform sampler2D uBloom;
  uniform float uBloomI, uHasBloom, uReal, uGrain, uCA, uAlpha, uTime, uBHr;
  uniform vec2 uRes, uBHc;
  vec3 aces(vec3 x){ return clamp((x*(2.51*x+.03))/(x*(2.43*x+.59)+.14), 0., 1.); }
  float hash(vec2 p){ p = fract(p*vec2(443.897,441.423)); p += dot(p,p.yx+19.19); return fract((p.x+p.y)*p.x); }
  void main(){
    vec3 c;
    if(uCA > .5){
      vec2 off = (vUv-.5)*.0016;
      c = vec3(texture(uMain, vUv+off).r, texture(uMain, vUv).g, texture(uMain, vUv-off).b);
    } else c = texture(uMain, vUv).rgb;
    if(uHasBloom > .5){
      // keep the event horizon black: bloom must not leak into the shadow
      float d = length((vUv - uBHc)*uRes);
      float hole = smoothstep(uBHr*.82, uBHr*1.08, d);
      c += texture(uBloom, vUv).rgb*uBloomI*mix(.06, 1., hole);
    }
    vec3 tmReal = aces(c*1.08);
    vec3 tmHolo = 1. - exp(-c*1.35);
    c = mix(tmHolo, tmReal, uReal);
    float v = smoothstep(1.25, .35, length((vUv-.5)*vec2(1.15,1.)));
    c *= mix(1., v, mix(.35, .75, uReal));
    if(uGrain > .5) c += (hash(vUv*uRes + fract(uTime)*91.7)-.5)*.035*uReal;
    o = vec4(c*uAlpha, uAlpha);
  }`;

  const P = (CG.Post = {
    ok: false,
    gl: null,
  });

  function compile(gl, type, src) {
    const s = gl.createShader(type);
    gl.shaderSource(s, src);
    gl.compileShader(s);
    if (!gl.getShaderParameter(s, gl.COMPILE_STATUS)) {
      throw new Error(gl.getShaderInfoLog(s) + '\n' + src.split('\n').map((l, i) => i + 1 + ': ' + l).join('\n'));
    }
    return s;
  }
  function programText(gl) {
    const p = gl.createProgram();
    gl.attachShader(p, compile(gl, gl.VERTEX_SHADER, VS_TEXT));
    gl.attachShader(p, compile(gl, gl.FRAGMENT_SHADER, FS_TEXT));
    gl.bindAttribLocation(p, 0, 'aPos');
    gl.bindAttribLocation(p, 1, 'aUv');
    gl.bindAttribLocation(p, 2, 'aAlpha');
    gl.linkProgram(p);
    if (!gl.getProgramParameter(p, gl.LINK_STATUS)) throw new Error(gl.getProgramInfoLog(p));
    const u = {};
    const n = gl.getProgramParameter(p, gl.ACTIVE_UNIFORMS);
    for (let i = 0; i < n; i++) { const info = gl.getActiveUniform(p, i); u[info.name] = gl.getUniformLocation(p, info.name); }
    return { p, u };
  }

  // upload new atlas regions (sub-rectangles only) and draw all HUD text quads
  P.drawText = function () {
    const t0 = performance.now();
    drawTextInner();
    const cpu = (P.cpu = P.cpu || {});
    cpu.text = Math.max(cpu.text || 0, performance.now() - t0);
  };
  function drawTextInner() {
    const gl = P.gl, D = CG.Draw;
    const q = D.textQuads;
    const atlas = D.atlas;
    gl.bindTexture(gl.TEXTURE_2D, P.atlasTex);
    gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, false);
    gl.pixelStorei(gl.UNPACK_PREMULTIPLY_ALPHA_WEBGL, true);
    if (P.atlasGen !== D.atlasGen) {
      gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, gl.RGBA, gl.UNSIGNED_BYTE, atlas);
      P.atlasGen = D.atlasGen;
      D.atlasDirty.length = 0;
    } else if (D.atlasDirty.length) {
      // WebGL2: upload just the touched region of the source canvas, merged into
      // one bounding rectangle per frame (one copy instead of one per label)
      let x0 = Infinity, y0 = Infinity, x1 = 0, y1 = 0;
      for (const [x, y, w, h] of D.atlasDirty) {
        x0 = Math.min(x0, x); y0 = Math.min(y0, y); x1 = Math.max(x1, x + w); y1 = Math.max(y1, y + h);
      }
      x0 = Math.max(0, x0); y0 = Math.max(0, y0); x1 = Math.min(atlas.width, x1); y1 = Math.min(atlas.height, y1);
      if (x1 > x0 && y1 > y0) {
        const img = D.atlasCtx.getImageData(x0, y0, x1 - x0, y1 - y0); // CPU canvas: cheap
        gl.texSubImage2D(gl.TEXTURE_2D, 0, x0, y0, gl.RGBA, gl.UNSIGNED_BYTE, img);
      }
      D.atlasDirty.length = 0;
    }
    gl.pixelStorei(gl.UNPACK_PREMULTIPLY_ALPHA_WEBGL, false);
    if (!q.n) return;
    const tp = P.progs.text;
    gl.bindFramebuffer(gl.FRAMEBUFFER, null);
    gl.viewport(0, 0, gl.drawingBufferWidth, gl.drawingBufferHeight);
    gl.useProgram(tp.p);
    gl.bindVertexArray(P.textVao);
    gl.bindBuffer(gl.ARRAY_BUFFER, P.textBuf);
    streamUpload('textCap', q.data, q.n * 30);
    gl.activeTexture(gl.TEXTURE0);
    gl.bindTexture(gl.TEXTURE_2D, P.atlasTex);
    gl.uniform1i(tp.u.uTex, 0);
    gl.uniform2f(tp.u.uRes, gl.drawingBufferWidth, gl.drawingBufferHeight);
    gl.enable(gl.BLEND);
    gl.blendEquation(gl.FUNC_ADD);
    gl.blendFunc(gl.ONE, gl.ONE_MINUS_SRC_ALPHA);
    gl.drawArrays(gl.TRIANGLES, 0, q.n * 6);
    gl.disable(gl.BLEND);
  }

  function programStar(gl) {
    const p = gl.createProgram();
    gl.attachShader(p, compile(gl, gl.VERTEX_SHADER, VS_STAR));
    gl.attachShader(p, compile(gl, gl.FRAGMENT_SHADER, FS_STAR));
    gl.bindAttribLocation(p, 0, 'aA');
    gl.bindAttribLocation(p, 1, 'aB');
    gl.bindAttribLocation(p, 2, 'aC');
    gl.linkProgram(p);
    if (!gl.getProgramParameter(p, gl.LINK_STATUS)) throw new Error(gl.getProgramInfoLog(p));
    const u = {};
    const n = gl.getProgramParameter(p, gl.ACTIVE_UNIFORMS);
    for (let i = 0; i < n; i++) { const info = gl.getActiveUniform(p, i); u[info.name] = gl.getUniformLocation(p, info.name); }
    return { p, u };
  }

  function program(gl, fs) {
    return programVF(gl, VS, fs);
  }
  function programVF(gl, vs, fs) {
    const p = gl.createProgram();
    gl.attachShader(p, compile(gl, gl.VERTEX_SHADER, vs));
    gl.attachShader(p, compile(gl, gl.FRAGMENT_SHADER, fs));
    gl.bindAttribLocation(p, 0, 'aPos');
    gl.bindAttribLocation(p, 1, 'aCol');
    gl.bindAttribLocation(p, 2, 'aWob');
    gl.linkProgram(p);
    if (!gl.getProgramParameter(p, gl.LINK_STATUS)) throw new Error(gl.getProgramInfoLog(p));
    const u = {};
    const n = gl.getProgramParameter(p, gl.ACTIVE_UNIFORMS);
    for (let i = 0; i < n; i++) {
      const info = gl.getActiveUniform(p, i);
      u[info.name] = gl.getUniformLocation(p, info.name);
    }
    return { p, u };
  }

  P.init = function (canvas) {
    try {
      const gl = canvas.getContext('webgl2', { premultipliedAlpha: true, alpha: true, antialias: false, preserveDrawingBuffer: false });
      if (!gl) return false;
      P.gl = gl;
      P.float = !!gl.getExtension('EXT_color_buffer_float');
      gl.getExtension('OES_texture_float_linear');
      P.progs = {
        main: program(gl, FS_MAIN),
        pre: program(gl, FS_PREFILTER),
        down: program(gl, FS_DOWN),
        up: program(gl, FS_UP),
        fin: program(gl, FS_FINAL),
        part: programVF(gl, VS_PART, FS_PART),
        sprite: programVF(gl, VS_SPRITE, FS_SPRITE),
        field: programVF(gl, VS_FIELD, FS_PART),
        star: programStar(gl),
        text: programText(gl),
      };
      P.textVao = gl.createVertexArray();
      gl.bindVertexArray(P.textVao);
      P.textBuf = gl.createBuffer();
      gl.bindBuffer(gl.ARRAY_BUFFER, P.textBuf);
      gl.enableVertexAttribArray(0); gl.vertexAttribPointer(0, 2, gl.FLOAT, false, 20, 0);
      gl.enableVertexAttribArray(1); gl.vertexAttribPointer(1, 2, gl.FLOAT, false, 20, 8);
      gl.enableVertexAttribArray(2); gl.vertexAttribPointer(2, 1, gl.FLOAT, false, 20, 16);
      P.atlasTex = makeTex(gl);
      P.atlasGen = -1;
      P.starVao = gl.createVertexArray();
      gl.bindVertexArray(P.starVao);
      P.starBuf = gl.createBuffer();
      gl.bindBuffer(gl.ARRAY_BUFFER, P.starBuf);
      for (let i = 0; i < 3; i++) {
        gl.enableVertexAttribArray(i);
        gl.vertexAttribPointer(i, 4, gl.FLOAT, false, 48, i * 16);
      }
      P.gbufs = new Map();
      P.spriteTex = new Map();
      P.spriteVao = gl.createVertexArray();
      gl.bindVertexArray(P.spriteVao);
      const sb = gl.createBuffer();
      gl.bindBuffer(gl.ARRAY_BUFFER, sb);
      gl.bufferData(gl.ARRAY_BUFFER, new Float32Array([-1, -1, 1, -1, -1, 1, 1, 1]), gl.STATIC_DRAW);
      gl.enableVertexAttribArray(0);
      gl.vertexAttribPointer(0, 2, gl.FLOAT, false, 0, 0);
      P.quadVao = gl.createVertexArray();
      gl.bindVertexArray(P.quadVao);
      const vb = gl.createBuffer();
      gl.bindBuffer(gl.ARRAY_BUFFER, vb);
      gl.bufferData(gl.ARRAY_BUFFER, new Float32Array([-1, -1, 3, -1, -1, 3]), gl.STATIC_DRAW);
      gl.enableVertexAttribArray(0);
      gl.vertexAttribPointer(0, 2, gl.FLOAT, false, 0, 0);
      P.texA = makeTex(gl);
      P.texB = makeTex(gl);
      P.targets = null;
      P.timer = gl.getExtension('EXT_disjoint_timer_query_webgl2');
      P.ok = true;
      return true;
    } catch (err) {
      console.error('[post] WebGL init failed', err);
      P.ok = false;
      return false;
    }
  };

  function makeTex(gl) {
    const t = gl.createTexture();
    gl.bindTexture(gl.TEXTURE_2D, t);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.LINEAR);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, gl.LINEAR);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE);
    return t;
  }
  function makeTarget(gl, w, h) {
    const tex = makeTex(gl);
    if (P.float) gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA16F, w, h, 0, gl.RGBA, gl.HALF_FLOAT, null);
    else gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA8, w, h, 0, gl.RGBA, gl.UNSIGNED_BYTE, null);
    const fb = gl.createFramebuffer();
    gl.bindFramebuffer(gl.FRAMEBUFFER, fb);
    gl.framebufferTexture2D(gl.FRAMEBUFFER, gl.COLOR_ATTACHMENT0, gl.TEXTURE_2D, tex, 0);
    return { tex, fb, w, h };
  }
  function freeTarget(gl, t) {
    gl.deleteTexture(t.tex);
    gl.deleteFramebuffer(t.fb);
  }

  function ensureTargets(w, h, levels) {
    const gl = P.gl;
    const key = w + 'x' + h + 'x' + levels;
    if (P.targets && P.targets.key === key) return;
    if (P.targets) {
      freeTarget(gl, P.targets.main);
      freeTarget(gl, P.targets.part);
      P.targets.down.forEach((t) => freeTarget(gl, t));
      P.targets.up.forEach((t) => freeTarget(gl, t));
    }
    const main = makeTarget(gl, w, h);
    const part = makeTarget(gl, w, h);
    const down = [], up = [];
    let bw = w, bh = h;
    for (let i = 0; i < levels; i++) {
      bw = Math.max(1, bw >> 1);
      bh = Math.max(1, bh >> 1);
      down.push(makeTarget(gl, bw, bh));
      if (i < levels - 1) up.push(makeTarget(gl, bw, bh));
    }
    P.targets = { key, main, part, down, up };
  }

  function bgTexture(canvas, repeat) {
    const gl = P.gl;
    let t = P.spriteTex.get(canvas);
    if (t) return t;
    t = gl.createTexture();
    gl.bindTexture(gl.TEXTURE_2D, t);
    gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, false);
    gl.pixelStorei(gl.UNPACK_PREMULTIPLY_ALPHA_WEBGL, true);
    gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, gl.RGBA, gl.UNSIGNED_BYTE, canvas);
    gl.pixelStorei(gl.UNPACK_PREMULTIPLY_ALPHA_WEBGL, false);
    gl.generateMipmap(gl.TEXTURE_2D);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.LINEAR_MIPMAP_LINEAR);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, gl.LINEAR);
    const wrap = repeat ? gl.REPEAT : gl.CLAMP_TO_EDGE;
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, wrap);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, wrap);
    P.spriteTex.set(canvas, t);
    return t;
  }

  function fieldBuffer() {
    const gl = P.gl;
    if (P.fieldVao) return P.fieldVao;
    const F = CG.World.field;
    const d = new Float32Array(F.length * 7);
    F.forEach((f, i) => { d.set([f.r, f.a, f.b, f.c, f.s, 0, 0], i * 7); });
    const vao = gl.createVertexArray();
    gl.bindVertexArray(vao);
    const buf = gl.createBuffer();
    gl.bindBuffer(gl.ARRAY_BUFFER, buf);
    gl.bufferData(gl.ARRAY_BUFFER, d, gl.STATIC_DRAW);
    gl.enableVertexAttribArray(0); gl.vertexAttribPointer(0, 3, gl.FLOAT, false, 28, 0);
    gl.enableVertexAttribArray(1); gl.vertexAttribPointer(1, 4, gl.FLOAT, false, 28, 12);
    P.fieldVao = vao;
    return vao;
  }

  function spriteTexture(canvas) {
    const gl = P.gl;
    let t = P.spriteTex.get(canvas);
    if (t) return t;
    t = gl.createTexture();
    gl.bindTexture(gl.TEXTURE_2D, t);
    gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, false);
    gl.pixelStorei(gl.UNPACK_PREMULTIPLY_ALPHA_WEBGL, true); // matches canvas 'lighter' semantics
    gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, gl.RGBA, gl.UNSIGNED_BYTE, canvas);
    gl.pixelStorei(gl.UNPACK_PREMULTIPLY_ALPHA_WEBGL, false);
    gl.generateMipmap(gl.TEXTURE_2D);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.LINEAR_MIPMAP_LINEAR);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, gl.LINEAR);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE);
    P.spriteTex.set(canvas, t);
    return t;
  }

  function upload(tex, canvas, premul) {
    const gl = P.gl;
    gl.bindTexture(gl.TEXTURE_2D, tex);
    gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, true);
    gl.pixelStorei(gl.UNPACK_PREMULTIPLY_ALPHA_WEBGL, !!premul);
    gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, gl.RGBA, gl.UNSIGNED_BYTE, canvas);
    gl.pixelStorei(gl.UNPACK_PREMULTIPLY_ALPHA_WEBGL, false);
  }

  function draw(prog, target, setup) {
    const gl = P.gl;
    gl.bindVertexArray(P.quadVao);
    gl.useProgram(prog.p);
    if (target) {
      gl.bindFramebuffer(gl.FRAMEBUFFER, target.fb);
      gl.viewport(0, 0, target.w, target.h);
    } else {
      gl.bindFramebuffer(gl.FRAMEBUFFER, null);
      gl.viewport(0, 0, gl.drawingBufferWidth, gl.drawingBufferHeight);
    }
    setup(prog.u);
    gl.drawArrays(gl.TRIANGLES, 0, 3);
  }
  function bindTex(unit, tex, loc) {
    const gl = P.gl;
    gl.activeTexture(gl.TEXTURE0 + unit);
    gl.bindTexture(gl.TEXTURE_2D, tex);
    gl.uniform1i(loc, unit);
  }

  // grow-only dynamic buffers: re-allocate rarely, update with bufferSubData
  function streamUpload(capKey, data, floats) {
    const gl = P.gl;
    if ((P[capKey] || 0) < floats) {
      P[capKey] = Math.max(floats, 1024) * 2;
      gl.bufferData(gl.ARRAY_BUFFER, P[capKey] * 4, gl.DYNAMIC_DRAW);
    }
    gl.bufferSubData(gl.ARRAY_BUFFER, 0, data, 0, floats);
  }

  // ---- GPU timing (EXT_disjoint_timer_query_webgl2), only while P.timing is on
  P.gpu = {};
  P.gpuMax = {};
  const pendingQ = [];
  let tFrame = 0;
  function tBegin(name) {
    if (!P.timing || !P.timer || tFrame % 8 !== 0) return null;
    const gl = P.gl, q = gl.createQuery();
    gl.beginQuery(P.timer.TIME_ELAPSED_EXT, q);
    return { q, name };
  }
  function tEnd(t) {
    if (!t) return;
    P.gl.endQuery(P.timer.TIME_ELAPSED_EXT);
    pendingQ.push(t);
  }
  function tPoll() {
    const gl = P.gl;
    tFrame++;
    if (!P.timer || !pendingQ.length || tFrame % 8 !== 1) return;
    const disjoint = gl.getParameter(P.timer.GPU_DISJOINT_EXT);
    for (let i = pendingQ.length - 1; i >= 0; i--) {
      const t = pendingQ[i];
      if (!gl.getQueryParameter(t.q, gl.QUERY_RESULT_AVAILABLE)) continue;
      if (!disjoint) {
        const ms = gl.getQueryParameter(t.q, gl.QUERY_RESULT) / 1e6;
        const o = P.gpu[t.name];
        P.gpu[t.name] = o == null ? ms : o + (ms - o) * 0.05;
        P.gpuMax[t.name] = Math.max(P.gpuMax[t.name] || 0, ms);
      }
      gl.deleteQuery(t.q);
      pendingQ.splice(i, 1);
    }
  }

  function galaxyBuffer(cat, quality) {
    const gl = P.gl;
    const key = cat.id + ':' + quality;
    let b = P.gbufs.get(key);
    if (b) return b;
    const d = CG.Sprites.galaxyParticles(cat, quality);
    const vao = gl.createVertexArray();
    gl.bindVertexArray(vao);
    const buf = gl.createBuffer();
    gl.bindBuffer(gl.ARRAY_BUFFER, buf);
    gl.bufferData(gl.ARRAY_BUFFER, d.data, gl.STATIC_DRAW);
    const stride = 9 * 4;
    gl.enableVertexAttribArray(0); gl.vertexAttribPointer(0, 3, gl.FLOAT, false, stride, 0);
    gl.enableVertexAttribArray(1); gl.vertexAttribPointer(1, 4, gl.FLOAT, false, stride, 12);
    gl.enableVertexAttribArray(2); gl.vertexAttribPointer(2, 2, gl.FLOAT, false, stride, 28);
    b = { vao, buf, stars: d.starCount, dust: d.dustCount };
    P.gbufs.set(key, b);
    return b;
  }

  // g: { quality, list: [{ cat, center:[x,y], M:[m00,m01,m10,m11], nz:[x,y], spin, alpha, size }] }
  function renderGalaxies(g, target, time, field, stars) {
    const gl = P.gl;
    gl.bindFramebuffer(gl.FRAMEBUFFER, target.fb);
    gl.viewport(0, 0, target.w, target.h);
    gl.clearColor(0, 0, 0, 0);
    gl.clear(gl.COLOR_BUFFER_BIT);
    gl.enable(gl.BLEND);
    gl.blendFunc(gl.ONE, gl.ONE);
    gl.blendEquation(gl.FUNC_ADD);
    if (field) {
      const fp = P.progs.field, fu = fp.u;
      gl.useProgram(fp.p);
      gl.bindVertexArray(fieldBuffer());
      gl.uniform2f(fu.uRes, target.w, target.h);
      gl.uniform2f(fu.uCenter, field.center[0], field.center[1]);
      gl.uniform1f(fu.uZoom, field.zoom);
      gl.uniform1f(fu.uPY, field.py);
      gl.uniform1f(fu.uRot, field.rot);
      gl.uniform1f(fu.uFade, field.fade);
      gl.uniform1f(fu.uPr, field.pr);
      gl.uniform1f(fu.uSizeK, field.sizeK);
      gl.uniform1f(fu.uN, field.n);
      gl.uniform3fv(fu['uCols[0]'], field.cols);
      gl.drawArrays(gl.POINTS, 0, CG.World.field.length);
    }
    const prog = P.progs.part;
    gl.useProgram(prog.p);
    const u = prog.u;
    gl.uniform2f(u.uRes, target.w, target.h);
    gl.uniform1f(u.uTime, time);
    for (const it of g.list) {
      if (it.sprite) {
        const sp = P.progs.sprite;
        gl.useProgram(sp.p);
        gl.bindVertexArray(P.spriteVao);
        gl.blendEquation(gl.FUNC_ADD);
        gl.activeTexture(gl.TEXTURE0);
        gl.bindTexture(gl.TEXTURE_2D, spriteTexture(it.sprite));
        gl.uniform1i(sp.u.uTex, 0);
        gl.uniform2f(sp.u.uRes, target.w, target.h);
        gl.uniform2f(sp.u.uCenter, it.center[0], it.center[1]);
        gl.uniformMatrix2fv(sp.u.uM, false, [it.M[0], it.M[2], it.M[1], it.M[3]]);
        gl.uniform1f(sp.u.uAlpha, it.alpha);
        gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4);
        gl.useProgram(prog.p);
        continue;
      }
      const b = galaxyBuffer(it.cat, g.quality);
      gl.bindVertexArray(b.vao);
      gl.uniform2f(u.uCenter, it.center[0], it.center[1]);
      // GLSL mat2 is column-major
      gl.uniformMatrix2fv(u.uM, false, [it.M[0], it.M[2], it.M[1], it.M[3]]);
      gl.uniform2f(u.uNz, it.nz[0], it.nz[1]);
      gl.uniform1f(u.uSpin, it.spin);
      gl.uniform1f(u.uAlpha, it.alpha);
      gl.uniform1f(u.uSize, it.size);
      gl.blendEquation(gl.FUNC_ADD);
      gl.drawArrays(gl.POINTS, 0, b.stars);
      if (b.dust) {
        gl.blendEquation(gl.FUNC_REVERSE_SUBTRACT); // dust absorbs light
        gl.drawArrays(gl.POINTS, b.stars, b.dust);
      }
    }
    gl.blendEquation(gl.FUNC_ADD);
    if (stars && stars.count) {
      const sp = P.progs.star;
      gl.useProgram(sp.p);
      gl.bindVertexArray(P.starVao);
      gl.bindBuffer(gl.ARRAY_BUFFER, P.starBuf);
      streamUpload('starCap', stars.data, stars.count * 12);
      gl.uniform2f(sp.u.uRes, target.w, target.h);
      gl.uniform1f(sp.u.uHolo, stars.holo ? 1 : 0);
      gl.uniform1f(sp.u.uTime, time);
      gl.drawArrays(gl.POINTS, 0, stars.count);
    }
    gl.disable(gl.BLEND);
  }

  // p: { sceneA, sceneB, bh:{x,y,rs} in scene px (top-left origin), time, content, alpha, hunger,
  //      search, real, wave, waveOn, lens, bloomLevels, bloomI, thr, grain, ca }
  P.render = function (p) {
    const gl = P.gl;
    const w = p.sceneA.width, h = p.sceneA.height;
    const levels = p.bloomLevels;
    ensureTargets(w, h, Math.max(levels, 1));
    const T = P.targets;

    tPoll();
    const cpu = (P.cpu = P.cpu || {});
    let tc = performance.now();
    const mark = (k) => { const n = performance.now(); cpu[k] = Math.max(cpu[k] || 0, n - tc); tc = n; };
    let tq = tBegin('upload');
    upload(P.texA, p.sceneA, !!p.bg);
    if (p.waveOn && p.sceneB) upload(P.texB, p.sceneB);
    tEnd(tq);
    mark('upload');
    const partOn = !!((p.galaxies && p.galaxies.list.length) || p.field || (p.stars && p.stars.count));
    tq = tBegin('galaxies');
    if (partOn) renderGalaxies(p.galaxies || { list: [] }, T.part, p.time, p.field, p.stars);
    tEnd(tq);
    mark('galaxies');
    tq = tBegin('main');

    draw(P.progs.main, T.main, (u) => {
      bindTex(0, P.texA, u.uA);
      bindTex(1, P.texB, u.uB);
      bindTex(2, T.part.tex, u.uP);
      gl.uniform1f(u.uPOn, partOn ? 1 : 0);
      gl.uniform1f(u.uPIn, partOn ? p.galaxies.inside : 0);
      gl.uniform1f(u.uPOut, partOn ? p.galaxies.outside : 0);
      gl.uniform1f(u.uRT, p.rt ? 1 : 0);
      gl.uniform1f(u.uRTSteps, p.rt ? p.rt.steps : 0);
      gl.uniform1f(u.uRTRad, p.rt ? p.rt.radius : 0);
      gl.uniform1f(u.uRTStep, p.rt ? p.rt.step : 0.1);
      gl.uniform2f(u.uRes, w, h);
      gl.uniform3f(u.uBH, p.bh.x, h - p.bh.y, p.bh.rs);
      const bg = p.bg;
      gl.uniform1f(u.uBgOn, bg ? 1 : 0);
      if (bg) {
        bg.tiles.forEach((t, i) => bindTex(3 + i, bgTexture(t.canvas, true), u['uT' + i]));
        gl.uniform4fv(u['uTile[0]'], bg.tiles.flatMap((t) => [t.k, t.bx, t.by, t.a]));
        if (bg.neb) { bindTex(6, bgTexture(bg.neb.canvas, false), u.uNeb); gl.uniform4f(u.uNebRect, ...bg.neb.rect); gl.uniform1f(u.uNebA, bg.neb.a); }
        else { bindTex(6, P.texB, u.uNeb); gl.uniform1f(u.uNebA, 0); }
        gl.uniform3f(u.uBase, ...bg.base);
        gl.uniform4f(u.uGlow, ...bg.glow); gl.uniform3f(u.uGlowCol, ...bg.glowCol);
        gl.uniform4f(u.uHaze, ...bg.haze); gl.uniform3f(u.uHazeCol, ...bg.hazeCol);
        gl.uniform4f(u.uCore, ...bg.core); gl.uniform3f(u.uCoreCol, ...bg.coreCol);
        gl.uniform1f(u.uPY, bg.py);
        gl.uniform4f(u.uGrid, ...bg.grid); gl.uniform4f(u.uGrid2, ...bg.grid2);
      } else {
        for (let i = 0; i < 3; i++) bindTex(3 + i, P.texB, u['uT' + i]);
        bindTex(6, P.texB, u.uNeb);
      }
      gl.uniform1f(u.uTime, p.time);
      gl.uniform1f(u.uContent, p.content);
      gl.uniform1f(u.uHunger, p.hunger);
      gl.uniform1f(u.uSearch, p.search);
      gl.uniform1f(u.uReal, p.real);
      gl.uniform1f(u.uWave, p.wave);
      gl.uniform1f(u.uWaveOn, p.waveOn ? 1 : 0);
      gl.uniform1f(u.uLens, p.lens ? 1 : 0);
      gl.uniform1f(u.uLensK, p.lensK);
    });

    tEnd(tq);
    mark('main');
    tq = tBegin('bloom');
    let bloomTex = null;
    if (levels > 0) {
      draw(P.progs.pre, T.down[0], (u) => {
        bindTex(0, T.main.tex, u.uTex);
        gl.uniform2f(u.uTexel, 1 / w, 1 / h);
        gl.uniform1f(u.uThr, p.thr);
      });
      for (let i = 1; i < levels; i++) {
        const src = T.down[i - 1];
        draw(P.progs.down, T.down[i], (u) => {
          bindTex(0, src.tex, u.uTex);
          gl.uniform2f(u.uTexel, 1 / src.w, 1 / src.h);
        });
      }
      let cur = T.down[levels - 1];
      for (let i = levels - 2; i >= 0; i--) {
        const dst = T.up[i];
        const src = cur;
        draw(P.progs.up, dst, (u) => {
          bindTex(0, src.tex, u.uTex);
          bindTex(1, T.down[i].tex, u.uBase);
          gl.uniform2f(u.uTexel, 1 / src.w, 1 / src.h);
        });
        cur = dst;
      }
      bloomTex = cur.tex;
    }

    tEnd(tq);
    mark('bloom');
    tq = tBegin('final');
    draw(P.progs.fin, null, (u) => {
      bindTex(0, T.main.tex, u.uMain);
      bindTex(1, bloomTex || T.main.tex, u.uBloom);
      gl.uniform1f(u.uBloomI, p.bloomI);
      gl.uniform1f(u.uHasBloom, bloomTex ? 1 : 0);
      gl.uniform1f(u.uReal, p.real);
      gl.uniform1f(u.uGrain, p.grain ? 1 : 0);
      gl.uniform1f(u.uCA, p.ca ? 1 : 0);
      gl.uniform1f(u.uAlpha, p.alpha);
      gl.uniform1f(u.uTime, p.time);
      gl.uniform2f(u.uRes, gl.drawingBufferWidth, gl.drawingBufferHeight);
      gl.uniform2f(u.uBHc, p.bh.x / w, 1 - p.bh.y / h);
      gl.uniform1f(u.uBHr, p.bh.rs * (gl.drawingBufferWidth / w));
    });
    tEnd(tq);
    mark('final');
  };
})();
