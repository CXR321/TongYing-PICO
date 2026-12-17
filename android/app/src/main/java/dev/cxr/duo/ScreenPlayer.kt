package dev.cxr.duo

import android.content.Context
import android.media.AudioTrack
import android.net.Uri
import android.util.Log
import android.view.Surface
import androidx.media3.common.*
import androidx.media3.datasource.*
import androidx.media3.exoplayer.*
import androidx.media3.exoplayer.audio.*
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.pico.spatial.audio.SpatialAudioTrackExtension
import com.pico.spatial.core.ecs.Entity
import java.io.IOException

interface Playback {
    val currentPosition:Int
    val duration:Int
    val isPlaying:Boolean
    fun start()
    fun pause()
    fun seek(ms:Int)
    fun speed(value:Float)
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private class PeerData(private val movie:RemoteMovie):BaseDataSource(true){
    private var offset=0L
    private var left=0L
    private var address:Uri?=null
    override fun getUri()=address
    override fun open(spec:DataSpec):Long {
        transferInitializing(spec)
        offset=spec.position
        if(offset>movie.size)throw IOException("Beyond movie")
        left=movie.size-offset
        if(spec.length>=0)left=minOf(left,spec.length)
        address=spec.uri
        transferStarted(spec)
        return left
    }
    override fun read(buffer:ByteArray,start:Int,length:Int):Int{
        if(length==0)return 0
        if(left==0L)return C.RESULT_END_OF_INPUT
        val n=movie.readAt(offset,buffer,start,minOf(left,length.toLong()).toInt())
        if(n<=0)throw IOException("Movie interrupted")
        offset+=n;left-=n;bytesTransferred(n)
        return n
    }
    override fun close(){
        if(address!=null){address=null;transferEnded()}
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class ScreenPlayer(context:Context,screen:Entity):Playback {
    private val extension=SpatialAudioTrackExtension()
    private var disposed=false
    private val main=android.os.Handler(android.os.Looper.getMainLooper())
    private val factory=object:DefaultRenderersFactory(context){
        override fun buildAudioSink(context:Context,enableFloatOutput:Boolean,enableAudioTrackPlaybackParams:Boolean):AudioSink {
            val provider=object:DefaultAudioTrackProvider(){
                override fun customizeAudioTrackBuilder(builder:AudioTrack.Builder):AudioTrack.Builder{
                    extension.spatialAudioTrackExtensionConfig(SpatialAudioTrackExtension.SpatialAudioMode.OBJECT,false,builder)
                    return builder
                }
            }
            val spatial=DefaultAudioSink.AudioTrackProvider{config,attributes,id,ctx->
                val track=provider.getAudioTrack(config,attributes,id,ctx)
                main.post{
                    if(!disposed && track.state==AudioTrack.STATE_INITIALIZED){
                        try{
                            extension.attachToEntityWithAudioTrack(screen,track)
                            Log.i("DuoCinema","film audio attached to screen session="+track.audioSessionId)
                        }catch(e:Exception){Log.w("DuoCinema","spatial audio unavailable",e)}
                    }
                }
                track
            }
            return DefaultAudioSink.Builder(context).setAudioTrackProvider(spatial).build()
        }
    }
    private val exo=ExoPlayer.Builder(context,factory).build()
    private var listener:Player.Listener?=null
    override val currentPosition get()=exo.currentPosition.toInt()
    override val duration get()=exo.duration.coerceIn(0,Int.MAX_VALUE.toLong()).toInt()
    override val isPlaying get()=exo.playWhenReady
    override fun start()=exo.play()
    override fun pause()=exo.pause()
    override fun speed(value:Float)=exo.setPlaybackSpeed(value)
    override fun seek(ms:Int)=exo.seekTo(ms.toLong())
    fun open(surface:Surface,uri:Uri?,movie:RemoteMovie?,prepared:(Int,Int)->Unit,
             buffer:(Boolean)->Unit,ended:()->Unit,failed:(Exception)->Unit){
        exo.setVideoSurface(surface)
        if(movie==null)exo.setMediaItem(MediaItem.fromUri(requireNotNull(uri)))
        else exo.setMediaSource(ProgressiveMediaSource.Factory(DataSource.Factory{PeerData(movie)})
            .createMediaSource(MediaItem.fromUri("peer://movie/stream")))
        listener=object:Player.Listener{
            var loaded=false
            override fun onPlaybackStateChanged(state:Int){
                when(state){
                    Player.STATE_READY->{
                        if(!loaded){
                            loaded=true
                            val format=exo.videoFormat
                            prepared(format?.width?:0,format?.height?:0)
                        }
                        buffer(false)
                    }
                    Player.STATE_BUFFERING->if(loaded)buffer(true)
                    Player.STATE_ENDED->ended()
                }
            }
            override fun onPlayerError(error:PlaybackException)=failed(error)
        }.also{exo.addListener(it)}
        exo.prepare()
    }
    fun reset(){
        listener?.let{exo.removeListener(it)};listener=null
        exo.pause();exo.stop();exo.clearMediaItems();exo.setPlaybackSpeed(1f)
    }
    fun release(){
        listener?.let{exo.removeListener(it)}
        disposed=true
        exo.release()
        extension.release()
    }
}
