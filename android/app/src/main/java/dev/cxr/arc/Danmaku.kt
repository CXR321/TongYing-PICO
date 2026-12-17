package dev.cxr.arc

import android.content.ContentResolver
import android.graphics.*
import android.net.Uri
import android.util.Log
import org.json.JSONObject
import kotlin.math.*

private const val PROVIDER="content://dev.cxr.banying.progress"
fun videoName(cr:ContentResolver,uri:Uri)=runCatching{
    cr.query(uri,arrayOf("_display_name"),null,null,null)?.use{ if(it.moveToFirst())it.getString(0) else null }
}.getOrNull().orEmpty()
fun commentKey(name:String)=Regex("-([a-f0-9]{8}) 原片[.][^.]+$").find(name)?.groupValues?.get(1)

fun syncComments(cr:ContentResolver,key:String,force:Boolean)=runCatching{
    cr.query(Uri.parse("$PROVIDER/sync/$key?force="+if(force)"1" else "0"),null,null,null,null)
        ?.use { if(it.moveToFirst())it.getInt(0) else -1 } ?: -1
}.getOrDefault(-1)

fun readComments(cr:ContentResolver,key:String)=runCatching {
    cr.openInputStream(Uri.parse("$PROVIDER/dm/$key"))?.bufferedReader()?.use{ Timeline(JSONObject(it.readText())) }
}.onFailure { Log.w("ArcCinema","comments unavailable $it") }.getOrNull()

class Timeline(data:JSONObject){
    private data class Cue(val start:Int,val end:Int,val text:String,val color:Int,val y:Float,val width:Float,val fixed:Boolean)
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply{
        textSize=data.getDouble("font").toFloat().coerceIn(18f,86f)
    }
    private val alpha=data.getInt("opacity").coerceIn(0,100)*255/100
    private val duration=data.getInt("duration").coerceIn(2000,30000)
    private val cues=ArrayList<Cue>()
    val count=data.getJSONArray("rows").length()
    init {
        val step=paint.textSize*1.2f
        val lanes=arrayOfNulls<Cue>(((1080*(1-data.getInt("bottom").coerceIn(0,80)/100f)-12)/step).toInt().coerceAtLeast(1))
        val rows=data.getJSONArray("rows")
        for(i in 0 until count){
            val row=rows.getJSONArray(i)
            val time=row.getInt(0)
            val mode=row.getString(1)
            val fixed=mode=="Top"||mode=="Bottom"
            val text=row.getString(3).take(300)
            val w=paint.measureText(text)
            val lane=(if(mode=="Bottom")lanes.indices.reversed() else lanes.indices).firstOrNull{ n->
                val before=lanes[n]
                // Test spacing at entry and at the previous comment's exit.
                before==null || time>=before.end || (!fixed && !before.fixed &&
                    (time-before.start)*(1920f+before.width)/duration>before.width+32 &&
                    (before.end-time)*(1920f+w)/duration<1888f)
            } ?: continue
            val cue=Cue(time,time+(if(fixed)5000 else duration),text,row.getInt(2),10+lane*step-paint.ascent(),w,fixed)
            cues.add(cue)
            lanes[lane]=cue
        }
        Log.i("ArcCinema","comments loaded $count scheduled ${cues.size}")
    }
    fun draw(canvas:Canvas,ms:Int){
        var lo=0
        var hi=cues.size
        while(lo<hi){
            val mid=(lo+hi)/2
            if(cues[mid].start<=ms)lo=mid+1 else hi=mid
        }
        for(i in lo-1 downTo 0){
            val c=cues[i]
            if(ms-c.start>max(duration,5000))break
            if(ms>=c.end)continue
            val x=if(c.fixed)(1920f-c.width)/2 else 1920f-(1920f+c.width)*(ms-c.start)/duration
            paint.color=alpha shl 24
            canvas.drawText(c.text,x+1.5f,c.y+1.5f,paint)
            paint.color=(alpha shl 24) or (c.color and 0xffffff)
            canvas.drawText(c.text,x,c.y,paint)
        }
    }
}
