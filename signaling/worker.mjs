const reply=(status,value="")=>new Response(value,{status,headers:{"Cache-Control":"no-store"}});
let ready;
export default {
async fetch(req,{DB}){
const path=new URL(req.url).pathname;
if(path==="/health")return reply(200,"tongying-v1");
if(req.method!=="POST"||path!=="/v1"||req.headers.get("content-type")!=="application/json")return reply(404);
if(!(Number(req.headers.get("content-length"))>0&&Number(req.headers.get("content-length"))<48000))return reply(413);
let body;
try{body=await req.json()}catch{return reply(400)}
const {op,id,key="",data=""}=body||{};
const hex=x=>typeof x==="string"&&/^[0-9a-f]{64}$/.test(x);
if(!hex(id)||!["create","offer","answer","poll","cancel"].includes(op))return reply(400);
if(["create","poll","cancel"].includes(op)&&!hex(key))return reply(400);
if(["create","answer"].includes(op)&&!(typeof data==="string"&&/^[a-zA-Z0-9_-]{64,45000}$/.test(data)))return reply(400);
const q=(sql,...a)=>DB.prepare(sql).bind(...a);
try{
if(!ready){
await DB.batch([DB.prepare("CREATE TABLE IF NOT EXISTS rooms(id TEXT PRIMARY KEY,owner TEXT,offer TEXT,answer TEXT,exp INTEGER)"),DB.prepare("CREATE INDEX IF NOT EXISTS expiry ON rooms(exp)"),DB.prepare("CREATE TABLE IF NOT EXISTS quota(k TEXT PRIMARY KEY,n INTEGER,exp INTEGER)")]);
ready=true;
}
const now=Math.floor(Date.now()/1000);
if(op==="create"||op==="offer"||op==="answer"){
const hash=await crypto.subtle.digest("SHA-256",new TextEncoder().encode(req.headers.get("cf-connecting-ip")+":"+Math.floor(now/60)+":"+op));
const ip=Array.from(new Uint8Array(hash)).join(".");
const n=await q("INSERT INTO quota VALUES(?,1,?) ON CONFLICT(k) DO UPDATE SET n=n+1 RETURNING n",ip,now+120).first("n");
if(n>24)return reply(429);
}
if(op==="create"){
await DB.batch([q("DELETE FROM rooms WHERE exp<=?",now),q("DELETE FROM quota WHERE exp<=?",now)]);
const r=await q("INSERT OR IGNORE INTO rooms VALUES(?,?,?,NULL,?)",id,key,data,now+180).run();
return reply(r.meta.changes?201:409);
}
if(op==="cancel"){
await q("DELETE FROM rooms WHERE id=? AND owner=?",id,key).run();
return reply(200);
}
if(op==="offer"){
const r=await q("SELECT offer FROM rooms WHERE id=? AND exp>? AND answer IS NULL",id,now).first();
return r?reply(200,r.offer):reply(404);
}
if(op==="answer"){
const r=await q("UPDATE rooms SET answer=?,offer=NULL WHERE id=? AND exp>? AND answer IS NULL",data,id,now).run();
return reply(r.meta.changes?200:409);
}
const r=await q("SELECT answer FROM rooms WHERE id=? AND owner=? AND exp>?",id,key,now).first();
return r?reply(r.answer?200:202,r.answer||""):reply(404);
}catch{return reply(503)}
}
}
