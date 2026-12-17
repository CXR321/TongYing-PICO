package dev.cxr.duo

import dev.cxr.arc.Hall
import dev.cxr.arc.Timeline
import android.util.Log
import android.content.ContentValues
import android.net.Uri
import org.json.JSONArray
import androidx.compose.foundation.layout.*
import androidx.compose.ui.input.pointer.pointerInput
import com.pico.spatial.ui.foundation.gesture.*
import com.pico.spatial.ui.foundation.gesture.data.InteractionKind
import com.pico.spatial.core.container.SpatialViewContent
import com.pico.spatial.tracking.controller.ControllerTrackingProvider
import com.pico.spatial.tracking.hmd.HMDTrackingProvider
import com.pico.spatial.core.math.Quat
import kotlin.math.*
import kotlinx.coroutines.flow.first
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.*
import com.pico.spatial.core.ecs.*
import com.pico.spatial.core.ecs.resource.*
import com.pico.spatial.core.ecs.video.VideoDimensionMode
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.ui.foundation.content.SpatialView
import com.pico.spatial.ui.foundation.dsl.*
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.platform.LengthUnit
import com.pico.spatial.ui.platform.LocalPhysicalLengthConverter
import com.pico.spatial.ui.platform.LocalSpatialContainerRecenterManager
import com.pico.spatial.ui.platform.SpatialContainerRecenterListener
import dev.cxr.duo.platform.LaunchActivity
import kotlinx.coroutines.*

private fun roll(angle:Float)=Quat(0f,0f,sin(angle*.5f),cos(angle*.5f))
// Correct only the rotation around the optical axis. Straight overhead,
// gravity gives no stable horizontal reference, so use the headset's right axis.
private fun level(q:Quat):Quat {
    val right=q.rotateVector(Vector3(1f,0f,0f))
    val up=q.rotateVector(Vector3(0f,1f,0f))
    fun smooth(t:Float):Float {
        val x=t.coerceIn(0f,1f)
        return x*x*(3f-2f*x)
    }
    val vertical=smooth((hypot(right.y,up.y)-.12f)/.24f)
    val angle=atan2(right.y,up.y)
    // Past the zenith, gravity would roll the screen by 180°. Keep the
    // viewer's own horizontal reference there and when lying on one side.
    val upright=smooth((PI.toFloat()/2-abs(angle))/(PI.toFloat()/4))
    val correction=angle*vertical*upright
    return q*roll(-correction)
}
fun mainApp(scope: SpatialAppScope) = with(scope) {
    Stage("DuoCinema") { PicoTheme { Cinema() } }
}

@Composable
fun Cinema() {
    val host = LaunchActivity.current ?: return
    val room = Room.active ?: return
    val screen=remember { Entity() }
    val mp = remember { ScreenPlayer(host,screen) }
    var texture by remember { mutableStateOf<SurfaceRenderTexture?>(null) }
    var transform by remember { mutableStateOf<TransformComponent?>(null) }
    var ready by remember { mutableStateOf(false) }
    var playing by remember { mutableStateOf(false) }
    var spatial by remember { mutableStateOf<SpatialViewContent?>(null) }
    val hit=remember { Entity() }
    val prefs=remember { host.getSharedPreferences("cinema",0) }
    var environment by remember { mutableIntStateOf(prefs.getInt("environment",0)) }
    var hall by remember { mutableStateOf<Hall?>(null) }
    var aspect by remember { mutableFloatStateOf(16f/9f) }
    val panelWidth=LocalPhysicalLengthConverter.current.dpToLength(900.dp,LengthUnit.Meters)
    var size by remember { mutableIntStateOf(prefs.getInt("size",1)) }
    var curve by remember { mutableIntStateOf(prefs.getInt("curve",1)) }
    var mic by remember { mutableStateOf(false) }
    val companion=remember{Companion(room)}
    val controller=remember{ControllerTrackingProvider()}
    var foreground by remember{mutableStateOf(true)}
    var headSeconds by remember{mutableIntStateOf(0)}
    var showFriend by remember{mutableStateOf(prefs.getBoolean("friend",true))}
    val sync=remember{Sync(room,mp)}
    var connection by remember{mutableStateOf("连接中")}
    var stream by remember{mutableStateOf<RemoteMovie?>(null)}
    var position by remember { mutableIntStateOf(0) }
    var duration by remember { mutableIntStateOf(0) }
    var visible by remember { mutableStateOf(true) }
    var settings by remember { mutableStateOf(false) }
    var dragging by remember { mutableStateOf(false) }
    var stamp by remember { mutableIntStateOf(0) }
    var countdown by remember { mutableIntStateOf(0) }
    var status by remember { mutableStateOf(if(room.host)"请选择影片" else "已连接，等待房主选片") }
    var root by remember { mutableStateOf<Entity?>(null) }
    var remote by remember { mutableStateOf<Entity?>(null) }
    var film by remember { mutableStateOf<VideoComponent?>(null) }
    var applied by remember { mutableStateOf("") }
    var dmBuffer by remember {mutableStateOf<SurfaceRenderTexture?>(null)}
    var dmVideo by remember {mutableStateOf<VideoComponent?>(null)}
    var dmEntity by remember {mutableStateOf<Entity?>(null)}
    var dmTransform by remember {mutableStateOf<TransformComponent?>(null)}
    var dmOn by remember { mutableStateOf(prefs.getBoolean("dm",true)) }
    var current by remember { mutableStateOf<Film?>(null) }
    var playlist by remember { mutableStateOf(room.host) }
    var items by remember { mutableStateOf<List<LocalFilm>>(emptyList()) }
    var timeline by remember(current){mutableStateOf<Timeline?>(null)}
    var dmLabel by remember(current){mutableStateOf("")}
    val title=connection+"  ·  "+if(timeline!=null)"弹幕 ${timeline?.count} 条" else dmLabel
    var canPick by remember{mutableStateOf(room.host || room.guestEnabled)}
    var shelfAvailable by remember{mutableStateOf(false)}
    val browsing=playlist && canPick
    val empty=current==null
    LaunchedEffect(browsing){
        if(browsing){
            shelfAvailable=host.hasShelf()
            items=withContext(Dispatchers.IO){library(host.contentResolver)}
        }
    }
    LaunchedEffect(current){
        val f=current ?: return@LaunchedEffect
        dmLabel=if(f.dmSize>0)"正在载入弹幕" else "无外挂弹幕"
        timeline=withContext(Dispatchers.IO){runCatching{loadTimeline(room,f)}.getOrNull()}
        if(timeline==null && f.dmSize>0)dmLabel="弹幕读取失败"
    }
    LaunchedEffect(dmBuffer,dmOn,timeline,ready,current){
        val layer=dmEntity?:return@LaunchedEffect
        layer.enabled=false
        val surface=dmBuffer?.acquireSurface()?:return@LaunchedEffect
        val track=timeline?:return@LaunchedEffect
        if(!dmOn||!ready)return@LaunchedEffect
        var last=-1
        try{
            while(isActive && ready && timeline===track && surface.isValid){
                val ms=mp.currentPosition
                if(last!=ms){
                    withContext(Dispatchers.Default){
                        val c=surface.lockHardwareCanvas()
                        try{
                            c.drawColor(0,android.graphics.PorterDuff.Mode.CLEAR)
                            c.scale(c.width/1920f,c.height/1080f)
                            track.draw(c,ms)
                        }finally{surface.unlockCanvasAndPost(c)}
                    }
                    if(last<0)layer.enabled=true
                    last=ms
                }
                delay(if(playing)24L else 100L)
            }
        }catch(e:CancellationException){throw e}
        catch(e:Exception){if(!surface.isValid)return@LaunchedEffect;Log.e("DuoCinema","overlay",e);dmLabel="弹幕显示失败"}
        finally{layer.enabled=false}
    }
    val scope=rememberCoroutineScope()
    val tracker=remember { HMDTrackingProvider() }
    LaunchedEffect(root,foreground,current,ready,browsing,size,curve,aspect,showFriend){
        val anchor=root?:return@LaunchedEffect
        val id=current?.id?:return@LaunchedEffect
        if(!ready || browsing || !foreground)return@LaunchedEffect
        val shape=CinemaSurface(size,curve,aspect)
        try{
            while(isActive && room.connected && current?.id==id){
                val now=android.os.SystemClock.elapsedRealtime()
                headSeconds=((companion.headUntil-now+999)/1000).coerceIn(0,8).toInt()
                val busy=companion.update(anchor,tracker,controller,shape,id,showFriend,now)
                delay(if(busy)20L else 80L)
            }
        }finally{companion.stop();headSeconds=0}
    }
    val world=remember { Entity() }
    var base by remember { mutableStateOf<Quat?>(null) }
    var trim by remember { mutableIntStateOf(0) }
    var centering by remember { mutableStateOf<Job?>(null) }
    fun rotateBy(degrees:Int){
        val q=base ?: return
        trim=degrees.coerceIn(-90,90)
        root?.components?.get(TransformComponent::class.java)?.setQuaternion(q*roll(trim*PI.toFloat()/180f))
    }
    fun center(source:String="manual") {
        companion.stop();headSeconds=0
        val target=root ?: return
        centering?.cancel()
        centering=scope.launch {
            if(source=="system") delay(180)
            val pose=withTimeoutOrNull(1400){tracker.dataFlow.first().hmdPose}
                ?: tracker.latestData?.hmdPose
            if(pose==null){
                status="暂时无法定位，请再按居中"
                Log.w("DuoCinema","No pose: ${tracker.state}")
                return@launch
            }
            val tr=target.components[TransformComponent::class.java] ?: return@launch
            val q=level(pose.rotation)
            base=world.convertRotationFrom(q,null)
            tr.setPosition(world.convertPositionFrom(pose.position,null))
            rotateBy(0)
            target.enabled=true
            if(status.startsWith("暂时无法定位"))status=""
            val flat=q.rotateVector(Vector3(1f,0f,0f)).y
            val front=Vector3(0f,0f,-1f)
            val dot=Vector3.dot(q.rotateVector(front),pose.rotation.rotateVector(front))
            Log.i("DuoCinema","center $source forward=$dot rightY=$flat")
        }
    }
    DisposableEffect(tracker){
        Log.i("DuoCinema","tracking ${tracker.start()}")
        onDispose {centering?.cancel();tracker.stop()}
    }
    LaunchedEffect(root){ if(root!=null)center("start") }
    val recenter=LocalSpatialContainerRecenterManager.current
    DisposableEffect(recenter){
        val listener=object:SpatialContainerRecenterListener{
            override fun onRecenter(){
                Log.i("DuoCinema","system recenter")
                countdown=0
                center("system")
                visible=true;stamp++
            }
        }
        recenter.register(listener)
        Log.i("DuoCinema","recenter subscribed")
        onDispose { recenter.unregister(listener);centering?.cancel() }
    }
    fun meshName()=listOf(54,64,76)[size].toString()+"-"+curve+".obj"
    LaunchedEffect(size,curve,film){
        val v=film ?: return@LaunchedEffect
        val key=meshName()
        if(key==applied)return@LaunchedEffect
        try{
            // The SDK releases the previous mesh on replacement, including on A → B → A.
            val fresh=MeshResource.load(key)
            ensureActive()
            dmVideo?.setMesh(MeshResource.load(key))
            v.setMesh(fresh)
            applied=key
        }catch(e:CancellationException){throw e}
        catch(e:Exception){
            Log.e("DuoCinema","screen update failed",e)
            size=prefs.getInt("size",1);curve=prefs.getInt("curve",1)
            status="银幕切换失败，保留原设置"
            return@LaunchedEffect
        }
        prefs.edit().putInt("size",size).putInt("curve",curve).apply()
        Log.i("DuoCinema","size=$size curve=$curve")
    }
    LaunchedEffect(visible,remote){ remote?.enabled=visible }
    LaunchedEffect(remote,size,curve,aspect,panelWidth,browsing,ready){
        val tr=remote?.components?.get(TransformComponent::class.java) ?: return@LaunchedEffect
        val half=Math.toRadians(listOf(54.0,64.0,76.0)[size]*.5)
        val arc=half*listOf(0.0,.4,.72,1.0)[curve]
        val slope=kotlin.math.tan(half)*(if(arc==0.0)1.0 else arc/kotlin.math.sin(arc))/aspect
        val width=1.85f
        val depth=2.35f
        val drop=depth*slope.toFloat()+.08f+width*346f/1800f
        tr.setScaleVector(Vector3(width/panelWidth))
        tr.setPosition(Vector3(0f,if(browsing || !ready)0f else -drop,-depth))
    }
    var playbackSurface by remember { mutableStateOf<android.view.Surface?>(null) }
    LaunchedEffect(hall,environment,current,playing,ready,playbackSurface){
        val h=hall ?: return@LaunchedEffect
        h.room.enabled=environment!=2
        if(environment!=0)h.light(FloatArray(3),1f)
        else if(playing && ready)playbackSurface?.let{h.follow(it)}
    }
    LaunchedEffect(stamp,playing,settings,dragging,countdown,playlist){
        if(playing && !dragging && countdown==0 && !playlist){
            delay(4000);visible=false;settings=false;playlist=false
        }
    }
    LaunchedEffect(countdown){
        if(countdown>0){delay(1000);countdown--;if(countdown==0){center();settings=false;visible=true;stamp++}}
    }
    fun seek(ms:Int){
        if(!ready) return
        position=ms.coerceIn(0,duration)
        sync.command("S $position")
        stamp++
    }
    var opening by remember{mutableStateOf(false)}
    fun publish(uri:Uri){
        if(!canPick || opening || room.closed)return
        opening=true;status=if(uri.isShelfStream())"正在连接番映电脑端，读取影片与弹幕…" else "正在打开影片…"
        scope.launch{
            try{withContext(Dispatchers.IO){room.publish(uri)}}
            catch(e:Exception){Log.e("DuoCinema","selection",e);status=if(uri.isShelfStream())"无法读取电脑影片，请检查番映服务或改选头显文件" else "无法读取影片，请重新选择"}
            finally{opening=false}
        }
    }
    fun act(cmd:String){
        stamp++
        visible=true
        when(cmd){
            "play" -> if(ready)sync.command(if(sync.wanted)"P 0" else "P 1")
            "exit" -> host.finish()
            "back" -> seek(position-10000)
            "forward" -> seek(position+10000)
            "settings" -> {settings=!settings;playlist=false}
            "list" -> if(canPick){sync.command("P 0");playlist=!playlist;settings=false}
            "shelf" -> if(canPick && !opening)runCatching{host.chooseShelf()}.onFailure{status="无法打开媒体库，请安装同签名番映 2.2 或改用头显文件"}
            "open" -> if(canPick && !opening)runCatching{host.chooseVideo()}.onFailure{status="无法打开文件选择器"}
            "dm" -> {dmOn=!dmOn;prefs.edit().putBoolean("dm",dmOn).apply()}
            "retry" -> {current=null;sync.unload(false)}
            "pickFirst" -> if(items.isNotEmpty())publish(items.first().uri)
            "light" -> {environment=(environment+1)%3;prefs.edit().putInt("environment",environment).apply()}
            "timer" -> countdown=3
            "center" -> {countdown=0;center();settings=false}
            "drag" -> dragging=true
            "release" -> dragging=false
            "hide" -> {settings=false;playlist=false;visible=false}
            "mic" -> host.toggleMic()
            "friend" -> {showFriend=!showFriend;prefs.edit().putBoolean("friend",showFriend).apply()}
            "point" -> if(ready){
                companion.headUntil=if(headSeconds>0)0L else android.os.SystemClock.elapsedRealtime()+8000L
                if(companion.headUntil!=0L){settings=false;visible=false}
            }
            else -> if(cmd.startsWith("size")) size=cmd.last().digitToInt()
                    else if(cmd.startsWith("curve")) curve=cmd.last().digitToInt()
        }
    }
    val action by rememberUpdatedState<(String)->Unit>(::act)
    DisposableEffect(host){
        val provider=controller
        var prev=0
        val listener=ControllerTrackingProvider.ControllerActionListener { state ->
            val l=state.left;val r=state.right
            companion.grip=when{r.gripPressed->2;l.gripPressed->1;else->0}
            val stick=if(kotlin.math.abs(l.thumbstickValue.x)+kotlin.math.abs(l.thumbstickValue.y)>.6f) l.thumbstickValue else r.thumbstickValue
            val mask=(if(l.xButtonPressed||r.aButtonPressed) 1 else 0) or
                (if(l.yButtonPressed||r.bButtonPressed) 2 else 0) or
                (if(l.triggerPressed||r.triggerPressed) 4 else 0) or
                (if(stick.x>.78f) 8 else if(stick.x< -.78f) 16 else if(stick.y>.78f) 32 else if(stick.y< -.78f) 64 else 0)
            val edge=mask and prev.inv()
            prev=mask
            if(edge!=0) host.runOnUiThread {
                when{
                    edge and 1!=0 -> action("play")
                    edge and 2!=0 -> action("center")
                    edge and 4!=0 -> if(!visible) action("show") else stamp++
                    edge and 8!=0 -> action("forward")
                    edge and 16!=0 -> action("back")
                    edge and 32!=0 -> action("size"+(size+1).coerceAtMost(2))
                    edge and 64!=0 -> action("size"+(size-1).coerceAtLeast(0))
                }
            }
        }
        provider.addControllerActionListener(listener)
        provider.start()
        onDispose {provider.removeControllerActionListener(listener);provider.stop()}
    }
    DisposableEffect(mp) {
        host.picked={publish(it)};host.command={action(it)}
        host.onLeave={foreground=false;companion.stop();sync.background(true)}
        host.onReturn={foreground=true;sync.background(false)}
        onDispose {
            host.onLeave=null;host.onReturn=null;host.picked=null;host.command=null
            mp.release()
            stream?.close()
        }
    }
    LaunchedEffect(texture,current) {
        val tex=texture ?: return@LaunchedEffect
        val f=current ?: return@LaunchedEffect
        try {
            val surface=checkNotNull(tex.acquireSurface()).also{playbackSurface=it}
            stream=if(f.uri!=null)null else RemoteMovie(room,f)
            mp.open(surface,f.uri,stream,prepared={w,h->
                if(w>0 && h>0){
                    aspect=w.toFloat()/h
                    dmTransform?.setScaleVector(Vector3(1f,16f*h/(9f*w),1f))
                    transform?.setScaleVector(Vector3(1f,16f*h/(9f*w),1f))
                }
                duration=mp.duration;status="";ready=true
                sync.loaded()
                Log.i("DuoCinema","prepared ${w}x${h}")
            },buffer=sync::buffer,ended={
                if(room.host){sync.command("P 0");sync.command("S 0")}
                visible=true
            },failed={e->
                Log.e("DuoCinema","decode",e)
                sync.error();ready=false;playing=false;visible=true;status=room.failure.ifBlank{if(f.uri?.isShelfStream()==true)"电脑串流失败，请检查番映连接后重试" else "播放失败，请重试或更换影片"}
            })
        } catch(e:Exception) { Log.e("DuoCinema","open",e);sync.error();visible=true;status="打开失败，请重试或更换影片" }
    }
    LaunchedEffect(sync) {
        while(isActive){
            canPick=room.host || room.guestEnabled
            val next=room.film
            if(next!=null && next!==current && !room.closed){
                sync.reset(next.id)
                ready=false;playing=false;status="加载影片…"
                position=0;duration=0;playlist=false;visible=true;settings=false;stamp++
                stream?.close();stream=null
                mp.reset()
                current=next
            }
            sync.tick()
            if(!room.host && canPick && current==null && status=="已连接，等待房主选片")status="双方均可选片 · 点选片分享自己的视频"
            mic=room.mic
            if(ready){position=mp.currentPosition;val was=playing;playing=mp.isPlaying;if(was && !playing)visible=true}
            connection=when{
                room.closed -> room.failure
                sync.peerError -> "对方播放失败，请更换影片"
                sync.waiting -> "等待双方就绪"
                current?.uri?.isShelfStream()==true -> "我的电脑串流"
                current!=null && current?.uri==null -> if(room.host)"访客供片" else "房主供片"
                current!=null -> "我的头显供片"
                room.host -> "房主"
                else -> "访客"
            }+if(mic){if(room.speaking)" · 麦克风开" else " · 语音连接中"}else ""
            if(sync.peerError || sync.waiting)visible=true
            if(room.closed){playing=false;visible=true;status=room.failure;mic=false;break}
            delay(80)
        }
    }
    SpatialView(modifier=Modifier.fillMaxSize().pointerInput(spatial,root,foreground,ready,browsing,size,curve,aspect,current){
        val scene=spatial?:return@pointerInput
        val anchor=root?:return@pointerInput
        val shape=CinemaSurface(size,curve,aspect)
        val pinch=companion.pinch
        val down=mutableSetOf<Long>()
        // GazePinch is a system-targeted pointer. No raw eye/hand streams are opened.
        try{
            detectSpatialPointerEvent(host,TargetEntity.any()){ events->
                for(e in events){
                    val id=e.pointerId.value
                    val now=android.os.SystemClock.elapsedRealtime()
                    if(!e.pressed){
                        if(down.remove(id) && (!pinch.owns(id) || pinch.end(id,now)))action("show")
                        continue
                    }
                    if(e.targetedEntity!==hit && !pinch.owns(id))continue
                    if(down.add(id) && ready && foreground && !browsing &&
                        (e.kind==InteractionKind.GazePinch || e.kind==InteractionKind.RayBasedPinch)){
                        pinch.begin(id,now)
                    }
                    if(!pinch.owns(id))continue
                    val v=scene.convertPosition(Vector3(e.x,e.y,e.z),ViewCoordinateSpace.Local,scene.localSpatialCoordinateSpace)
                    val local=anchor.convertPositionFrom(v,world)
                    // Some input sources report only the view-plane x/y on drag.
                    // Recover depth by intersecting that line with the hit box.
                    val axis=anchor.convertRotationFrom(Quat(0f,0f,0f,1f),world).rotateVector(Vector3(0f,0f,1f))
                    val p=if(abs(local.z+3.1f)>.01f && abs(axis.z)>.05f){
                        val t=(-3.1f-local.z)/axis.z
                        Vector3(local.x+t*axis.x,local.y+t*axis.y,-3.1f)
                    }else local
                    val eye=tracker.latestData?.hmdPose?.position?.let{anchor.convertPositionFrom(it,null)}
                    // The collision plane is behind the curved movie. Reproject from
                    // the viewer through the contact, then keep the resulting UV.
                    pinch.move(id,eye?.let{shape.hit(it.x,it.y,it.z,p.x-it.x,p.y-it.y,p.z-it.z)})
                }
                false
            }
        }finally{pinch.clear()}
    },attachments={
        AttachmentPanel("remote") {
            if(browsing && !room.closed) LibraryPanel(items,shelfAvailable,status,mic,{action(it)},{publish(it.uri)})
            else Deck(title,visible,playing,position,duration,if(countdown>0) "看向前方，$countdown 秒后居中" else status,
                size,curve,headSeconds,showFriend,mic,settings,canPick,environment,dmOn,timeline!=null,!ready && !empty && status.contains("失败"),{action(it)},{seek((it*duration).toInt())})
        }
    }, initial={ scene, panels ->
        spatial=scene
        val group=Entity()
        world.components[TransformComponent::class.java]=TransformComponent()
        scene.addEntity(world)
        group.components[TransformComponent::class.java]=TransformComponent()
        world.addChild(group)
        root=group
        transform=TransformComponent().also {
            screen.components[TransformComponent::class.java]=it
            it.setPosition(Vector3(0f,0f,-3f))
        }
        val mat=VideoMaterial(BlendingMode.OPAQUE,VideoDimensionMode.MONO,MaterialCullingMode.BACK,Color4.BLACK)
        val first=meshName()
        val video=VideoComponent(MeshResource.load(first),mat)
        applied=first
        screen.components[VideoComponent::class.java]=video
        group.addChild(screen)
        film=video
        hit.components[TransformComponent::class.java]=TransformComponent().apply{setPosition(Vector3(0f,0f,-3.1f))}
        hit.components[InteractableComponent::class.java]=InteractableComponent()
        hit.components[CollisionComponent::class.java]=CollisionComponent(
            collisionShape=listOf(ShapeResource.createBox(Vector3(5.8f,3.6f,.01f))),
            physicsMaterial=PhysicsMaterialResource())
        group.addChild(hit)
        panels.entity("remote")?.let {
            it.enabled=false
            group.addChild(it)
            remote=it
        }
        val tex=SurfaceRenderTexture(1920,1080,3)
        video.getVideoMaterial().bindSurfaceRenderTexture(tex)
        texture=tex
        try{
            val layer=Entity()
            layer.enabled=false
            dmTransform=TransformComponent().also{
                layer.components[TransformComponent::class.java]=it
                it.setPosition(Vector3(0f,0f,-2.994f))
            }
            val overlay=VideoComponent(MeshResource.load(first),VideoMaterial(BlendingMode.TRANSPARENT,VideoDimensionMode.MONO,MaterialCullingMode.BACK,Color4(0f,0f,0f,0f)))
            layer.components[VideoComponent::class.java]=overlay
            group.addChild(layer)
            val buffer=SurfaceRenderTexture(1920,1080,1)
            overlay.getVideoMaterial().bindSurfaceRenderTexture(buffer)
            dmVideo=overlay;dmEntity=layer;dmBuffer=buffer
        }catch(e:Exception){Log.e("DuoCinema","overlay init",e)}
        try{
            val room=Hall()
            room.create(group)
            hall=room
        }catch(e:Exception){Log.w("DuoCinema","Room unavailable",e)}
        try{companion.create(group)}catch(e:Exception){Log.w("DuoCinema","companion unavailable",e)}
        Log.i("DuoCinema","stage ready")
    })
}
