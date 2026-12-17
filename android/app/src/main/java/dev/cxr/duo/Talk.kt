package dev.cxr.duo

import android.media.*
import android.media.audiofx.*
import kotlin.concurrent.thread

object Talk {
    private const val RATE=16000
    private const val FRAME=640
    fun run(room:Room,p:Pipe){
        val tx=thread(name="DuoMic"){
            try{
                val buf=ByteArray(FRAME)
                while(!room.closed && !p.closed){
                    if(!room.mic){
                        p.output.writeByte(0);p.output.flush()
                        Thread.sleep(200)
                        continue
                    }
                    if(room.context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)!=android.content.pm.PackageManager.PERMISSION_GRANTED){
                        room.mic=false;continue
                    }
                    val size=maxOf(4*FRAME,AudioRecord.getMinBufferSize(RATE,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT))
                    val mic=AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION,RATE,
                        AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT,size)
                    var echo:AcousticEchoCanceler?=null
                    var noise:NoiseSuppressor?=null
                    try{
                        echo=runCatching{AcousticEchoCanceler.create(mic.audioSessionId)}.getOrNull()
                        noise=runCatching{NoiseSuppressor.create(mic.audioSessionId)}.getOrNull()
                        runCatching{echo?.enabled=true;noise?.enabled=true}
                        mic.startRecording()
                        room.speaking=true
                        while(room.mic && !room.closed && !p.closed){
                            check(mic.read(buf,0,FRAME)==FRAME)
                            if(!room.mic)break
                            p.output.writeByte(1);p.output.write(buf);p.output.flush()
                        }
                    }finally{
                        room.speaking=false
                        echo?.release();noise?.release();mic.release()
                    }
                }
            }catch(_:Exception){p.close()}
        }
        var speaker:AudioTrack?=null
        try{
            val buf=ByteArray(FRAME)
            while(!room.closed){
                if(p.input.readUnsignedByte()==0)continue
                p.input.readFully(buf)
                room.voicePackets++
                if(speaker==null){
                    speaker=AudioTrack.Builder().setAudioAttributes(AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                        .setAudioFormat(AudioFormat.Builder().setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                        .setBufferSizeInBytes(maxOf(4*FRAME,AudioTrack.getMinBufferSize(RATE,AudioFormat.CHANNEL_OUT_MONO,AudioFormat.ENCODING_PCM_16BIT))).build()
                    speaker.play()
                }
                check(speaker.write(buf,0,FRAME)==FRAME)
            }
        }finally{p.close();tx.interrupt();speaker?.release()}
    }
}
