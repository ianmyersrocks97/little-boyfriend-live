const fs=require('fs');const {chromium}=require(process.env.PLAYWRIGHT||'D:/Repos/myr5-e2e/node_modules/playwright');
// Usage: node render.js [frameId|all] [livePhoto] [--depth]   (--depth: staggered per-layer zoom strip of the depth build -> docs/evidence/ms-depth/)
// Without --depth: the old rigid zoom steps. Default PLAYWRIGHT=D:/Repos/myr5-e2e/node_modules/playwright   (PLAYWRIGHT env = path to playwright module)
const root=require('path').resolve(__dirname,'../..').split(String.fromCharCode(92)).join('/')+'/';const ARGS=process.argv.slice(2).filter(a=>!a.startsWith('--'));const FIDS=ARGS[0]==='all'?['dollhouse','birdhouse','mason_jar','cardboard_box']:[ARGS[0]||'dollhouse'];const LIVE=ARGS[1]||root+'docs/fixtures/fixture-lb.png';
const src=fs.readFileSync(root+'app/src/main/java/com/mominc/lbf/GlassFilter.kt','utf8');
const grab=n=>{const a=src.indexOf('const val '+n+' = """')+('const val '+n+' = """').length;return src.slice(a,src.indexOf('"""',a))};
const VERT=grab('VERT'),CF=grab('COMPOSE_FRAG'),FF=grab('FINAL_FRAG'),BF=grab('BLUR_FRAG');const DEPTH=process.argv.includes('--depth');
const b64=(p,m)=>'data:'+m+';base64,'+fs.readFileSync(p).toString('base64');
(async()=>{
const b=await chromium.launch({args:['--use-angle=swiftshader','--enable-unsafe-swiftshader']});
for(const FID of FIDS){const L=JSON.parse(fs.readFileSync(root+'app/src/main/assets/frames/'+FID+'/layout.json'));const fr=root+'app/src/main/assets/frames/'+FID+'/';
const pg=await b.newPage();
const errs=[];pg.on('console',m=>errs.push(m.text()));
await pg.setContent('<canvas id=c width=360 height=640></canvas>');
const res=await pg.evaluate(async({VERT,CF,FF,BF,DEPTH,live,fS,fB,fM,fD,L})=>{
const gl=document.getElementById('c').getContext('webgl',{preserveDrawingBuffer:true});const log=[];
function prog(f){const mk=(t,s)=>{const x=gl.createShader(t);gl.shaderSource(x,s);gl.compileShader(x);if(!gl.getShaderParameter(x,gl.COMPILE_STATUS))log.push('ERR '+gl.getShaderInfoLog(x));return x};
const p=gl.createProgram();gl.attachShader(p,mk(gl.VERTEX_SHADER,VERT));gl.attachShader(p,mk(gl.FRAGMENT_SHADER,f));gl.bindAttribLocation(p,0,'aPosition');gl.bindAttribLocation(p,1,'aTextureCoord');gl.linkProgram(p);if(!gl.getProgramParameter(p,gl.LINK_STATUS))log.push('LINK '+gl.getProgramInfoLog(p));return p}
const pc=prog(CF),pf=prog(FF),pb=DEPTH?prog(BF):null;
const vb=gl.createBuffer();gl.bindBuffer(gl.ARRAY_BUFFER,vb);gl.bufferData(gl.ARRAY_BUFFER,new Float32Array([-1,-1,0,0,1,-1,1,0,-1,1,0,1,1,1,1,1]),gl.STATIC_DRAW);
gl.enableVertexAttribArray(0);gl.vertexAttribPointer(0,2,gl.FLOAT,false,16,0);gl.enableVertexAttribArray(1);gl.vertexAttribPointer(1,2,gl.FLOAT,false,16,8);
const img=u=>new Promise(r=>{const i=new Image();i.onload=()=>r(i);i.src=u});
function tex(i,flip){const t=gl.createTexture();gl.bindTexture(gl.TEXTURE_2D,t);gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL,flip);gl.pixelStorei(gl.UNPACK_PREMULTIPLY_ALPHA_WEBGL,false);gl.texImage2D(gl.TEXTURE_2D,0,gl.RGBA,gl.RGBA,gl.UNSIGNED_BYTE,i);gl.texParameteri(gl.TEXTURE_2D,gl.TEXTURE_MIN_FILTER,gl.LINEAR);gl.texParameteri(gl.TEXTURE_2D,gl.TEXTURE_MAG_FILTER,gl.LINEAR);gl.texParameteri(gl.TEXTURE_2D,gl.TEXTURE_WRAP_S,gl.CLAMP_TO_EDGE);gl.texParameteri(gl.TEXTURE_2D,gl.TEXTURE_WRAP_T,gl.CLAMP_TO_EDGE);return t}
// live: camera textures are bottom-up (v=0 bottom) -> flip on upload
const tl=tex(await img(live),true),ts=tex(await img(fS),false),tb=tex(await img(fB),false),tm=tex(await img(fM),false);
const W=360,H=640;
const fbt=gl.createTexture();gl.bindTexture(gl.TEXTURE_2D,fbt);gl.texImage2D(gl.TEXTURE_2D,0,gl.RGBA,W,H,0,gl.RGBA,gl.UNSIGNED_BYTE,null);gl.texParameteri(gl.TEXTURE_2D,gl.TEXTURE_MIN_FILTER,gl.LINEAR);gl.texParameteri(gl.TEXTURE_2D,gl.TEXTURE_MAG_FILTER,gl.LINEAR);gl.texParameteri(gl.TEXTURE_2D,gl.TEXTURE_WRAP_S,gl.CLAMP_TO_EDGE);gl.texParameteri(gl.TEXTURE_2D,gl.TEXTURE_WRAP_T,gl.CLAMP_TO_EDGE);
const fb=gl.createFramebuffer();gl.bindFramebuffer(gl.FRAMEBUFFER,fb);gl.framebufferTexture2D(gl.FRAMEBUFFER,gl.COLOR_ATTACHMENT0,gl.TEXTURE_2D,fbt,0);
const fvx=L.neutral.u1-L.neutral.u0,fvy=1/1.04,fcx=(L.neutral.u0+L.neutral.u1)/2;
const ex=L.aperture.rx/fvx,ey=L.aperture.ry/fvy;const ms=Math.min(3,Math.max(1,1.03*.5*Math.max(1/ex,1/ey)));
const oax=.5+(L.aperture.cx-fcx)/fvx,oay=.5+(L.aperture.cy-.5)/fvy;
const out=[];
if(DEPTH){
 const tD=tex(await img(fD),false),mk=(w,h)=>{const t=gl.createTexture();gl.bindTexture(gl.TEXTURE_2D,t);gl.texImage2D(gl.TEXTURE_2D,0,gl.RGBA,w,h,0,gl.RGBA,gl.UNSIGNED_BYTE,null);for(const[k,v]of[[gl.TEXTURE_MIN_FILTER,gl.LINEAR],[gl.TEXTURE_MAG_FILTER,gl.LINEAR],[gl.TEXTURE_WRAP_S,gl.CLAMP_TO_EDGE],[gl.TEXTURE_WRAP_T,gl.CLAMP_TO_EDGE]])gl.texParameteri(gl.TEXTURE_2D,k,v);const f=gl.createFramebuffer();gl.bindFramebuffer(gl.FRAMEBUFFER,f);gl.framebufferTexture2D(gl.FRAMEBUFFER,gl.COLOR_ATTACHMENT0,gl.TEXTURE_2D,t,0);return{t,f,w,h}};
 const lv=[];let lw=W,lh=H;for(let i=0;i<4;i++){lw=Math.max(1,lw>>1);lh=Math.max(1,lh>>1);lv.push([mk(lw,lh),mk(lw,lh)])}
 // mirrors DepthMath.kt (value/easeOutCubic/anchorCentre/cameraCover) and the GlassFilter.kt uniform setup
 const ease=u=>1-Math.pow(1-Math.min(1,Math.max(0,u)),3),val=(a,b,d,du,t)=>a+(b-a)*ease((t-d)/du),anc=(m,a)=>a*(1-1/m)+.5/m;
 const apW=2*L.aperture.rx/fvx,apShort=Math.min(2*L.aperture.rx,2*L.aperture.ry*L.h/L.w),capW=.03*apShort,cover=1/(1-2*.03*.2*apW);
 const ax=.5+(L.aperture.cx-fcx)/fvx,ay=.5+(L.aperture.cy-.5)/fvy,ps=Math.min(W,H)/720,u=(p,n)=>gl.getUniformLocation(p,n);
 const sheet=document.createElement('canvas');sheet.width=W*5;sheet.height=H;const sc=sheet.getContext('2d');const steps=[0,150,300,500,950];
 const info=[];
 for(const[i,t]of steps.entries()){
  const rim=val(1.10,1,0,480,t),wall=val(1.16,1,30,570,t),cam=cover*val(1.45,1,100,850,t),bl=val(34,0,180,750,t),rev=.8+.2*ease((t-30)/570);info.push({t,rim:+rim.toFixed(3),wall:+wall.toFixed(3),cam:+cam.toFixed(3),blurPx:+bl.toFixed(1)});
  gl.useProgram(pc);gl.bindFramebuffer(gl.FRAMEBUFFER,fb);gl.viewport(0,0,W,H);
  gl.activeTexture(gl.TEXTURE0);gl.bindTexture(gl.TEXTURE_2D,tl);gl.uniform1i(u(pc,'uLive'),0);
  gl.uniform1f(u(pc,'uFrame'),1);gl.uniform2f(u(pc,'uC'),.5,.5);gl.uniform2f(u(pc,'uCz'),anc(cam,ax),anc(cam,ay));gl.uniform1f(u(pc,'uS'),.6);gl.uniform1f(u(pc,'uZ'),cam);
  gl.uniform1f(u(pc,'uAspect'),W/H);gl.uniform1f(u(pc,'uK'),.1);gl.uniform1f(u(pc,'uR2Max'),.25*(W/H)**2+.25);gl.uniform1f(u(pc,'uHas'),0);gl.uniform2f(u(pc,'uPar'),0,0);gl.uniform2f(u(pc,'uCamSh'),0,0);
  gl.drawArrays(gl.TRIANGLE_STRIP,0,4);
  let src=fbt;gl.useProgram(pb);for(const[a,b]of lv){for(const[dst,tx,dx,dy]of[[a,src,2/a.w,0],[b,a.t,0,2/a.h]]){gl.bindFramebuffer(gl.FRAMEBUFFER,dst.f);gl.viewport(0,0,dst.w,dst.h);gl.activeTexture(gl.TEXTURE0);gl.bindTexture(gl.TEXTURE_2D,tx);gl.uniform1i(u(pb,'uTex'),0);gl.uniform2f(u(pb,'uDir'),dx,dy);gl.drawArrays(gl.TRIANGLE_STRIP,0,4)}src=b.t}
  gl.useProgram(pf);gl.bindFramebuffer(gl.FRAMEBUFFER,null);gl.viewport(0,0,W,H);
  gl.activeTexture(gl.TEXTURE0);gl.bindTexture(gl.TEXTURE_2D,fbt);gl.uniform1i(u(pf,'s0'),0);
  lv.forEach(([a,b],k)=>{gl.activeTexture(gl.TEXTURE1+k);gl.bindTexture(gl.TEXTURE_2D,b.t);gl.uniform1i(u(pf,'s'+(k+1)),1+k)});
  [[5,ts,'fS'],[6,tb,'fB'],[7,tm,'fM'],[8,tD,'fD']].forEach(([k,tx,n])=>{gl.activeTexture(gl.TEXTURE0+k);gl.bindTexture(gl.TEXTURE_2D,tx);gl.uniform1i(u(pf,n),k)});
  gl.uniform1f(u(pf,'uF'),bl/34*4);gl.uniform1f(u(pf,'uD'),bl/34);gl.uniform1f(u(pf,'uAspect'),W/H);gl.uniform1f(u(pf,'uFr'),1);
  gl.uniform2f(u(pf,'uFc'),fcx,.5);gl.uniform2f(u(pf,'uFv'),fvx,fvy);gl.uniform2f(u(pf,'uFsh'),0,0);gl.uniform2f(u(pf,'uZc'),anc(rim,ax),anc(rim,ay));gl.uniform1f(u(pf,'uZ'),rim);
  gl.uniform4f(u(pf,'uAp'),L.aperture.cx,L.aperture.cy,L.aperture.rx,L.aperture.ry);gl.uniform2f(u(pf,'uBl'),.75,.2);gl.uniform4f(u(pf,'uTint'),0,1,0,0);
  gl.uniform1f(u(pf,'uDp'),1);gl.uniform1f(u(pf,'uWz'),wall);gl.uniform2f(u(pf,'uWc'),anc(wall,ax),anc(wall,ay));gl.uniform2f(u(pf,'uWsh'),0,0);
  gl.uniform4f(u(pf,'uDa'),.07,.5*18*ps,.10,capW/apShort+.02);gl.uniform4f(u(pf,'uDb'),.5,.045,.4,.20);gl.uniform4f(u(pf,'uDc'),apShort,L.w/L.h,rev,Math.min(1,6*fvx/(.016*720)));
  gl.drawArrays(gl.TRIANGLE_STRIP,0,4);
  out.push(document.getElementById('c').toDataURL('image/png'));sc.drawImage(document.getElementById('c'),i*W,0);
 }
 out.push(sheet.toDataURL('image/png'));
 return {log,ms:0,out,info,err:gl.getError()};
}
for(const e of [0,.25,.5,.75,1]){ const m=Math.exp((1-e)*Math.log(ms)),t=ms-1<1e-4?0:(m-1)/(ms-1),cx=.5+(oax-.5)*t,cy=.5+(oay-.5)*t;
 gl.useProgram(pc);gl.bindFramebuffer(gl.FRAMEBUFFER,fb);gl.viewport(0,0,W,H);
 gl.activeTexture(gl.TEXTURE0);gl.bindTexture(gl.TEXTURE_2D,tl);gl.uniform1i(gl.getUniformLocation(pc,'uLive'),0);
 const u=(p,n)=>gl.getUniformLocation(p,n);
 gl.uniform1f(u(pc,'uFrame'),1);gl.uniform2f(u(pc,'uC'),.5,.5);gl.uniform2f(u(pc,'uCz'),cx,cy);gl.uniform1f(u(pc,'uS'),.6);gl.uniform1f(u(pc,'uZ'),m);
 gl.uniform1f(u(pc,'uAspect'),W/H);gl.uniform1f(u(pc,'uK'),.1);gl.uniform1f(u(pc,'uR2Max'),.25*(W/H)**2+.25);gl.uniform1f(u(pc,'uHas'),0);gl.uniform2f(u(pc,'uPar'),0,0);
 gl.drawArrays(gl.TRIANGLE_STRIP,0,4);
 gl.useProgram(pf);gl.bindFramebuffer(gl.FRAMEBUFFER,null);gl.viewport(0,0,W,H);
 for(let i=0;i<5;i++){gl.activeTexture(gl.TEXTURE0+i);gl.bindTexture(gl.TEXTURE_2D,fbt);gl.uniform1i(u(pf,'s'+i),i)}
 [[5,ts,'fS'],[6,tb,'fB'],[7,tm,'fM']].forEach(([i,t,n])=>{gl.activeTexture(gl.TEXTURE0+i);gl.bindTexture(gl.TEXTURE_2D,t);gl.uniform1i(u(pf,n),i)});
 gl.uniform1f(u(pf,'uF'),0);gl.uniform1f(u(pf,'uD'),1-e);gl.uniform1f(u(pf,'uAspect'),W/H);gl.uniform1f(u(pf,'uFr'),1);
 gl.uniform2f(u(pf,'uFc'),fcx,.5);gl.uniform2f(u(pf,'uFv'),fvx,fvy);gl.uniform2f(u(pf,'uFsh'),0,0);gl.uniform2f(u(pf,'uZc'),cx,cy);gl.uniform1f(u(pf,'uZ'),m);
 gl.uniform4f(u(pf,'uAp'),L.aperture.cx,L.aperture.cy,L.aperture.rx,L.aperture.ry);gl.uniform2f(u(pf,'uBl'),.75,.2);gl.uniform4f(u(pf,'uTint'),0,1,0,0);
 gl.drawArrays(gl.TRIANGLE_STRIP,0,4);
 out.push(document.getElementById('c').toDataURL('image/png'));
}
return {log,ms,out,err:gl.getError()};
},{VERT,CF,FF,BF,DEPTH,fD:b64(fr+'sdf.png','image/png'),live:b64(LIVE,LIVE.endsWith('.png')?'image/png':'image/jpeg'),fS:b64(fr+'frame.webp','image/webp'),fB:b64(fr+'blur.webp','image/webp'),fM:b64(fr+'mask.png','image/png'),L});
console.log(FID,'shader log:',JSON.stringify(res.log),'mStart',res.ms,'glerr',res.err,res.info?JSON.stringify(res.info):'');
if(DEPTH){const od=root+'docs/evidence/ms-depth/';fs.mkdirSync(od,{recursive:true});['t000','t150','t300','t500','t950'].forEach((n,i)=>fs.writeFileSync(od+FID+'_'+n+'.png',Buffer.from(res.out[i].split(',')[1],'base64')));fs.writeFileSync(od+FID+'_strip.png',Buffer.from(res.out[5].split(',')[1],'base64'))}
else{const od=root+'docs/evidence/frame-zoom/';fs.mkdirSync(od,{recursive:true});['e0_mStart','e25','e50','e75','e100_m1'].forEach((n,i)=>fs.writeFileSync(od+FID+'_'+n+'.png',Buffer.from(res.out[i].split(',')[1],'base64')))}
await pg.close();}
await b.close();})();
