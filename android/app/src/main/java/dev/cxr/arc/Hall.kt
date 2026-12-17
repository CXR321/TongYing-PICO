package dev.cxr.arc

import android.graphics.Bitmap
import android.view.PixelCopy
import android.view.Surface
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.pico.spatial.core.ecs.*
import com.pico.spatial.core.ecs.resource.*
import com.pico.spatial.core.math.Color4
import kotlinx.coroutines.*

class Hall {
    val room=Entity()
    private val glows=mutableListOf<Pair<UnlitMaterial,Float>>()
    private val tint=FloatArray(3)
    private suspend fun layer(name:String, strength:Float) {
        val additive=strength>0f
        val mat=UnlitMaterial.create(if(additive) BlendingMode.ADD else BlendingMode.OPAQUE)
        val texture=TextureResource.load("$name.png",option=TextureCreateOption().apply {
            textureEncoding=TextureEncoding.SRGB
        })
        mat.setBaseColorTexture(texture)
        mat.setBaseColor(if(additive) Color4.BLACK else Color4(1f,1f,1f,1f))
        val part=Entity()
        part.components[TransformComponent::class.java]=TransformComponent()
        part.components[ModelComponent::class.java]=ModelComponent(MeshResource.load("$name.obj"),mat)
        room.addChild(part)
        if(additive) glows.add(mat to strength)
    }
    suspend fun create(parent:Entity) {
        room.components[TransformComponent::class.java]=TransformComponent()
        layer("night",0f)
        parent.addChild(room)
        try {
            layer("ripple",.049f)
            layer("haze",.004f)
        } catch(e:CancellationException){throw e}
        catch(e:Exception){Log.w("ArcCinema","Light layer unavailable",e)}
        Log.i("ArcCinema","Lake ready, light layers=${glows.size}")
    }
    fun light(rgb:FloatArray, factor:Float){
        val average=(rgb[0]+rgb[1]+rgb[2])/3f
        for(i in 0..2){
            val value=(.82f*rgb[i]+.18f*average).coerceIn(0f,.84f)
            tint[i]+=(value*value-tint[i])*factor
        }
        for((m,k) in glows)m.setBaseColor(Color4(k*tint[0],k*tint[1],k*tint[2],1f))
    }
    // Sample the existing video buffer. Never start another decoder for lighting.
    suspend fun follow(surface:Surface) {
        if(glows.isEmpty())return
        val handler=Handler(Looper.getMainLooper())
        val thumb=Bitmap.createBitmap(32,18,Bitmap.Config.ARGB_8888)
        val pixels=IntArray(32*12)
        var failures=0
        var logged=false
        try {
            delay(350)
            while(currentCoroutineContext().isActive && surface.isValid){
                val result=CompletableDeferred<Int>()
                PixelCopy.request(surface,thumb,{code->result.complete(code)},handler)
                val code=withTimeoutOrNull(1500){result.await()}
                if(code!=PixelCopy.SUCCESS){
                    if(code==null || ++failures>=3){
                        Log.w("ArcCinema","Fixed lighting, surface copy code=$code")
                        light(FloatArray(3),1f)
                        return
                    }
                    delay(500)
                    continue
                }
                failures=0
                if(!logged){Log.i("ArcCinema","Ambient surface sampling active");logged=true}
                thumb.getPixels(pixels,0,32,0,3,32,12)
                val rgb=FloatArray(3)
                for(pixel in pixels)for(i in 0..2)
                    rgb[i]+=((pixel shr (16-i*8)) and 255)/(255f*pixels.size)
                repeat(14){light(rgb,.16f);delay(60)}
            }
        }catch(e:CancellationException){throw e}
        catch(e:Exception){Log.w("ArcCinema","Using fixed lights",e);light(FloatArray(3),1f)}
    }
}
