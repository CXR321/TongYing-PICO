// Original seated companion glove. Units are mm here, metres in the OBJ.
const fs=require('node:fs'), z=require('node:zlib'), path=require('node:path')
const dir=path.join(__dirname,'app/src/pointer/assets')
fs.mkdirSync(dir,{recursive:true})
const out=(name,data)=>fs.writeFileSync(path.join(dir,name),data)
const {sin,cos,PI,hypot}=Math
const rgb=['ffebdc','46577d','ffb465','0c1721','58fae2','fff7dc']
const word=n=>{const b=Buffer.alloc(4);b.writeUInt32BE(n);return b}
function chunk(k,b){
  const data=Buffer.concat([Buffer.from(k),b])
  return Buffer.concat([word(b.length),data,word(z.crc32(data))])
}
const pixels=[]
for(let y=0;y<192;y++){
  pixels.push(0)
  const color=Buffer.from(rgb[5-(y>>5)],'hex')
  const shade=Buffer.from(['ae6576','1a203b','813e2b','030812','155e73','897a95'][5-(y>>5)],'hex')
  for(let x=0;x<128;x++){
    const t=x/127,f=.12+.40*t+.34/(1+Math.exp(-55*(t-.43)))+.14/(1+Math.exp(-42*(t-.8)))
    for(let k=0;k<3;k++)pixels.push(Math.round(shade[k]+(color[k]-shade[k])*f))
  }
}
out('glove.png',Buffer.concat([Buffer.from('89504e470d0a1a0a','hex'),chunk('IHDR',Buffer.concat([word(128),word(192),Buffer.from([8,2,0,0,0])])),chunk('IDAT',z.deflateSync(Buffer.from(pixels))),chunk('IEND',Buffer.alloc(0))]))
let lines=[],n=0
function point(x,y,z,nx,ny,nz,color,flat=false){
  const l=hypot(nx,ny,nz)
  const brightness=flat?.99:.48+.43*(ny*.83-nx*.47-nz*.25)/l+.07*(1-Math.abs(nx)/l)
  lines.push('v '+[x,y,z].map(a=>(a/1000).toFixed(6)).join(' '),'vn '+[nx,ny,nz].map(a=>(a/l).toFixed(4)).join(' '),'vt '+brightness.toFixed(4)+' '+((color+.5)/6).toFixed(4))
  return ++n
}
const tri=(...ids)=>lines.push('f '+ids.map(i=>[i,i,i].join('/')).join(' '))
function save(name){out(name+'.obj',lines.join('\n')+'\n');lines=[];n=0}
// Surface nets over one blended field. Bones are guides, never drawn as parts.
const {surfaceNets}=require('./artwork/node_modules/isosurface')
const clamp=x=>Math.min(1,Math.max(0,x))
function blend(a,b,k){
  const t=Math.max(0,1-Math.abs(a-b)/k)
  return Math.min(a,b)-k*t*t*.25
}
function digit(path){
  const parts=path.slice(1).map(([x,y,z,r],i)=>{
    const [a,b,c,s]=path[i],dx=x-a,dy=y-b,dz=z-c,len=dx*dx+dy*dy+dz*dz
    return (X,Y,Z)=>{
      const t=clamp(((X-a)*dx+(Y-b)*dy+(Z-c)*dz)/len)
      return Math.sqrt((X-a-t*dx)**2+(Y-b-t*dy)**2+(Z-c-t*dz)**2)-s-(r-s)*t
    }
  })
  return (x,y,z)=>parts.reduce((d,part)=>blend(d,part(x,y,z),2.2),99)
}
function hand(active){
  const fingers=[]
  for(let i=0;i<4;i++){
    const x=[-23,-7,9,24][i],z=[-31,-35,-32,-23][i],s=[1,1.05,.98,.85][i]
    const guide=active&&i===0?
      [[-22,3,-21,9],[-24,6,-57,7.9],[-24,9,-82,6.9],[-23,10,-101,6],[-22,9.4,-111,5.2]]:
      active?
      [[x,2,z+13,9*s],[x,1,z-7,8*s],[x,-18*s,z-20*s,7.5*s],
       [x,-34*s,z-10*s,6.7*s],[x-1,-32*s,z+9*s,5.8*s]]:
      [[x,1,z+12,8.9*s],[x,1,z-5,8*s],[x+(i-1)*1.2,-(7+i*3),z-31*s,7*s],
       [x+(i-1)*2,-(16+i*4),z-47*s,6.3*s],[x+(i-1)*2.3,-(26+i*5),z-58*s,5.3*s]]
    fingers.push(digit(guide))
  }
  const thumb=digit(active?
    [[-15,-3,15,14],[-26,-9,-3,11],[-32,-21,-18,9],[-28,-29,-33,7.7],[-21,-33,-43,6.1]]:
    [[-15,-3,15,14],[-27,-10,-2,11],[-37,-15,-18,9],[-40,-20,-34,7.8],[-39,-24,-45,6.1]])
  function field(x,y,z){
    const w=33.8-8*clamp((z+12)/50)
    const palm=(Math.pow((x/w)**2.0+Math.abs((y+.5+.002*x*x)/13.5)**2.65+Math.abs((z+2)/39)**3.6,1/2.6)-1)*14
    const wrist=19*(Math.sqrt((x/24)**2+((y+2)/14)**2+((z-42)/37)**2)-1)
    let v=blend(blend(palm,wrist,6),thumb(x,y,z),6)
    for(const f of fingers)v=blend(v,f(x,y,z),2+6*clamp((z+47)/20))
    return v
  }
  const {positions,cells}=surfaceNets([54,42,98],field,[[-60,-56,-128],[60,37,90]])
  const links=positions.map(()=>new Set())
  for(const face of cells)for(const a of face)for(const b of face)if(a!==b)links[a].add(b)
  // Taubin smoothing keeps fingertip volume while removing grid facets.
  for(const k of [.48,-.46,.48,-.46,.48]){
    const next=positions.map((p,i)=>p.map((v,j)=>{
      let delta=0
      for(const b of links[i])delta+=positions[b][j]-v
      return v+k*delta/links[i].size
    }))
    positions.splice(0,positions.length,...next)
  }
  const start=n+1
  for(const [x,y,z] of positions){
    const dx=field(x+1,y,z)-field(x-1,y,z),dy=field(x,y+1,z)-field(x,y-1,z),dz=field(x,y,z+1)-field(x,y,z-1)
    point(x,y,z,dx,dy,dz,0)
  }
  for(const [i,j,k] of cells)tri(start+i,start+j,start+k)
  // Flared ultramarine knit cuff, ivory binding and a slim sky-blue stripe.
  const rings=[[35,22,14,1],[36,28,18,1],[38,30,20,1],[41,30.5,20.5,5],
    [44,31,21,1],[47,31.2,21.5,4],[48.4,31.5,21.6,1],[59,34,23,1],
    [64,36,24,1],[69,35,24,1],[75,37,25,1],[82,38,26,1],[88,35,24,1],[92,28,20,1],[94,0,0,1]]
  for(let i=1;i<rings.length;i++){
    const b=n+1
    for(let j=0;j<=40;j++)for(const [z,w,h] of rings.slice(i-1,i+1)){
      const t=j*PI/20,ripple=z>53?.9*cos(7*t+z/26):0
      point((w+ripple)*cos(t),-2+(h+ripple)*sin(t),z,cos(t),1.25*sin(t),z>82?.9:-.16,rings[i-1][3])
    }
    for(let j=b;j<b+80;j+=2){tri(j,j+2,j+1);tri(j+2,j+3,j+1)}
  }
  save(active?'glove-aim':'glove-rest')
}
hand(false);hand(true)
for(const [name,c] of [['friend',2],['self',4]]){
  for(const [a,b,k] of [[0,3.4,5],[3.4,5,3],[11,13,3],[13,17,c],[17,19,3]]){
    const p=n+1
    for(let i=0;i<=48;i++){
      const t=2*PI*i/48
      for(const r of [a,b])point(r*cos(t),r*sin(t),0,0,0,1,k,true)
      const j=p+2*i
      if(i){tri(j-2,j-1,j+1);if(a)tri(j-2,j+1,j)}
    }
  }
  save('mark-'+name)
}
