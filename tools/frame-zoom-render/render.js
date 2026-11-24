const fs=require('fs');const {chromium}=require(process.env.PLAYWRIGHT||'D:/Repos/myr5-e2e/node_modules/playwright');
// Usage: node render.js [frameId] [livePhoto]   (PLAYWRIGHT env = path to playwright module)
const root=require('path').resolve(__dirname,'../..').split(String.fromCharCode(92)).join('/')+'/';const FID=process.argv[2]||'dollhouse';const LIVE=process.argv[3]||root+'docs/fixtures/fixture-lb.png';
const src=fs.readFileSync(root+'app/src/main/java/com/mominc/lbf/GlassFilter.kt','utf8');
const grab=n=>{const a=src.indexOf('const val '+n+' = """')+('const val '+n+' = """').length;return src.slice(a,src.indexOf('"""',a))};
const VERT=grab('VERT'),CF=grab('COMPOSE_FRAG'),FF=grab('FINAL_FRAG');
const b64=(p,m)=>'data:'+m+';base64,'+fs.readFileSync(p).toString('base64');
const L=JSON.parse(fs.readFileSync(root+'app/src/main/assets/frames/'+FID+'/layout.json'));
const fr=root+'app/src/main/assets/frames/'+FID+'/';
(async()=>{
const b=await chromium.launch({args:['--use-angle=swiftshader','--enable-unsafe-swiftshader']});
const pg=await b.newPage();
const errs=[];pg.on('console',m=>errs.push(m.text()));
await pg.setContent('<canvas id=c width=360 height=640></canvas>');
const res=await pg.evaluate(async({VERT,CF,FF,live,fS,fB,fM,L})=>{
const gl=document.getElementById('c').getContext('webgl',{preserveDrawingBuffer:true});const log=[];
function prog(f){const mk=(t,s)=>{const x=gl.createShader(t);gl.shaderSource(x,s);gl.compileShader(x);if(!gl.getShaderParameter(x,gl.COMPILE_STATUS))log.push('ERR '+gl.getShaderInfoLog(x));return x};
const p=gl.createProgram();gl.attachShader(p,mk(gl.VERTEX_SHADER,VERT));gl.attachShader(p,mk(gl.FRAGMENT_SHADER,f));gl.bindAttribLocation(p,0,'aPosition');gl.bindAttribLocation(p,1,'aTextureCoord');gl.linkProgram(p);if(!gl.getProgramParameter(p,gl.LINK_STATUS))log.push('LINK '+gl.getProgramInfoLog(p));return p}
const pc=prog(CF),pf=prog(FF);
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
},{VERT,CF,FF,live:b64(LIVE,LIVE.endsWith('.png')?'image/png':'image/jpeg'),fS:b64(fr+'frame.webp','image/webp'),fB:b64(fr+'blur.webp','image/webp'),fM:b64(fr+'mask.png','image/png'),L});
console.log('shader log:',JSON.stringify(res.log),'mStart',res.ms,'glerr',res.err);
const od=root+'docs/evidence/frame-zoom/';fs.mkdirSync(od,{recursive:true});['e0_mStart','e25','e50','e75','e100_m1'].forEach((n,i)=>fs.writeFileSync(od+FID+'_'+n+'.png',Buffer.from(res.out[i].split(',')[1],'base64')));
await b.close();})();
