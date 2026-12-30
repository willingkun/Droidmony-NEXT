#version 450
// the bell curve from top to bottom, straight into the picture that was asked for; then its colours
#ifndef HPS_SET
#define HPS_SET 5
#endif
layout(set=HPS_SET,binding=0) uniform sampler2D src; layout(location=0) out vec4 o;
layout(push_constant) uniform P { vec4 from; ivec2 size; ivec2 taps; vec2 sigma; vec2 look; vec4 mask; ivec2 at; int flip; } p;
void main(){ vec2 c=gl_FragCoord.xy-vec2(p.at),px=1/vec2(textureSize(src,0)); if(p.flip!=0)c.y=float(p.size.y)-c.y; float k=-.5/(p.sigma.y*p.sigma.y),n=1,m=float(p.size.y)-.5; vec4 s=textureLod(src,c*px,0);
 float e1=exp(k),e2=e1*e1,g=1.0,stepw=e1;
 for(int i=1;i<=p.taps.y;i+=2){ float a=g*stepw; stepw*=e2; float b=a*stepw; stepw*=e2; g=b; float w=a+b; if(w<1e-5)break; float d=float(i)+b/w; s+=w*(textureLod(src,vec2(c.x,min(c.y+d,m))*px,0)+textureLod(src,vec2(c.x,max(c.y-d,.5))*px,0)); n+=2*w; }
 s/=n; float l=dot(s.rgb,vec3(.213,.715,.072)); s.rgb=max((l+(s.rgb-l)*p.look.x)*p.look.y,vec3(0)); o=vec4(mix(s.rgb,p.mask.rgb*s.a,p.mask.a),s.a); }
