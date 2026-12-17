package dev.cxr.duo

import android.content.ContentResolver
import dev.cxr.arc.Timeline
import android.net.Uri
import android.util.Log
import org.json.JSONObject
import kotlin.math.*

private const val PROVIDER="content://dev.cxr.banying.progress"
fun videoName(cr:ContentResolver,uri:Uri)=runCatching{
    cr.query(uri,arrayOf("_display_name"),null,null,null)?.use{ if(it.moveToFirst())it.getString(it.getColumnIndexOrThrow("_display_name")) else null }
}.getOrNull().orEmpty()
fun commentKey(name:String)=Regex("-([a-f0-9]{8}) 原片[.][^.]+$").find(name)?.groupValues?.get(1)

data class LocalFilm(val uri:Uri,val title:String)

fun library(cr:ContentResolver):List<LocalFilm> = runCatching{
    val folder=Uri.parse("$PROVIDER/videos")
    buildList{
        cr.query(folder,null,null,null,null)?.use{c->
            while(c.moveToNext()){
                val name=c.getString(1)
                add(LocalFilm(android.content.ContentUris.withAppendedId(folder,c.getLong(0)),name))
            }
        }
    }.sortedByDescending{commentKey(it.title)!=null}
}.getOrDefault(emptyList())

fun loadTimeline(r:Room,f:Film):Timeline?{
    if(f.dmSize==0)return null
    val bytes=f.comments ?: ByteArray(f.dmSize).also{r.fetch(f,-1,it,it.size)}
    val data=JSONObject(String(bytes,Charsets.UTF_8))
    require(data.getJSONArray("rows").length()<=100000)
    return Timeline(data)
}


