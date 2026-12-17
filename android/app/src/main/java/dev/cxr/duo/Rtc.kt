package dev.cxr.duo

import android.content.Context
import android.util.Base64
import java.io.*
import java.nio.ByteBuffer
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.*
import org.webrtc.*
import kotlin.concurrent.thread

// Reliable, separately scheduled SCTP streams. Never block the native callback thread.
private class Lane(private val dc:DataChannel):DataChannel.Observer {
    private val chunks=ArrayBlockingQueue<ByteArray>(512)
    private var head=ByteArray(0)
    private var pos=0
    @Volatile var stopped=false
    @Volatile var opened=false
    override fun onBufferedAmountChange(previous:Long){}
    override fun onStateChange(){
        when(dc.state()){
            DataChannel.State.OPEN -> opened=true
            DataChannel.State.CLOSING,DataChannel.State.CLOSED -> stop()
            else -> Unit
        }
    }
    override fun onMessage(msg:DataChannel.Buffer){
        val n=msg.data.remaining()
        if(n !in 1..16384 || !chunks.offer(ByteArray(n).also{msg.data.get(it)}))stop()
    }
    fun stop(){stopped=true;chunks.clear();chunks.offer(ByteArray(0))}
    @Synchronized fun free(){stop();dc.unregisterObserver();dc.dispose()}
    private val src=object:InputStream(){
        override fun read():Int{val b=ByteArray(1);return if(read(b)<0)-1 else b[0].toInt() and 255}
        override fun read(b:ByteArray,off:Int,len:Int):Int{
            if(len==0)return 0
            while(pos==head.size){
                if(stopped)return -1
                head=chunks.poll(1,TimeUnit.SECONDS) ?: continue
                pos=0
            }
            val n=minOf(len,head.size-pos)
            head.copyInto(b,off,pos,pos+n);pos+=n;return n
        }
    }
    @Synchronized private fun submit(buf:ByteBuffer):Boolean{
        check(!stopped)
        if(dc.bufferedAmount()>512*1024)return false
        if(!dc.send(DataChannel.Buffer(buf,true)))throw IOException("WebRTC send")
        return true
    }
    private val sink=object:OutputStream(){
        override fun write(i:Int)=write(byteArrayOf(i.toByte()))
        override fun write(b:ByteArray,off:Int,len:Int){
            var i=0
            while(i<len){
                val n=minOf(len-i,16384)
                val buf=ByteBuffer.wrap(b,off+i,n).slice()
                var tries=0
                while(!submit(buf)){if(++tries>3000)throw IOException("WebRTC congested");Thread.sleep(4)}
                i+=n
            }
        }
    }
    val pipe=Pipe(src,sink){stop()}
    init{dc.registerObserver(this);onStateChange()}
}

class Rtc(ctx:Context):Closeable{
    companion object{
        private var shared:PeerConnectionFactory?=null
        @Synchronized private fun factory(ctx:Context):PeerConnectionFactory{
            shared?.let{return it}
            PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(ctx.applicationContext)
                .createInitializationOptions())
            return PeerConnectionFactory.builder().setOptions(PeerConnectionFactory.Options().apply{disableNetworkMonitor=true}).createPeerConnectionFactory().also{shared=it}
        }
        private const val flags=Base64.NO_WRAP or Base64.NO_PADDING or Base64.URL_SAFE
        private fun pack(desc:SessionDescription):String{
            val out=ByteArrayOutputStream()
            DeflaterOutputStream(out).use{it.write(desc.description.toByteArray())}
            return (if(desc.type==SessionDescription.Type.OFFER)"TY5-" else "TY5R-")+Base64.encodeToString(out.toByteArray(),flags)
        }
        private fun unpack(text:String,offer:Boolean):SessionDescription{
            val prefix=if(offer)"TY5-" else "TY5R-"
            val code=text.filterNot{it.isWhitespace()}
            require(code.length<=32000 && code.startsWith(prefix))
            val bytes=Base64.decode(code.drop(prefix.length),flags)
            val raw=InflaterInputStream(bytes.inputStream()).use{it.readNBytes(65537)}
            val sdp=String(raw)
            require(raw.size<=65536 && sdp.contains("m=application") && sdp.contains("a=fingerprint:sha-256") &&
                !sdp.contains("m=audio") && !sdp.contains("m=video"))
            return SessionDescription(if(offer)SessionDescription.Type.OFFER else SessionDescription.Type.ANSWER,sdp)
        }
    }
    private val done=AtomicBoolean()
    private val candidates=CopyOnWriteArrayList<String>()
    private val gathered=CountDownLatch(1)
    @Volatile private var failed=false
    private val observer=object:PeerConnection.Observer{
        override fun onSignalingChange(s:PeerConnection.SignalingState){}
        override fun onIceConnectionChange(s:PeerConnection.IceConnectionState){
            if(s==PeerConnection.IceConnectionState.FAILED)failed=true
        }
        override fun onIceConnectionReceivingChange(b:Boolean){}
        override fun onIceGatheringChange(s:PeerConnection.IceGatheringState){
            if(s==PeerConnection.IceGatheringState.COMPLETE)gathered.countDown()
        }
        override fun onIceCandidate(c:IceCandidate){candidates.add(c.sdp)}
        override fun onIceCandidatesRemoved(c:Array<out IceCandidate>){}
        override fun onAddStream(s:MediaStream){}
        override fun onRemoveStream(s:MediaStream){}
        override fun onDataChannel(c:DataChannel){}
        override fun onRenegotiationNeeded(){}
    }
    private val pc=checkNotNull(factory(ctx).createPeerConnection(PeerConnection.RTCConfiguration(
        listOf("stun:stun.cloudflare.com:3478","stun:stun.l.google.com:19302").map{PeerConnection.IceServer.builder(it).createIceServer()}
    ),observer))
    private val lanes=listOf("control","media","voice","guestMovie").mapIndexed{i,name->
        Lane(pc.createDataChannel(name,DataChannel.Init().apply{negotiated=true;id=i*2}))
    }
    private fun operation(f:(SdpObserver)->Unit):SessionDescription?{
        val result=CompletableFuture<SessionDescription?>()
        f(object:SdpObserver{
            override fun onCreateSuccess(s:SessionDescription){result.complete(s)}
            override fun onSetSuccess(){result.complete(null)}
            override fun onCreateFailure(error:String){result.completeExceptionally(IOException("创建连接失败"))}
            override fun onSetFailure(error:String){result.completeExceptionally(IOException("连接信息无效"))}
        })
        return result.get(8,TimeUnit.SECONDS)
    }
    @Synchronized fun describe(offer:String?=null):String{
        check(!done.get())
        if(offer!=null)operation{pc.setRemoteDescription(it,unpack(offer,true))}
        val desc=operation{if(offer==null)pc.createOffer(it,MediaConstraints()) else pc.createAnswer(it,MediaConstraints())}
        operation{pc.setLocalDescription(it,desc)}
        gathered.await(7,TimeUnit.SECONDS)
        val local=pc.localDescription
        val missing=candidates.filterNot{local.description.contains(it)}.joinToString(""){"a=$it\r\n"}
        val sdp=local.description+missing
        android.util.Log.i("Duo","ICE candidates="+candidates.size+" srflx="+sdp.contains("typ srflx"))
        check(sdp.contains("a=candidate:")){"没有可用网络地址"}
        return pack(SessionDescription(local.type,sdp))
    }
    @Synchronized fun answer(code:String){
        check(!done.get())
        operation{pc.setRemoteDescription(it,unpack(code,false))}
    }
    fun reverseReady()=lanes[3].opened && !lanes[3].stopped
    fun waitOpen():List<Pipe>{
        repeat(900){
            check(!done.get() && !failed && lanes.take(3).none{it.stopped})
            if(lanes.take(3).all{it.opened})return lanes.map{it.pipe}
            Thread.sleep(100)
        }
        throw IOException("直连超时")
    }
    override fun close(){
        if(done.getAndSet(true))return
        gathered.countDown()
        thread(name="DuoRtcRelease"){synchronized(this){lanes.forEach{it.free()};pc.dispose()}}
    }
}
