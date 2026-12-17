package dev.cxr.duo

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*

private val mint=Color(0xfff6e4d4)
private val ink=Color(0xff101b24)
private val pale=Color(0xffdce6ee)
private fun time(ms:Int) = "%02d:%02d".format(ms/60000,ms/1000%60)
@Composable private fun Label(s:String,c:Color=pale,n:Int=20,mod:Modifier=Modifier){
    BasicText(s,mod,style=TextStyle(color=c,fontSize=n.sp),maxLines=1,overflow=TextOverflow.Ellipsis)
}
@Composable private fun Pill(s:String,on:Boolean=false,click:()->Unit){
    Box(Modifier.padding(horizontal=4.dp).clip(RoundedCornerShape(28.dp))
        .background(if(on) mint else Color(0x0bffffff)).clickable(onClick=click)
        .padding(horizontal=10.dp,vertical=13.dp)){
        Label(s,if(on) ink else pale)
    }
}
@Composable fun Deck(title:String, visible:Boolean, playing:Boolean, position:Int, duration:Int, message:String,
    fov:Int, curve:Int, headSeconds:Int, showFriend:Boolean, mic:Boolean, settings:Boolean, canPick:Boolean,environment:Int,dmOn:Boolean,hasDm:Boolean,retry:Boolean,
    act:(String)->Unit, seek:(Float)->Unit){
    var drag by remember { mutableStateOf<Float?>(null) }
    val frac=(drag ?: (position.toFloat()/duration.coerceAtLeast(1))).coerceIn(0f,1f)
    Box(Modifier.size(900.dp,346.dp),contentAlignment=Alignment.TopCenter){
        if(!visible) return@Box
        Column(Modifier.width(890.dp).clip(RoundedCornerShape(40.dp))
            .background(Brush.verticalGradient(listOf(Color(0xe3242430),Color(0xe011131d))))
            .border(1.dp,Color(0x35ffffff),RoundedCornerShape(40.dp)).padding(24.dp,14.dp),
            horizontalAlignment=Alignment.CenterHorizontally){
            Row(verticalAlignment=Alignment.CenterVertically){
                Label("同映",mint,20)
                Label(message.ifBlank { title },pale,20,Modifier.weight(1f).padding(horizontal=18.dp))
                Label(if(headSeconds>0)"头向指示 · ${headSeconds}s" else "看向银幕，捏住指示 · 短捏菜单",Color(0xffaebecf),16)
                Pill(if(headSeconds>0)"结束" else "头向指示 8s",headSeconds>0){act("point")}
            }
            Row(verticalAlignment=Alignment.CenterVertically){
                Label(time((frac*duration).toInt()),mint,18)
                Canvas(Modifier.weight(1f).padding(horizontal=16.dp).height(48.dp)
                    .pointerInput(duration) { detectTapGestures { seek((it.x/size.width).coerceIn(0f,1f)) } }
                    .pointerInput(duration) {
                        detectDragGestures(onDragStart={ act("drag");drag=(it.x/size.width).coerceIn(0f,1f) },
                            onDragCancel={drag=null;act("release")},
                            onDragEnd={drag?.let(seek);drag=null;act("release")}){change,_ ->
                            change.consume();drag=(change.position.x/size.width).coerceIn(0f,1f)
                        }
                    }){
                    val end=Offset(size.width*frac,center.y)
                    drawLine(Color(0x44ffffff),Offset(0f,center.y),Offset(size.width,center.y),6.dp.toPx(),StrokeCap.Round)
                    drawLine(mint,Offset(0f,center.y),end,6.dp.toPx(),StrokeCap.Round)
                    drawCircle(mint,if(drag==null) 9.dp.toPx() else 13.dp.toPx(),end)
                }
                Label(time(duration),pale,18)
            }
            Row(verticalAlignment=Alignment.CenterVertically){
                Pill("退出"){act("exit")}
                Pill("−10 秒"){act("back")}
                Box(Modifier.padding(horizontal=8.dp).size(58.dp).clip(RoundedCornerShape(50))
                    .background(mint).clickable{act("play")},contentAlignment=Alignment.Center){
                    Canvas(Modifier.size(24.dp)){
                        val w=size.width
                        if(playing) for(x in listOf(.32f,.68f)) drawLine(ink,Offset(x*w,.1f*w),Offset(x*w,.9f*w),.19f*w)
                        else drawPath(Path().apply{moveTo(.2f*w,0f);lineTo(w,w*.5f);lineTo(.2f*w,w);close()},ink)
                    }
                }
                Pill("+10 秒"){act("forward")}
                Pill(if(mic)"关麦" else "开麦",mic){act("mic")}
                Pill("居中"){act("center")}
                if(canPick)Pill("选片"){act("list")}
                if(hasDm)Pill("弹",dmOn){act("dm")}
                if(retry)Pill("重试"){act("retry")}
                Pill("银幕",settings){act("settings")}
                Pill("收起"){act("hide")}
            }
            if(settings){
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment=Alignment.CenterVertically){
                    Label("大小  ")
                    listOf("舒适","影院","巨幕").forEachIndexed{i,s->Pill(s,fov==i){act("size$i")}}
                    Pill("躺好后居中 · 3 秒"){act("timer")}
                    Pill(if(showFriend)"好友指示 · 开" else "好友指示 · 关",showFriend){act("friend")}
                }
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment=Alignment.CenterVertically){
                    Label("曲率  ")
                    listOf("平面","轻弧","中弧","环绕").forEachIndexed{i,s->Pill(s,curve==i){act("curve$i")}}
                    Pill(listOf("随片变光","固定灯光","纯黑")[environment]){act("light")}
                }
            }
        }
    }
}

@Composable fun LibraryPanel(items:List<LocalFilm>,shelfAvailable:Boolean,status:String,mic:Boolean,
    act:(String)->Unit,pick:(LocalFilm)->Unit){
    var page by remember(items){mutableIntStateOf(0)}
    Column(Modifier.width(890.dp).clip(RoundedCornerShape(40.dp)).background(Color(0xf0142030)).padding(24.dp)){
        Row(verticalAlignment=Alignment.CenterVertically){
            Label("同映   /   快速选片",mint,21,Modifier.weight(1f))
            Pill(if(mic)"关麦" else "开麦",mic){act("mic")}
            Pill("头显文件",!shelfAvailable){act("open")}
            if(shelfAvailable)Pill("番映媒体库",true){act("shelf")}
            Pill("返回"){act("list")}
            Pill("退出"){act("exit")}
        }
        Label(if(status.contains("失败") || status.startsWith("无法") || status.startsWith("正在"))status
            else "选中后双方从头播放 · 仅分享所选影片和匹配的弹幕",pale,17)
        Spacer(Modifier.height(12.dp))
        if(!shelfAvailable)Label("点「头显文件」选择本机视频，无需安装番映。",mint,18)
        else if(items.isEmpty())Label("可从「番映媒体库」串流，或点「头显文件」打开视频。")
        items.drop(page*4).take(4).forEach{item->
            Box(Modifier.fillMaxWidth().padding(vertical=3.dp).clip(RoundedCornerShape(16.dp))
                .background(Color(0x14ffffff)).clickable{pick(item)}.padding(13.dp)){
                Label(item.title.replace(Regex("-[a-f0-9]{8} ")," · "))
            }
        }
        if(items.size>4)Row(verticalAlignment=Alignment.CenterVertically){
            Pill("上一页"){page=(page-1).coerceAtLeast(0)}
            Label("  ${page+1} / ${(items.size+3)/4}  ")
            Pill("下一页"){page=(page+1).coerceAtMost((items.size-1)/4)}
        }
    }
}
