package dev.cxr.duo

import android.os.SystemClock.elapsedRealtime
import com.pico.spatial.core.ecs.*
import com.pico.spatial.core.ecs.resource.*
import com.pico.spatial.core.math.*
import com.pico.spatial.tracking.controller.ControllerTrackingProvider
import com.pico.spatial.tracking.hmd.HMDTrackingProvider
import kotlin.math.*

private fun yaw(a:Float)=Quat(0f,sin(a/2),0f,cos(a/2))
private fun pitch(a:Float)=Quat(sin(a/2),0f,0f,cos(a/2))

private class Piece(val node:Entity,val tr:TransformComponent){
    private var shown=false
    fun show(value:Boolean){
        if(value!=shown){node.enabled=value;shown=value}
    }
}
class Companion(private val room:Room){
    @Volatile var grip=0
    val pinch=PinchPoint()
    var headUntil=0L
    private lateinit var rest:Piece
    private lateinit var point:Piece
    private lateinit var mine:Piece
    private lateinit var theirs:Piece
    private val seat=Vector3(.84f,-.24f,-.29f)
    private var lastSent:Mark?=null
    private var sentAt=0L
    private var lastId=0
    private var smoothed:Mark?=null
    private var peer:Mark?=null
    private var activeGrip=0
    private var lastPose:Any?=null
    private var poseTime=0L
    private var lastScreen:CinemaSurface?=null
    private var lastPeer:Mark?=null
    private var built=false
    suspend fun create(parent:Entity){
        val mat=UnlitMaterial.create(BlendingMode.OPAQUE)
        mat.setBaseColor(Color4(1f,1f,1f,1f))
        mat.setBaseColorTexture(TextureResource.load("glove.png",option=TextureCreateOption().apply{
            textureEncoding=TextureEncoding.SRGB
        }))
        suspend fun piece(name:String):Piece{
            val model=ModelComponent(MeshResource.load("$name.obj"),mat)
            val e=Entity()
            e.enabled=false
            val t=TransformComponent()
            e.components[TransformComponent::class.java]=t
            e.components[ModelComponent::class.java]=model
            parent.addChild(e)
            return Piece(e,t)
        }
        rest=piece("glove-rest")
        point=piece("glove-aim")
        mine=piece("mark-self")
        theirs=piece("mark-friend")
        rest.tr.setPosition(seat)
        rest.tr.setQuaternion(yaw(.52f)*pitch(-.38f))
        point.tr.setPosition(seat)
        built=true
        android.util.Log.i("DuoCinema","companion ready")
    }
    private fun place(piece:Piece,s:CinemaSurface,m:Mark,depth:Float){
        val p=s.position(m)
        val a=s.angle(m)
        // Offset toward the viewer so the reticle clears both video and comments.
        val scale=1f+depth/p.z
        piece.tr.setPosition(Vector3(p.x*scale,p.y*scale,p.z+depth))
        piece.tr.setQuaternion(yaw(-a))
        piece.show(true)
    }
    private fun transmit(id:Int,m:Mark?,now:Long){
        if(m==null){
            if(lastSent!=null)room.point(lastId,null)
        }else{
            val dt=now-sentAt
            val prev=lastSent
            if(prev!=null && id==lastId && (dt<50 || dt<180 && abs(prev.u-m.u)+abs(prev.v-m.v)<.0015f))return
            room.point(id,m)
            sentAt=now
        }
        lastId=id;lastSent=m
    }
    fun stop(){
        pinch.clear();headUntil=0;grip=0;smoothed=null;peer=null;lastPeer=null
        transmit(lastId,null,elapsedRealtime())
        if(built){mine.show(false);theirs.show(false);rest.show(false);point.show(false)}
    }
    fun update(root:Entity,tracker:HMDTrackingProvider,controller:ControllerTrackingProvider,
               screen:CinemaSurface,id:Int,showFriend:Boolean,now:Long):Boolean{
        if(!built)return false
        val h=tracker.latestData?.hmdPose
        val eye=h?.let{root.convertPositionFrom(it.position,null)}
        val side=grip
        val raw=if(pinch.held(now))pinch.current(now) else if(side!=0){
            val data=controller.latestData
            if(lastPose!==data){lastPose=data;poseTime=now}
            val pose=if(side==1)data?.left else data?.right
            if(pose!=null && now-poseTime<350){
                val p=root.convertPositionFrom(pose.position,null)
                val d=root.convertRotationFrom(pose.rotation,null).rotateVector(Vector3(0f,0f,-1f))
                screen.hit(p.x,p.y,p.z,d.x,d.y,d.z)
            }else null
        }else if(headUntil>now && eye!=null){
            val d=root.convertRotationFrom(h.rotation,null).rotateVector(Vector3(0f,0f,-1f))
            screen.hit(eye.x,eye.y,eye.z,d.x,d.y,d.z)
        }else null
        val local=if(raw==null || side!=activeGrip)raw else smoothed?.eased(raw,.45f)?:raw
        smoothed=local;activeGrip=side
        if(local!=null)place(mine,screen,local,.031f) else mine.show(false)
        transmit(id,local,now)
        val target=room.friendAim?.takeIf{showFriend && it.active(id,now)}?.mark
        val aim=if(target==null)null else peer?.eased(target,.48f)?:target
        peer=aim
        // Suppress the entire glove if leaning brings it into the screen's sightline.
        val edge=screen.rightEdge
        val clear=showFriend && eye!=null && eye.x<.55f &&
            (seat.x-eye.x-.19f)>max(0f,eye.z-seat.z+.19f)*max(0f,edge.x-eye.x)/
                max(.1f,eye.z-edge.z)+.04f
        rest.show(clear && aim==null)
        point.show(clear && aim!=null)
        if(aim==null)theirs.show(false)
        else if(aim!=lastPeer || screen!==lastScreen){
            place(theirs,screen,aim,.019f)
            val p=screen.position(aim)
            val dx=p.x-seat.x;val dz=p.z-seat.z
            point.tr.setQuaternion(yaw(atan2(-dx,-dz))*pitch(atan2(p.y-seat.y,hypot(dx,dz))))
        }
        lastPeer=aim;lastScreen=screen
        return pinch.held(now) || side!=0 || headUntil>now || (aim!=null && aim!=target)
    }
}
