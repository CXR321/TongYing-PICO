package dev.cxr.duo

import android.media.MediaPlayer
import android.os.SystemClock.elapsedRealtime
import kotlin.math.abs

// Called only on the playback thread. Only the host publishes a timeline.
// Local source changes and buffering suspend the shared clock without changing play intent.
class Sync(private val room:Room,private val player:Playback){
    constructor(room:Room,mp:MediaPlayer):this(room,object:Playback{
        override val currentPosition get()=mp.currentPosition
        override val duration get()=mp.duration
        override val isPlaying get()=mp.isPlaying
        override fun start()=mp.start()
        override fun pause()=mp.pause()
        override fun seek(ms:Int)=mp.seekTo(ms.toLong(),MediaPlayer.SEEK_CLOSEST)
        override fun speed(value:Float){mp.playbackParams=mp.playbackParams.setSpeed(value)}
    })
    private var ready=false
    private var buffering=false
    private var peerReady=false
    private var remoteRunning=false
    private var revision=0L
    private var applied=-1L
    private var pending:Int?=null
    private var rate=1f
    private var target=0
    private var received=0L
    private var lastUpdate=0L
    private var seekAt=0L
    private var pausedBySystem=false
    private var lastReady:Boolean?=null
    var wanted=false
        private set
    val waiting get()=wanted && (!ready || buffering || !peerReady)
    private var sentReadyAt=0L
    var peerError=false
        private set
    fun error(){unload(false);signal("E")}
    private var generation=0
    fun reset(id:Int){
        generation=id;peerError=false;ready=false;buffering=false;peerReady=false;remoteRunning=false
        revision=0;applied=-1;pending=null;target=0;received=0;lastUpdate=0;seekAt=0
        wanted=room.host;lastReady=null
    }
    private fun signal(s:String){if(generation>0)room.send("$generation:$s")}
    fun loaded(){
        ready=true;buffering=false;applied=-1;rate=1f
        lastReady=null;lastUpdate=0
    }
    fun unload(save:Boolean=true){
        if(save && ready && room.host)target=player.currentPosition
        ready=false;buffering=false
        if(!room.host)signal("R 0")
        lastReady=null;lastUpdate=0
    }
    fun buffer(value:Boolean){buffering=value;lastUpdate=0}
    fun background(value:Boolean){
        pausedBySystem=value
        if(value){
            room.mic=false
            if(ready && player.isPlaying)player.pause()
            command("P 0")
            tick()
        }
    }
    fun command(s:String){
        if(!room.host){signal(s);return}
        when{
            s=="P 0" -> wanted=false
            s=="P 1" -> wanted=true
            s=="R 1" -> peerReady=true
            s=="R 0" -> peerReady=false
            s.startsWith("S ") -> {
                pending=s.drop(2).toIntOrNull()?.coerceAtLeast(0) ?: return
                revision++
            }
            else -> return
        }
        lastUpdate=0
    }
    private fun receive(s:String,now:Long){
        if(s=="E"){peerError=true;return}
        if(room.host){if(s=="R 1")peerError=false;command(s);return}
        val a=s.split(" ")
        if(a.size!=6 || a[0]!="T")return
        val rev=a[1].toLongOrNull() ?: return
        target=a[2].toIntOrNull()?.coerceAtLeast(0) ?: return
        revision=rev;wanted=a[3]=="1";remoteRunning=a[4]=="1";peerReady=a[5]=="1"
        if(peerReady)peerError=false
        received=now
    }
    fun tick(){
        val now=elapsedRealtime()
        while(true){
            val msg=room.incoming.poll() ?: break
            if(msg.startsWith("$generation:"))receive(msg.substringAfter(":"),now)
        }
        if(generation==0)return
        val available=ready && !buffering && !pausedBySystem && room.connected
        if(!room.host && (lastReady!=available || now-sentReadyAt>2500)){
            sentReadyAt=now
            signal(if(available)"R 1" else "R 0")
            lastReady=available
        }
        val run=available && if(room.host)wanted && peerReady else remoteRunning
        if(ready){
            if(!run && player.isPlaying)player.pause()
            val pos=player.currentPosition
            val desired=if(room.host)pending ?: if(applied<0)target else pos
                else (target.toLong()+if(remoteRunning) (now-received+room.latency).coerceIn(0,3000) else 0L)
                    .coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            val to=desired.coerceIn(0,(player.duration-1).coerceAtLeast(0))
            val gap=abs(pos-to)
            if(applied!=revision || (!room.host && now-seekAt>950 && gap>if(run)750 else 65)){
                if(gap>35){
                    if(room.host)target=to
                    player.seek(to)
                    seekAt=now
                }
                applied=revision;pending=null
            }
            // Repeated seeks stall the decoder. Trim small offsets without dropping frames.
            if(!room.host && run){
                val speed=when {
                    gap<65 || gap>750 -> 1f
                    to>pos -> if(gap>180)1.08f else 1.035f
                    else -> if(gap>180)0.92f else 0.965f
                }
                if(rate!=speed)runCatching{
                    player.speed(speed)
                    rate=speed
                }
            }
            if(run && !player.isPlaying)player.start()
            if(room.host && now-seekAt>=220)target=player.currentPosition
        }
        if(room.host && now-lastUpdate>=240){
            signal("T $revision $target "+bit(wanted)+" "+bit(run)+" "+bit(available))
            lastUpdate=now
        }
    }
    private fun bit(v:Boolean)=if(v)1 else 0
}
