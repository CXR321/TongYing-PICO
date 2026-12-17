// Debug-only interoperability test. Media and voice use direct sockets or WebRTC.
// In short mode ADB retrieves only the room digits. Cloudflare exchanges encrypted SDP.
import {spawn,execFileSync} from 'node:child_process'
import {connect} from 'node:tls'
import {createHash} from 'node:crypto'
import {once} from 'node:events'
import {setTimeout as sleep} from 'node:timers/promises'
import {inflateSync,deflateSync} from 'node:zlib'
import {PassThrough} from 'node:stream'
import assert from 'node:assert/strict'
const [host,localAddress]=process.argv.slice(2)
const pointing=host==='point'
const shelf=host==='shelf'
const short=host==='short'||pointing||shelf
const rtc=host==='rtc'||short
import {pbkdf2Sync,createCipheriv,createDecipheriv,randomBytes} from 'node:crypto'
function signaling(digits){
  assert(/^\d{8}$/.test(digits))
  const key=pbkdf2Sync(digits,'TongYing/v1/'+digits,100000,32,'sha256')
  const id=createHash('sha256').update(key).digest('hex')
  function call(op,data){
    const args=['--fail','-sS','--max-time','12','-H','Content-Type: application/json','--data-binary','@-','https://tongying-duo.pages.dev/v1']
    for(let i=0;;i++)try{
      return execFileSync('curl.exe',args,{input:JSON.stringify({id,op,data}),encoding:'utf8'})
    }catch(e){if(e.status!==35||i>=2)throw e}
  }
  const buf=Buffer.from(call('offer'),'base64url')
  const dec=createDecipheriv('aes-256-gcm',key,buf.subarray(0,12))
  dec.setAAD(Buffer.from('offer'));dec.setAuthTag(buf.subarray(-16))
  return {offer:Buffer.concat([dec.update(buf.subarray(12,-16)),dec.final()]).toString(),answer(reply){
    const nonce=randomBytes(12)
    const enc=createCipheriv('aes-256-gcm',key,nonce)
    enc.setAAD(Buffer.from('answer'))
    call('answer',Buffer.concat([nonce,enc.update(reply),enc.final(),enc.getAuthTag()]).toString('base64url'))
  }}
}
assert(rtc||host&&localAddress)
if(short)execFileSync('adb',['shell','run-as','dev.cxr.duo','rm','-f','files/v5offer'])
const child=spawn('adb',['shell','am','instrument','-w','-e','mode',shelf?'externalShelf':pointing?'externalPoint':short?'externalShort':rtc?'externalRtc':'external','dev.cxr.duo/.Probe'])
let report=''
child.stdout.on('data',b=>{report+=b})
const exited=once(child,'exit')
const until=async f=>{for(let n=0;n<(shelf?1250:300);n++){if(f())return;await sleep(100)}throw Error('timeout '+report)}
let code
for(let i=0;i<55&&!code;i++){
  await sleep(500)
  try{code=execFileSync('adb',['shell','run-as','dev.cxr.duo','cat','files/v5offer'],{encoding:'utf8',stdio:['ignore','pipe','ignore']}).trim()}catch{}
}
assert(code)
const broker=short?signaling(code):null
if(short)code=broker.offer
function pipe(input,send,close){
  const it=input.iterator({destroyOnReturn:false})
  let rest=Buffer.alloc(0)
  async function read(n){
    while(rest.length<n){
      const {value,done}=await it.next()
      if(done)throw Error('closed')
      rest=Buffer.concat([rest,value])
    }
    const ret=rest.subarray(0,n);rest=rest.subarray(n);return ret
  }
  function write(s){const b=Buffer.alloc(s.length+2);b.writeUInt16BE(s.length);b.write(s,2);send(b)}
  return {read,send,write,close,message:async()=> (await read((await read(2)).readUInt16BE())).toString()}
}
let ctl,mov,voice,pc
if(rtc){
  const {default:wrtc}=await import('@roamhq/wrtc')
  pc=new wrtc.RTCPeerConnection({iceServers:[{urls:'stun:stun.cloudflare.com:3478'}]})
  const channels=['control','media','voice'].map((name,i)=>{
    const c=pc.createDataChannel(name,{negotiated:true,id:2*i});c.binaryType='arraybuffer'
    const stream=new PassThrough()
    c.onmessage=e=>stream.write(Buffer.from(e.data))
    c.onclose=()=>stream.end()
    const p=pipe(stream,b=>c.send(b),()=>c.close())
    return {p,c}
  })
  await pc.setRemoteDescription({type:'offer',sdp:inflateSync(Buffer.from(code.slice(4),'base64url')).toString()})
  await pc.setLocalDescription(await pc.createAnswer())
  for(let i=0;i<60&&pc.iceGatheringState!=='complete';i++)await sleep(100)
  const reply='TY5R-'+deflateSync(pc.localDescription.sdp).toString('base64url')
  if(short)broker.answer(reply)
  else execFileSync('adb',['shell','run-as dev.cxr.duo sh -c "echo '+reply+' > files/v5answer"'])
  await until(()=>channels.every(({c})=>c.readyState==='open'))
  ;[ctl,mov,voice]=channels.map(({p})=>p)
  const stats=await pc.getStats()
  for(const pair of stats.values())if(pair.type==='candidate-pair'&&pair.nominated){
    const a=stats.get(pair.localCandidateId), b=stats.get(pair.remoteCandidateId)
    console.log('ICE',a.ip||a.address,b.ip||b.address,a.protocol,a.candidateType,b.candidateType,a.ip?.includes(':')?'IPv6':'IPv4')
  }
}else{
  const [,port,pin,secret]=code.split('/')
  async function dial(kind,key){
    const s=connect({host,port,localAddress,rejectUnauthorized:false})
    await once(s,'secureConnect')
    assert.equal(createHash('sha256').update(s.getPeerCertificate().raw).digest('hex').slice(0,24),pin)
    const p=pipe(s,b=>s.write(b),()=>s.destroy())
    p.write(kind);p.write(key)
    return p
  }
  ctl=await dial('control5',secret)
  const token=(await ctl.message()).split('|')[1]
  mov=await dial('movie',token);assert.equal(await mov.message(),'ok')
  voice=await dial('voice',token);assert.equal(await voice.message(),'ok')
}
let info,latest,ended=false,marks=0,clears=0
const rx=(async()=>{
  while(!ended){
    const s=await ctl.message()
    if(s.startsWith('?'))ctl.write('!'+s.slice(1))
    if(s==='H 1')clears++
    if(/^H 1 \d+ \d+$/.test(s))marks++
    if(s.startsWith('F '))info=s.split(' ').map(Number)
    if(s.startsWith('1:T '))latest=s.split(' ').map(Number)
  }
})().catch(e=>{if(!ended)console.error(e)})
const beat=setInterval(()=>voice.send(Buffer.alloc(641).fill(1,0,1)),20)
try{
  await until(()=>info)
  const [,id,size,dm]=info
  async function range(at,n){
    const b=Buffer.alloc(16);b.writeInt32BE(id);b.writeBigInt64BE(BigInt(at),4);b.writeInt32BE(n,12)
    mov.send(b);assert.equal((await mov.read(4)).readInt32BE(),n)
    return mov.read(n)
  }
  console.log('movie',size,'comments',dm?JSON.parse(await range(-1,dm)).rows.length:0)
  ctl.write('1:R 1')
  const start=performance.now()
  for(let i=0;i<24;i++){
    const chunk=await range(i*262144,262144)
    if(i===0)assert(chunk.toString('ascii',4,8)==='ftyp'||chunk.readUInt32BE()===0x1a45dfa3)
  }
  console.log('6 MiB', (6*1048576*8/(performance.now()-start)/1000).toFixed(1),'Mbps')
  if(process.env.FFMPEG){
    const {createServer}=await import('node:http')
    const path='/'+randomBytes(24).toString('hex')
    let pending=Promise.resolve()
    const server=createServer(async(req,res)=>{
      if(req.url!==path){res.writeHead(404);res.end();return}
      const start=Number(req.headers.range?.match(/bytes=(\d+)/)?.[1]||0)
      console.log('PC video read at',start)
      res.writeHead(206,{'Content-Range':'bytes '+start+'-'+(size-1)+'/'+size,'Content-Length':size-start,'Content-Type':'video/mp4','Accept-Ranges':'bytes'})
      try{
        for(let off=start;off<size&&!res.destroyed;off+=262144){
          const page=await(pending=pending.then(()=>range(off,Math.min(262144,size-off))))
          if(!res.destroyed&&!res.write(page))await new Promise(resolve=>{
            function done(){
              res.off('drain',done);res.off('close',done);resolve()
            }
            res.once('drain',done);res.once('close',done)
          })
        }
        res.end()
      }catch{res.destroy()}
    })
    server.listen(0,'127.0.0.1')
    await once(server,'listening')
    try{
      const player=spawn(process.env.FFMPEG,['-loglevel','error','-xerror','-i','http://127.0.0.1:'+server.address().port+path,'-t','4','-f','null','-','-progress','pipe:1'],{stdio:['ignore','pipe','inherit']})
      let stats=''
      player.stdout.on('data',b=>stats+=b)
      assert.equal((await once(player,'exit'))[0],0)
      const frames=Number([...stats.matchAll(/frame=(\d+)/g)].at(-1)?.[1])
      assert(frames>60)
      console.log('PC decoded',frames,'frames')
    }finally{server.closeAllConnections();server.close();await pending}
  }
  await until(()=>latest?.[2]>1000)
  ctl.write('1:P 0');await sleep(500);ctl.write('1:S 12500')
  await until(()=>latest[3]===0&&Math.abs(latest[2]-12500)<100)
  console.log('pause+seek',latest[2])
  ctl.write('1:P 1');await until(()=>latest[2]>14000)
  console.log('resumed',latest[2])
  if(shelf && process.env.SHELF_MS)await sleep(Number(process.env.SHELF_MS))
  if(pointing){
    console.log('pointing started')
    const tick=setInterval(()=>{
      const u=Math.round(7000+1200*Math.cos(performance.now()/1500))
      ctl.write('H 1 '+u+' 3850')
    },50)
    await sleep(Number(process.env.POINT_MS||13500))
    clearInterval(tick);ctl.write('H 1')
    await sleep(1500)
    console.log('PICO aim samples',marks,'clears',clears)
    assert(marks>1&&clears>0)
  }
}finally{
  clearInterval(beat);ended=true;voice.close();mov.close();ctl.close();pc?.close()
}
await exited
console.log(report)
process.exit(report.includes('INSTRUMENTATION_CODE: -1')?0:1)
