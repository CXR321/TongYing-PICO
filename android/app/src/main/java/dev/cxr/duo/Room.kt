package dev.cxr.duo

import android.content.Context
import android.net.Uri
import android.os.SystemClock.elapsedRealtime
import android.util.Log
import java.io.*
import java.net.*
import java.security.SecureRandom
import java.util.*
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.*
import kotlin.concurrent.thread

fun Uri.isShelfStream()=authority=="dev.cxr.banying.progress" && pathSegments.firstOrNull()=="stream"
class Room(val context:Context,val host:Boolean=false):Closeable {
    companion object { @Volatile var active:Room?=null }
    @Volatile var film:Film?=null
        private set
    @Volatile var rtc:Rtc?=null
    @Volatile private var media:Pipe?=null
    @Volatile private var fetchingSince=0L
    @Volatile private var lastPacket=0L
    lateinit var invite:Invite
    private lateinit var tls:SSLContext
    private var listener:ServerSocket?=null
    private val sockets=ConcurrentHashMap.newKeySet<Socket>()
    private val limit=Semaphore(10)
    private val paired=AtomicBoolean()
    private val voiceBusy=AtomicBoolean()
    private val outgoing=ArrayBlockingQueue<String>(64)
    val incoming=ArrayBlockingQueue<String>(128)
    @Volatile var connected=false
    @Volatile var closed=false
    @Volatile var failure=""
    @Volatile var mic=false
    @Volatile var speaking=false
    @Volatile private var ticket=""
    private fun open(uri:Uri)=android.os.ParcelFileDescriptor.AutoCloseInputStream(
        context.contentResolver.openFileDescriptor(uri,"r") ?: error("无法读取影片"))
    @Volatile var guestEnabled=false
        private set
    @Volatile private var reverse:Pipe?=null
    private val selection=Any()
    @Volatile private var pending:Film?=null
    // A guest always makes the TLS connection, even when supplying the movie.
    // WebRTC reserves a separate SCTP stream so in-flight reads can drain.
    private fun ensureReverse(){
        val peer=rtc
        if(peer!=null){
            repeat(50){if(peer.reverseReady())return;Thread.sleep(100)}
            error("reverse not ready")
        }
        if(reverse?.closed==false)return
        val p=dial("guestMovie")
        reverse=p
        thread(name="DuoGuestServe"){runCatching{p.use{serve(it)}}}
    }
    fun publish(uri:Uri){
        check((host || guestEnabled) && connected)
        val base=film?.id ?: 0
        val size=open(uri).use{
            val bytes=it.channel.size()
            require(bytes>0)
            // Do not replace a working film until the PC has served real bytes.
            if(uri.isShelfStream())require(bytes==uri.lastPathSegment?.toLongOrNull() && it.read()>=0)
            bytes
        }
        val cr=context.contentResolver
        val key=if(uri.isShelfStream())uri.pathSegments[1].take(8) else commentKey(videoName(cr,uri))
        if(uri.isShelfStream() && key!=null)dev.cxr.arc.syncComments(cr,key,false)
        val dm=key?.let{runCatching{
            cr.openInputStream(Uri.parse("content://dev.cxr.banying.progress/dm/$key"))?.use{it.readNBytes(8388609)}
        }.onFailure{Log.w("Duo","comments unavailable",it)}.getOrNull()?.takeIf{it.size in 1..8388608}}
        check(connected && !closed)
        if(!host)ensureReverse()
        synchronized(selection){
            check(!closed && base==(film?.id ?: 0) && pending==null)
            val f=Film(base+1,size,dm?.size ?: 0,uri,dm)
            if(host){
                film=f
                send("F ${f.id} $size ${f.dmSize}")
            }else{
                pending=f
                send("G ${f.id} $size ${f.dmSize}")
            }
        }
    }
    // Only the host allocates generations. A competing F supersedes a stale G.
    private fun acceptGuest(s:String)=synchronized(selection){
        val a=s.split(' ')
        val id=a[1].toInt()
        if(id!=(film?.id ?: 0)+1)return@synchronized
        val f=Film(id,a[2].toLong(),a[3].toInt())
        require(f.size>0 && f.dmSize in 0..8388608 && media!=null)
        send("J $id")
        film=f
    }
    private fun confirmGuest(s:String)=synchronized(selection){
        val f=checkNotNull(pending)
        require(s=="J ${f.id}")
        film=f
        pending=null
    }
    private fun announce(s:String)=synchronized(selection){
        pending=null
        val a=s.split(' ')
        val next=Film(a[1].toInt(),a[2].toLong(),a[3].toInt())
        require(next.id>(film?.id ?: 0) && next.size>0 && next.dmSize in 0..8388608)
        film=next
    }
    fun listen():Room{
        val id=Identity()
        tls=id.tls
        val server=tls.serverSocketFactory.createServerSocket(0)
        listener=server
        invite=Invite("127.0.0.1",server.localPort,id.pin,(1..10).map{rng.nextInt(10)}.joinToString(""))
        if(closed){server.close();error("已退出")}
        thread(name="DuoListener"){
            while(!closed)try {
                val s=server.accept() as SSLSocket
                if(!limit.tryAcquire()){s.close();continue}
                sockets.add(s)
                thread(name="DuoPeer"){
                    try{
                        s.soTimeout=6000;s.tcpNoDelay=true
                        s.startHandshake();if(!closed)Pipe(s).use { accept(it,s) }
                    }catch(e:Exception){if(!closed)Log.d("Duo","channel ended: "+e.javaClass.simpleName)}
                    finally{sockets.remove(s);runCatching{s.close()};limit.release()}
                }
            }catch(e:IOException){if(!closed)fail("监听中断")}
        }
        return this
    }
    private val rng=SecureRandom()
    private fun accept(p:Pipe,s:SSLSocket){
        val kind=p.input.readUTF()
        val auth=p.input.readUTF()
        if(kind=="control5"){
            if(auth!=invite.code || !paired.compareAndSet(false,true))return
            ticket=UUID.randomUUID().toString()
            try{
                p.write("TY5|$ticket")
                control(p)
            }finally{if(!closed)fail("访客已离开")}
        }else if(connected && ticket.isNotBlank() && auth==ticket){
            when(kind){
                "guestMovie" -> {
                    s.soTimeout=12000
                    media?.close()
                    media=p
                    p.write("ok")
                    while(!closed && !p.closed)Thread.sleep(500)
                }
                "movie" -> {
                    s.soTimeout=120000
                    p.write("ok")
                    serve(p)
                }
                "voice" -> if(voiceBusy.compareAndSet(false,true)){
                    try{p.write("ok");voice(p)}finally{voiceBusy.set(false)}
                }
            }
        }
    }
    fun join(info:Invite):Room {
        invite=info;tls=info.client()
        val p=dial("control5")
        thread(name="DuoControl"){p.use{control(it)}}
        thread(name="DuoVoice"){
            while(!closed){
                if(connected)runCatching { dial("voice").use { voice(it) } }
                Thread.sleep(1500)
            }
        }
        return this
    }
    fun dial(kind:String):Pipe{
        check(!closed)
        val s=tls.socketFactory.createSocket() as SSLSocket
        sockets.add(s)
        try{
            s.soTimeout=10000;s.tcpNoDelay=true
            s.connect(InetSocketAddress(invite.address,invite.port),7000)
            s.startHandshake()
            val p=Pipe(s)
            p.write(kind);p.write(if(kind=="control5")invite.code else ticket)
            val response=p.input.readUTF()
            if(kind=="control5"){
                require(response.startsWith("TY5|"))
                ticket=response.substringAfter("|")
            }else require(response=="ok")
            if(kind=="guestMovie")s.soTimeout=0
            sockets.removeIf { it.isClosed }
            return p
        }catch(e:Exception){sockets.remove(s);s.close();throw e}
    }
    private fun serve(p:Pipe){
        var file:FileInputStream?=null
        var id=-1
        val block=ByteArray(65536)
        try{
            while(!closed){
                val gen=p.input.readInt()
                val offset=p.input.readLong()
                val length=p.input.readInt()
                // Media requests can arrive before J on the independent control stream.
                val f=film?.takeIf{it.id==gen} ?: pending?.takeIf{it.id==gen}
                if(f?.uri==null){p.output.writeInt(0);p.output.flush();continue}
                if(offset==-1L){
                    require(length==f.dmSize && length>0)
                    p.output.writeInt(length);p.output.write(checkNotNull(f.comments))
                }else{
                    require(length in 1..524288 && offset>=0 && offset<=f.size-length)
                    if(id!=gen){file?.close();file=open(checkNotNull(f.uri));id=gen}
                    val input=checkNotNull(file)
                    input.channel.position(offset)
                    p.output.writeInt(length)
                    var left=length
                    while(left>0){
                        val n=input.read(block,0,minOf(block.size,left))
                        if(n<=0)throw EOFException()
                        p.output.write(block,0,n);left-=n
                    }
                }
                p.output.flush()
            }
        }finally{file?.close()}
    }
    // Media3 interrupts extractors on seek. Finish reading every response on a
    // dedicated thread so a cancelled page cannot shift the next frame header.
    private val requests=java.util.concurrent.Executors.newSingleThreadExecutor{Thread(it,"DuoPages")}
    fun fetch(f:Film,offset:Long,bytes:ByteArray,n:Int){
        try{
            requests.submit(Runnable{readPage(f,offset,bytes,n)}).get()
        }catch(e:InterruptedException){
            Thread.currentThread().interrupt()
            throw InterruptedIOException("Read cancelled")
        }catch(e:java.util.concurrent.ExecutionException){throw IOException(e.cause)}
        catch(e:java.util.concurrent.RejectedExecutionException){throw IOException("Closed",e)}
    }
    private fun readPage(f:Film,offset:Long,bytes:ByteArray,n:Int){
        for(i in 0..1){
            if(closed || f!==film)throw IOException("影片已切换")
            try{
                val p=media ?: if(host)throw IOException("访客片源已断开") else dial("movie").also{media=it}
                fetchingSince=elapsedRealtime()
                p.output.writeInt(f.id);p.output.writeLong(offset);p.output.writeInt(n);p.output.flush()
                if(p.input.readInt()!=n)throw IOException("片源已失效")
                p.input.readFully(bytes,0,n)
                return
            }catch(e:Exception){
                if(rtc!=null || f!==film)throw IOException(e)
                media?.close();media=null
                if(i==1)throw IOException(e)
            }finally{fetchingSince=0L}
        }
    }
    fun prepareRtc(offer:String?=null):String{
        val peer=Rtc(context);rtc=peer
        if(closed){peer.close();error("closed")}
        return peer.describe(offer)
    }
    fun attachRtc(answer:String?=null){
        val peer=checkNotNull(rtc)
        if(answer!=null)peer.answer(answer)
        val lanes=peer.waitOpen()
        media=lanes[if(host)3 else 1]
        thread(name="DuoRtcServe"){
            runCatching{serve(lanes[if(host)1 else 3])}.onFailure{if(!closed)fail("影片通道中断")}
        }
        thread(name="DuoRtcVoice"){voice(lanes[2])}
        thread(name="DuoRtcControl"){control(lanes[0])}
    }
    // One pending sample per direction, never enqueue a trail behind playback commands.
    private val aimOut=java.util.concurrent.atomic.AtomicReference<String?>(null)
    @Volatile var friendAim:PeerAim?=null
        private set
    fun point(id:Int,uv:Mark?){
        if(!connected || closed || id!=film?.id)return
        val wire=if(uv==null)"H $id" else "H $id ${(uv.u*10000).toInt()} ${(uv.v*10000).toInt()}"
        if(aimOut.getAndSet(wire)==null)outgoing.offer("")
    }
    fun send(message:String){
        if(connected && !outgoing.offer(message))fail("连接拥堵")
    }
    @Volatile var latency=0L
    private fun control(p:Pipe){
        if(closed)return
        lastPacket=elapsedRealtime();connected=true
        if(host)send("V guestMovie")
        thread(name="DuoWriter"){
            try{
                var ping=0L
                while(!closed){
                    val msg=outgoing.poll(500,TimeUnit.MILLISECONDS)
                    if(!msg.isNullOrEmpty())p.write(msg)
                    aimOut.getAndSet(null)?.let{p.write(it)}
                    val now=elapsedRealtime()
                    val waiting=fetchingSince
                    if(waiting!=0L && now-waiting>20000){fail("影片读取超时，请重新连接");return@thread}
                    if(now-lastPacket>16000){fail("对方连接超时");return@thread}
                    if(now-ping>1000){p.write("?$now");ping=now}
                }
            }catch(e:Exception){p.close();if(!closed)fail("控制通道中断")}
        }
        try{
            while(!closed){
                val s=p.input.readUTF()
                lastPacket=elapsedRealtime()
                when(s.first()){
                    'V' -> if(!host && s=="V guestMovie")guestEnabled=true
                    'G' -> if(host && s.length<64)acceptGuest(s)
                    'J' -> if(!host)confirmGuest(s)
                    'H' -> if(s.length<=32)friendAim=PeerAim.parse(s,film?.id,lastPacket)
                    'F' -> if(!host)announce(s)
                    '?'->send("!"+s.drop(1))
                    '!'->latency=((elapsedRealtime()-s.drop(1).toLong())/2).coerceIn(0,500)
                    else->if(s.length<100 && !incoming.offer(s))break
                }
            }
        }catch(_:Exception){}
        finally{if(!closed)fail("对方已离开或连接中断")}
    }
    @Volatile var voicePackets=0
    private fun voice(p:Pipe){
        try{Talk.run(this,p)}catch(e:Exception){Log.d("Duo","voice: "+e.javaClass.simpleName)}
        finally{speaking=false}
    }
    private fun fail(reason:String){failure=reason;close()}
    override fun close(){
        if(closed)return
        closed=true;connected=false;mic=false
        requests.shutdown()
        rtc?.close()
        thread(name="DuoClose"){
            runCatching{listener?.close()}
            sockets.forEach{runCatching{it.close()}}
        }
    }
}
