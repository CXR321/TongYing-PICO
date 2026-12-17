package dev.cxr.duo

import android.app.Instrumentation
import android.content.Intent
import android.media.MediaPlayer
import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.*
import java.io.File
import kotlin.concurrent.thread
import dev.cxr.duo.platform.LaunchActivity

class Probe:Instrumentation(){
    private var mode=""
    override fun onCreate(args:Bundle?){mode=args?.getString("mode")?:"local";start()}
    private val notes=StringBuilder()
    private fun note(s:String){Log.i("DuoProbe",s);notes.appendLine(s)}
    private fun await(n:Int=180,test:()->Boolean){
        repeat(n){if(test())return;Thread.sleep(100)}
        error("timeout")
    }
    private fun views(v:View):List<View> = listOf(v)+if(v is ViewGroup)(0 until v.childCount).flatMap{views(v.getChildAt(it))} else emptyList()
    override fun onStart(){
        var ok=false
        val a=Room(targetContext,true)
        val b=Room(targetContext)
        var screen:android.media.ImageReader?=null
        val x=MediaPlayer()
        val y=MediaPlayer()
        val file=File(targetContext.filesDir,"v5offer")
        val answer=File(targetContext.filesDir,"v5answer")
        try{
            var checked=0
            for(size in 0..2)for(curve in 0..3)for(aspect in listOf(4f/3,16f/9,2.39f)){
                val mesh=CinemaSurface(size,curve,aspect)
                for(u in listOf(.001f,.24f,.5f,.87f,.999f))for(v in listOf(.01f,.5f,.99f)){
                    val p=mesh.position(Mark(u,v))
                    val hit=checkNotNull(mesh.hit(.23f,-.17f,-.25f,p.x-.23f,p.y+.17f,p.z+.25f))
                    check(kotlin.math.abs(hit.u-u)<.0001f && kotlin.math.abs(hit.v-v)<.0001f)
                    checked++
                }
                check(mesh.hit(0f,0f,0f,5f,0f,-1f)==null)
            }
            check(PeerAim.parse("H 1 500 10001",1,0)==null)
            check(PeerAim.parse("H 1 500 500",2,0)==null)
            check(PeerAim.parse("H 1 500 500",1,0)?.active(1,700)==false)
            val pinch=PinchPoint()
            pinch.begin(3,1000);pinch.move(3,Mark(.32f,.47f))
            check(pinch.current(1349)==null && pinch.end(3,1349))
            pinch.begin(5,2000);pinch.move(5,Mark(.32f,.47f))
            pinch.move(6,null)
            check(pinch.current(2350)==Mark(.32f,.47f) && !pinch.end(5,2400))
            check(pinch.current(2500)==null)
            pinch.begin(7,3000);pinch.move(7,Mark(.9f,.1f));check(pinch.current(19000)==null)
            note("projection checks $checked; short/long pinch, release, timeout OK")
            val list=library(targetContext.contentResolver)
            note("library count="+list.size)
            val video=list.firstOrNull{item->
                val key=commentKey(item.title)?:return@firstOrNull false
                runCatching{targetContext.contentResolver.openInputStream(android.net.Uri.parse("content://dev.cxr.banying.progress/dm/$key"))?.use{it.read()>=0}==true}.getOrDefault(false)
            }?:list.firstOrNull{commentKey(it.title)!=null} ?: run {
                check(mode=="reverseFile")
                LocalFilm(android.net.Uri.EMPTY,"")
            }
            val stage=mode=="stage" || mode=="shortGuest"
            val external=mode.startsWith("external")
            val rtc=mode=="reverseRtc" || mode=="rtc" || mode=="externalRtc"
            if(mode=="ui" || mode=="short"){
                val lobby=startActivitySync(Intent(targetContext,Lobby::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as Lobby
                runOnMainSync{
                    val v=views(lobby.window.decorView)
                    check(v.filterIsInstance<Button>().none{it.text=="选择 A"})
                    if(mode=="short")v.filterIsInstance<Button>().first{it.text=="创建房间"}.performClick()
                    else{
                        v.filterIsInstance<Button>().first{it.text=="其他连接方式"}.performClick()
                        v.filterIsInstance<Button>().first{it.text=="局域网 / IPv6 建房"}.performClick()
                    }
                }
                if(mode=="short"){
                    var digits=""
                    await(320){
                        runOnMainSync{
                            digits=views(lobby.window.decorView).filterIsInstance<TextView>()
                                .map{it.text.toString().replace(" ","")}.firstOrNull{it.matches(Regex("[0-9]{8}"))}.orEmpty()
                        }
                        digits.isNotEmpty()
                    }
                    note("short code shown")
                    ShortRoom(digits).join(b)
                    b.attachRtc()
                }else{
                var info:Invite?=null
                await{
                    runOnMainSync{
                        info=views(lobby.window.decorView).filterIsInstance<TextView>().mapNotNull{runCatching{Invite.parse(it.text.toString())}.getOrNull()}.firstOrNull()
                    }
                    info!=null
                }
                b.join(info!!.copy(address="127.0.0.1"))
                }
                await{LaunchActivity.current?.command!=null}
                val active=checkNotNull(Room.active)
                note("host inside cinema without selection")
                Thread.sleep(3000)
                if(mode=="short")active.publish(video.uri) else runOnMainSync{LaunchActivity.current?.command?.invoke("pickFirst")}
                await{b.film!=null}
                val f=checkNotNull(b.film)
                note("selected, comments="+loadTimeline(b,f)?.count)
                y.setDataSource(RemoteMovie(b,f));y.setVolume(0f,0f);y.prepare()
                val g=Sync(b,y);g.reset(f.id);g.loaded()
                repeat(75){g.tick();Thread.sleep(80)}
                note("guest time "+y.currentPosition)
                check(y.currentPosition>1000)
                runOnMainSync{LaunchActivity.current?.command?.invoke("list")}
                repeat(16){g.tick();Thread.sleep(80)}
                check(!y.isPlaying)
                runOnMainSync{LaunchActivity.current?.command?.invoke("pickFirst")}
                await{b.film?.id==2}
                y.reset();y.setDataSource(RemoteMovie(b,b.film!!));y.prepare()
                g.reset(2);g.loaded()
                repeat(55){g.tick();Thread.sleep(80)}
                note("reselection time "+y.currentPosition)
                check(y.currentPosition>1000 && !active.closed)
                ok=true;return
            }
            if(mode=="externalShort" || mode=="externalPoint" || mode=="externalShelf"){
                file.delete()
                a.attachRtc(ShortRoom(ShortRoom.generate()).host(a){file.writeText(it)})
            }else if(rtc){
                val offer=a.prepareRtc()
                val reply=if(external){
                    answer.delete();file.writeText(offer)
                    await(400){answer.exists() && answer.length()>50}
                    Thread.sleep(200);answer.readText().trim()
                }else b.prepareRtc(offer)
                note("WebRTC offer and reply ready")
                if(!external)thread{runCatching{b.attachRtc()}.onFailure{note(it.toString())}}
                a.attachRtc(reply)
            }else{
                val digits=ShortRoom.generate()
                val published=java.util.concurrent.CountDownLatch(1)
                if(mode=="shortGuest"){
                    thread{
                        runCatching{a.attachRtc(ShortRoom(digits).host(a){published.countDown()})}
                            .onFailure{note(it.javaClass.simpleName)}
                    }
                    check(published.await(24,java.util.concurrent.TimeUnit.SECONDS))
                }else a.listen()
                if(external)file.writeText(a.invite.format())
                else if(stage){
                    val lobby=startActivitySync(Intent(targetContext,Lobby::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as Lobby
                    runOnMainSync{
                        val v=views(lobby.window.decorView)
                        v.filterIsInstance<EditText>().single().setText(if(mode=="shortGuest")digits else a.invite.format())
                        v.filterIsInstance<Button>().single{it.text=="加入房间"}.performClick()
                    }
                }else b.join(a.invite)
            }
            await(350){a.connected}
            check(a.film==null)
            note("paired without film")
            if(mode.startsWith("reverse")){
                await{b.guestEnabled}
                Room.active=b
                targetContext.startActivity(Intent(targetContext,LaunchActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                await{LaunchActivity.current?.command!=null}
                fun cmd(s:String)=runOnMainSync{LaunchActivity.current?.command?.invoke(s)}
                Thread.sleep(1000)
                cmd("list")
                Thread.sleep(1200)
                if(mode=="reverseFile")cmd("open") else if(mode=="reverseShelf")cmd("shelf") else cmd("pickFirst")
                await(900){a.film!=null}
                val first=a.film!!
                check(first.uri==null)
                note("guest selected, host comments="+loadTimeline(a,first)?.count)
                if(mode=="reverseFile"){
                    // A video-only MediaPlayer needs a video output to drive its clock.
                    screen=android.media.ImageReader.newInstance(640,360,android.graphics.ImageFormat.PRIVATE,3)
                    screen.setOnImageAvailableListener({it.acquireLatestImage()?.close()}, android.os.Handler(android.os.Looper.getMainLooper()))
                    x.setSurface(screen.surface)
                    note("Shelf accessible="+LaunchActivity.current?.hasShelf())
                }
                x.setDataSource(RemoteMovie(a,first));x.setVolume(0f,0f);x.prepare()
                val h=Sync(a,x);h.reset(1);h.loaded()
                fun step(n:Int){repeat(n){h.tick();Thread.sleep(80)}}
                step(70);check(x.currentPosition>1000)
                note("host decoded "+x.videoWidth+"x"+x.videoHeight)
                cmd("play");step(14);check(!x.isPlaying)
                h.command("S 12500");step(20);check(kotlin.math.abs(x.currentPosition-12500)<400)
                cmd("play");step(22);check(x.currentPosition>13000)
                note("guest pause, host seek, guest resume OK")
                if(mode=="reverseFile"){ok=true;return}
                a.publish(video.uri);await{b.film?.id==2}
                x.reset();x.setDataSource(targetContext,video.uri);x.prepare()
                h.reset(2);h.loaded();step(55);check(x.currentPosition>1000)
                note("host took over")
                b.publish(video.uri);await{a.film?.id==3}
                x.reset();x.setDataSource(RemoteMovie(a,a.film!!));x.prepare()
                h.reset(3);h.loaded();step(52);check(x.currentPosition>1000)
                note("guest took over again, voice frames="+a.voicePackets)
                ok=true;return
            }
            if(external){
                Room.active=a
                targetContext.startActivity(Intent(targetContext,LaunchActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                await{LaunchActivity.current?.command!=null}
                Thread.sleep(1200)
                if(mode=="externalShelf"){
                    runOnMainSync{LaunchActivity.current?.command?.invoke("shelf")}
                    await(1200){a.film!=null}
                    note("PC stream="+a.film?.uri?.isShelfStream())
                }else a.publish(video.uri)
                await{a.film!=null}
                note("host UI published "+a.film!!.size+" comments "+a.film!!.dmSize)
                if(mode=="externalPoint"){
                    await(300){a.friendAim!=null}
                    note("PC aim received")
                    runOnMainSync{LaunchActivity.current?.command?.invoke("point")}
                    await(650){a.friendAim==null}
                    note("PC aim cleared")
                }
                await(800){a.closed}
                note("voice frames "+a.voicePackets)
                check(a.voicePackets>0)
            }else{
                if(stage)await{LaunchActivity.current?.command!=null}
                a.publish(video.uri)
                val guest=if(stage)checkNotNull(Room.active) else b
                await{guest.film!=null}
                val f=guest.film!!
                note("movie "+f.size+" dm "+f.dmSize)
                check(f.dmSize>0)
                x.setDataSource(targetContext,video.uri);x.setVolume(0f,0f);x.prepare()
                val h=Sync(a,x);h.reset(1);h.loaded()
                if(stage){
                    repeat(130){h.tick();Thread.sleep(80)}
                    note("guest cinema ready, host time "+x.currentPosition)
                    check(x.currentPosition>1000)
                    runOnMainSync{LaunchActivity.current?.command?.invoke("play")}
                    repeat(20){h.tick();Thread.sleep(80)}
                    check(!x.isPlaying)
                    val before=x.currentPosition
                    runOnMainSync{LaunchActivity.current?.command?.invoke("forward")}
                    repeat(40){h.tick();Thread.sleep(80)}
                    note("guest paused and jumped, host "+before+" -> "+x.currentPosition)
                    check(!x.isPlaying && x.currentPosition-before in 9000..11000)
                    h.command("P 1")
                    repeat(32){h.tick();Thread.sleep(80)}
                    check(x.isPlaying)
                    runOnMainSync{LaunchActivity.current?.command?.invoke("dm");LaunchActivity.current?.command?.invoke("dm")}
                }else{
                    val dm=ByteArray(f.dmSize)
                    b.fetch(f,-1,dm,dm.size)
                    check(dm.contentEquals(a.film!!.comments))
                    note("verified comments "+loadTimeline(b,f)?.count)
                    val remote=RemoteMovie(b,f)
                    y.setDataSource(remote);y.setVolume(0f,0f);y.prepare()
                    note("remote prepared "+y.videoWidth+"x"+y.videoHeight)
                    val g=Sync(b,y);g.reset(1);g.loaded()
                    fun step(n:Int,op:String){
                        repeat(n){h.tick();g.tick();Thread.sleep(80)}
                        note("$op "+x.currentPosition+"/"+y.currentPosition)
                    }
                    step(42,"autoplay");check(x.isPlaying && y.isPlaying && y.currentPosition>500)
                    g.command("P 0");step(16,"guest pause");check(!x.isPlaying && !y.isPlaying)
                    g.command("S 12500");step(26,"guest seek");check(kotlin.math.abs(x.currentPosition-12500)<300 && kotlin.math.abs(y.currentPosition-12500)<300)
                    h.command("P 1");step(22,"host play");check(x.isPlaying && y.isPlaying)
                    h.command("S 63000");step(35,"host seek");check(y.currentPosition>63000)
                    a.publish(video.uri);await{b.film?.id==2}
                    y.reset();y.setDataSource(RemoteMovie(b,b.film!!));y.prepare()
                    note("reselection prepared")
                }
            }
            ok=true
        }catch(e:Throwable){note(Log.getStackTraceString(e))}
        finally{
            runOnMainSync{LaunchActivity.current?.finish()}
            Thread.sleep(350)
            x.release();screen?.close();y.release();a.close();b.close();file.delete();answer.delete()
            finish(if(ok)-1 else 0,Bundle().apply{putString("result",notes.toString())})
        }
    }
}
