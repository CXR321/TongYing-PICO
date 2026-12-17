package dev.cxr.duo

import kotlin.math.*

data class Mark(val u:Float,val v:Float){
    fun eased(to:Mark?,alpha:Float):Mark = when{
        to==null -> this
        abs(to.u-u)+abs(to.v-v)<.00015f || abs(to.u-u)+abs(to.v-v)>.45f->to
        else->Mark(u+(to.u-u)*alpha,v+(to.v-v)*alpha)
    }
}
data class PeerAim(val film:Int,val mark:Mark,val at:Long){
    fun active(id:Int,now:Long)=film==id && now-at in 0..650
    companion object {
        fun parse(line:String,id:Int?,now:Long):PeerAim?{
            val a=line.split(' ')
            if(id==null || a.size!=4 || a[0]!="H" || a[1].toIntOrNull()!=id)return null
            val x=a[2].toIntOrNull()?.takeIf{it in 0..10000}?:return null
            val y=a[3].toIntOrNull()?.takeIf{it in 0..10000}?:return null
            return PeerAim(id,Mark(x/10000f,y/10000f),now)
        }
    }
}
data class LocalPoint(val x:Float,val y:Float,val z:Float)

// Inverse of Arc/screens.cjs. The viewer is inside the curved screen's cylinder.
// UV coordinates stay in movie space, independent of the other user's pose.
class CinemaSurface(size:Int,curve:Int,aspect:Float){
    private val half=listOf(54f,64f,76f)[size]*(PI.toFloat()/360f)
    val arc=half*listOf(0f,.4f,.72f,1f)[curve]
    private val radius=if(arc==0f)0f else 3f*tan(half)/(sin(arc)+tan(half)*(1f-cos(arc)))
    val width=if(arc==0f)6f*tan(half) else 2f*radius*arc
    val height=width/aspect
    fun angle(m:Mark)=(2*m.u-1)*arc
    fun position(m:Mark):LocalPoint{
        val t=angle(m)
        return LocalPoint(if(arc==0f)(m.u-.5f)*width else radius*sin(t),(.5f-m.v)*height,-3f+radius*(1-cos(t)))
    }
    val rightEdge=position(Mark(1f,.5f))
    fun hit(x:Float,y:Float,z:Float,dx:Float,dy:Float,dz:Float):Mark?{
        if(dz>=-.04f)return null
        val t=if(arc==0f)(-3f-z)/dz else {
            val cz=z+3f-radius
            val a=dx*dx+dz*dz
            val b=x*dx+cz*dz
            val disc=b*b-a*(x*x+cz*cz-radius*radius)
            if(disc<0)return null
            (sqrt(disc)-b)/a
        }
        if(t<=0)return null
        val u=.5f+if(arc==0f)(x+dx*t)/width else atan2(x+dx*t,radius-3f-z-dz*t)/(2f*arc)
        val v=.5f-(y+dy*t)/height
        return if(u in 0f..1f && v in 0f..1f)Mark(u,v) else null
    }
}

// Only a deliberate hold shares a mark. A short pinch remains a panel tap.
class PinchPoint {
    private var start=0L
    private var finger:Long?=null
    private var mark:Mark?=null
    fun begin(id:Long,now:Long){
        if(finger==null){finger=id;start=now;mark=null}
    }
    fun owns(id:Long)=finger==id
    fun move(id:Long,value:Mark?){if(owns(id))mark=value}
    fun end(id:Long,now:Long):Boolean{
        if(!owns(id))return false
        val tap=now-start<350
        clear()
        return tap
    }
    fun held(now:Long):Boolean{
        if(now-start>15000)clear()
        return finger!=null && now-start>=350
    }
    fun current(now:Long)=if(held(now))mark else null
    fun clear(){finger=null;mark=null}
}
