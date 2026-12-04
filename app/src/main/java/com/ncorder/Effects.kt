package com.ncorder

// Every effect is one GLSL function: vec3 effect(vec2 uv). uv is 0..1 in the upright picture.
// cam(uv) reads the camera (with sharpening), hist(uv) reads the previous finished frame (for trails).
object Effects {
    val names = listOf(
        "Normal", "TimeStop", "Sandevistan", "LSD", "Tilted Cartridge",
        "Incredibly basic and not fun VHS", "Incredibly basic and not fun CRT",
        "Incredibly basic and not fun Game Boy", "Incredibly basic and not fun Night Vision",
        "Incredibly basic and not fun Thermal Camera", "Incredibly basic and not fun Pixelation",
        "Incredibly basic and not fun Old Film"
    )

    const val VERT = """
attribute vec2 aPos; varying vec2 vUv;
void main(){ vUv=aPos*.5+.5; gl_Position=vec4(aPos,0.,1.); }"""

    const val BLIT = """
precision mediump float; varying vec2 vUv; uniform sampler2D uT;
void main(){ gl_FragColor=texture2D(uT,vUv); }"""

    private const val COMMON = """#extension GL_OES_EGL_image_external : require
precision highp float;
varying vec2 vUv;
uniform samplerExternalOES uCam; uniform sampler2D uHist;
uniform mat4 uTex; uniform mat2 uRot; uniform float uMir;
uniform float uTime; uniform vec2 uRes;
uniform float uBri, uCon, uSat, uSharp;
vec3 camRaw(vec2 uv){
  vec2 p=uv-.5; p.x*=uMir; vec2 q=uRot*p+.5;
  return texture2D(uCam,(uTex*vec4(q,0.,1.)).xy).rgb;
}
vec3 cam(vec2 uv){
  vec3 c=camRaw(uv);
  if(uSharp>.01){
    vec2 d=1./uRes;
    vec3 n=(camRaw(uv+vec2(d.x,0.))+camRaw(uv-vec2(d.x,0.))+camRaw(uv+vec2(0.,d.y))+camRaw(uv-vec2(0.,d.y)))*.25;
    c+=(c-n)*uSharp*2.5;
  }
  return c;
}
vec3 hist(vec2 uv){ return texture2D(uHist,clamp(uv,0.,1.)).rgb; }
float hash(vec2 p){ return fract(sin(dot(p,vec2(127.1,311.7)))*43758.5453); }
float lum(vec3 c){ return dot(c,vec3(.299,.587,.114)); }
vec3 hue(vec3 c,float a){ vec3 k=vec3(.57735); float ca=cos(a),sa=sin(a); return c*ca+cross(k,c)*sa+k*dot(k,c)*(1.-ca); }
vec3 fin(vec3 c){ c=(c-.5)*uCon+.5+uBri; c=mix(vec3(lum(c)),c,uSat); return clamp(c,0.,1.); }
"""

    private val bodies = listOf(
        // Normal
        """vec3 effect(vec2 uv){ return cam(uv); }""",

        // TimeStop: inverted, drained world with shockwaves rolling out from the middle
        """vec3 effect(vec2 uv){
  vec2 p=(uv-.5)*vec2(uRes.x/uRes.y,1.); float r=length(p);
  float ph=fract(uTime/3.5), R=ph*1.5, d=r-R;
  float ring=exp(-d*d*260.)*(1.-ph);
  vec2 off=normalize(p+1e-4)*ring*.035;
  vec3 c=cam(uv+off);
  float g=lum(c);
  vec3 st=mix(vec3(1.-g),1.-c,.6);
  st=(st-.5)*1.35+.5; st*=vec3(.78,1.,.9);
  st+=ring*.9+pow(1.-ph,10.)*.18;
  st*=1.-.55*smoothstep(.35,.95,r);
  return st;
}""",

        // Sandevistan: cyan time-dilation with glowing afterimages of everything that moves
        """vec3 effect(vec2 uv){
  vec2 o=vec2(.006,0.);
  vec3 c=vec3(cam(uv+o).r,cam(uv).g,cam(uv-o).b);
  vec3 h=hist(uv);
  vec3 grade=c*vec3(.75,.95,1.15);
  vec3 ghost=vec3(h.b*.55+h.g*.2,h.g*.85,h.b*1.05+h.r*.2)*.93;
  float m=smoothstep(.04,.25,length(c-h));
  vec3 o2=max(grade,ghost);
  o2+=vec3(.05,.45,.55)*m*1.1;
  float s=hash(vec2(floor(uv.y*90.),floor(uTime*20.)));
  o2+=vec3(0.,.5,.6)*step(.985,s)*.35*(.5+m);
  float r=length(uv-.5);
  o2*=1.-.6*smoothstep(.4,.95,r); o2+=vec3(0.,.15,.25)*smoothstep(.45,.9,r);
  return o2;
}""",

        // LSD: wobbling world, cycling rainbow hues, glowing edges, drifting trails
        """vec3 effect(vec2 uv){
  float t=uTime; vec2 p=uv-.5; float r=length(p);
  vec2 w=uv+.012*vec2(sin(uv.y*16.+t*1.6),cos(uv.x*12.+t*1.2))+p*.04*sin(t*.8+r*9.);
  vec3 c=cam(w);
  float hh=t*.35+r*2.2+lum(c)*1.8;
  vec3 x=hue(c,hh); x=mix(vec3(lum(x)),x,2.4);
  vec2 d=1.5/uRes;
  float e=length(cam(w+vec2(d.x,0.))-cam(w-vec2(d.x,0.)))+length(cam(w+vec2(0.,d.y))-cam(w-vec2(0.,d.y)));
  vec3 rb=.5+.5*cos(6.2831*(vec3(0.,.33,.67)+t*.2+r*1.5));
  x+=rb*smoothstep(.05,.4,e)*1.3;
  vec3 tr=hue(hist(uv-p*.012),.25);
  return mix(x,tr,.5);
}""",

        // Tilted Cartridge: bursts of torn rows, swapped blocks, smeared textures and wrong colours
        """vec3 effect(vec2 uv){
  float t=uTime; float tb=floor(t*7.);
  float burst=step(.55,hash(vec2(tb,3.)));
  float sev=burst*(.4+.6*hash(vec2(tb,9.)));
  vec2 u=uv;
  float band=floor(uv.y*mix(12.,48.,hash(vec2(tb,1.))));
  u.x+=(hash(vec2(band,tb))-.5)*.35*sev*step(.55,hash(vec2(band,tb+4.)));
  vec2 cell=floor(uv*vec2(14.,9.)); float hc=hash(cell+tb);
  if(hc<.12*sev) u=fract(u+(vec2(hash(cell+1.),hash(cell+2.))-.5)*.5);
  if(hash(vec2(floor(uv.x*40.),tb))<.06*sev) u.y=floor(u.y*6.)/6.;
  vec3 c=cam(u);
  float pc=hash(cell+tb*1.3);
  if(pc<.1*sev) c=c.brg; else if(pc<.16*sev) c=vec3(lum(c))*vec3(1.,.2,.9); else if(pc<.2*sev) c=floor(c*3.)/3.;
  c.r=cam(u+vec2(.004*sev+.0008,0.)).r;
  c*=1.-.8*step(.97,hash(vec2(tb,7.)))*burst;
  return c;
}""",

        // VHS
        """vec3 effect(vec2 uv){
  float t=uTime; float ln=floor(uv.y*270.);
  float j=(hash(vec2(ln,floor(t*24.)))-.5)*.0035;
  float bot=smoothstep(.14,0.,uv.y);
  j+=bot*(hash(vec2(floor(uv.y*40.),floor(t*18.)))-.5)*.05;
  float roll=fract(t*.09); float bar=exp(-pow((uv.y-(1.-roll))*45.,2.));
  j+=bar*.012;
  vec2 u=vec2(uv.x+j,uv.y);
  vec3 c=vec3(cam(u+vec2(.0045,0.)).r,cam(u).g,cam(u-vec2(.0045,0.)).b);
  float g=lum(c); c=mix(vec3(g),c,.8); c*=vec3(1.05,1.,.92);
  c*=.9+.1*sin(uv.y*uRes.y*1.5);
  c+=(hash(uv*uRes+fract(t))-.5)*.12+bar*.18+bot*(hash(vec2(ln,t))*.25);
  c*=1.-.35*smoothstep(.4,1.,length(uv-.5)*1.4);
  return c;
}""",

        // CRT
        """vec3 effect(vec2 uv){
  vec2 p=uv*2.-1.; p*=1.+.12*dot(p,p)*vec2(.6,1.);
  vec2 u=p*.5+.5;
  if(u.x<0.||u.x>1.||u.y<0.||u.y>1.) return vec3(0.);
  vec3 c=vec3(cam(u+vec2(.0015,0.)).r,cam(u).g,cam(u-vec2(.0015,0.)).b);
  float ln=.8+.2*sin(u.y*min(uRes.y,480.)*3.14159);
  float m=mod(floor(u.x*uRes.x),3.);
  vec3 mask=vec3(.85)+.15*vec3(step(m,.5),step(abs(m-1.),.5),step(abs(m-2.),.5));
  c*=ln*mask*1.25;
  c+=pow(lum(c),3.)*.15;
  c*=1.-.45*dot(p,p)*.5; c*=.97+.03*sin(uTime*60.);
  return c;
}""",

        // Game Boy
        """vec3 effect(vec2 uv){
  vec2 gr=vec2(110.,110.*uRes.y/uRes.x); vec2 id=floor(uv*gr); vec2 c=(id+.5)/gr;
  float l=pow(max(lum(cam(c)),0.),.9)*1.15;
  float d=fract(52.9829189*fract(dot(id,vec2(.06711056,.00583715))))-.5;
  l=clamp(l+d*.28,0.,.999); float q=floor(l*4.);
  vec3 col=vec3(.06,.22,.06);
  if(q>.5) col=vec3(.19,.38,.19);
  if(q>1.5) col=vec3(.55,.67,.06);
  if(q>2.5) col=vec3(.61,.74,.06);
  vec2 f=fract(uv*gr); col*=.88+.12*smoothstep(0.,.25,min(f.x,f.y));
  return col;
}""",

        // Night Vision
        """vec3 effect(vec2 uv){
  vec3 c=cam(uv); float l=lum(c)*2.4+.04;
  l+=(hash(uv*uRes+uTime)-.5)*.3;
  float r=length((uv-.5)*vec2(uRes.x/uRes.y,1.));
  l*=1.-smoothstep(.45,.85,r);
  l*=.92+.08*sin(uv.y*uRes.y*1.2+uTime*8.);
  return vec3(.18,1.,.3)*l;
}""",

        // Thermal Camera
        """vec3 pal(float t){
  t=clamp(t,0.,1.);
  vec3 a=vec3(0.,0.,.15), b=vec3(.4,0.,.6), c=vec3(.9,.1,.1), d=vec3(1.,.8,0.), e=vec3(1.);
  if(t<.25) return mix(a,b,t/.25);
  if(t<.5) return mix(b,c,(t-.25)/.25);
  if(t<.75) return mix(c,d,(t-.5)/.25);
  return mix(d,e,(t-.75)/.25);
}
vec3 effect(vec2 uv){ return pal(lum(cam(uv))*1.1); }""",

        // Pixelation
        """vec3 effect(vec2 uv){ vec2 g=vec2(72.,72.*uRes.y/uRes.x); return cam((floor(uv*g)+.5)/g); }""",

        // Old Film
        """vec3 effect(vec2 uv){
  float t=uTime;
  vec2 u=uv+vec2((hash(vec2(floor(t*12.),1.))-.5)*.004,(hash(vec2(floor(t*12.),2.))-.5)*.004);
  float g=lum(cam(u)); vec3 s=g*vec3(1.1,.95,.75);
  s*=.85+.3*hash(vec2(floor(t*18.),3.));
  float sc=step(.997,hash(vec2(floor(uv.x*300.),floor(t*16.)))); s=mix(s,vec3(1.),sc*.7);
  s+=(hash(uv*uRes+t)-.5)*.14;
  float dust=step(.9992,hash(floor(uv*vec2(60.,34.))+floor(t*12.))); s*=1.-dust*.8;
  s*=1.-.6*smoothstep(.35,.9,length(uv-.5));
  return s;
}"""
    )

    fun fragment(i: Int): String = COMMON + bodies[i] + "\nvoid main(){ gl_FragColor=vec4(fin(effect(vUv)),1.); }"
}
