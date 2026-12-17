package dev.cxr.duo

import android.app.Activity
import android.content.*
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.*
import android.widget.*
import dev.cxr.duo.platform.LaunchActivity
import java.net.NetworkInterface
import kotlin.concurrent.thread

class Lobby:Activity(){
    private lateinit var panel:LinearLayout
    private lateinit var status:TextView
    private var pending:Room?=null
    private var resumed=false
    override fun onResume(){super.onResume();resumed=true}
    override fun onPause(){resumed=false;super.onPause()}
    private var watching=false
    private var busy=false
    private fun dp(v:Int)=(v*resources.displayMetrics.density).toInt()
    private fun label(t:String,n:Int=17,color:Int=0xffcee0eb.toInt())=TextView(this).apply{
        text=t;textSize=n.toFloat();setTextColor(color);setPadding(0,dp(8),0,dp(8))
    }
    private fun row()=LinearLayout(this).apply{
        gravity=Gravity.CENTER_VERTICAL;setPadding(0,dp(6),0,dp(6));panel.addView(this)
    }
    private fun button(t:String,primary:Boolean=false,action:()->Unit)=Button(this).apply{
        text=t;textSize=17f;isAllCaps=false
        setTextColor(if(primary)0xff122229.toInt() else 0xffeaf2fc.toInt())
        background=GradientDrawable().apply{cornerRadius=dp(16).toFloat()
            setColor(if(primary)0xff90e5d4.toInt() else 0xff28394c.toInt())}
        setPadding(dp(20),0,dp(20),0)
        layoutParams=LinearLayout.LayoutParams(-2,dp(52)).apply{leftMargin=dp(8)}
        setOnClickListener{if(!busy)action()}
    }
    override fun onCreate(state:Bundle?){
        super.onCreate(state)
        panel=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(32),dp(18),dp(32),dp(28))}
        setContentView(ScrollView(this).apply{setBackgroundColor(0xff101925.toInt());addView(panel)})
        home()
    }
    private fun pasteButton(field:EditText)=button("粘贴"){
        val value=getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.text?.toString()?.trim()
        if(value.isNullOrEmpty() || value.length>32000)Toast.makeText(this,"请先复制一条完整的连接信息",Toast.LENGTH_SHORT).show()
        else field.setText(value)
    }
    private fun home(){
        waitingFor=null
        panel.removeAllViews()
        panel.addView(label("同映    /    双人影院",28,0xffffffff.toInt()))
        panel.addView(label("双方使用同映 0.10.0 即可各自选片，没装番映也能选头显文件。",16))
        row().addView(button("创建房间",true){short(null)})
        panel.addView(label("创建后会显示 8 位房间码，私发给朋友即可。房间码有效期 3 分钟。",16))
        panel.addView(label("加入朋友的房间",21,0xffffffff.toInt()))
        val input=EditText(this).apply{
            hint="输入 8 位房间码或粘贴完整邀请";setSingleLine();textSize=16f
            setHintTextColor(0xff98acbf.toInt());setTextColor(-1);inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
        }
        val line=row()
        line.addView(input,LinearLayout.LayoutParams(0,-2,1f));line.addView(pasteButton(input))
        line.addView(button("加入房间",true){
            val digits=input.text.toString().filterNot{it.isWhitespace()}
            if(digits.matches(Regex("[0-9]{8}"))){short(digits);return@button}
            if(input.text.toString().trim().startsWith("TY5R-")){status.text="这是给房主的应答，请在创建 WebRTC 房间的页面粘贴";return@button}
            if(input.text.toString().trim().startsWith("TY5-")){beginRtc(input.text.toString());return@button}
            val info=runCatching{Invite.parse(input.text.toString())}.getOrNull()
            if(info==null)status.text="请输入 8 位数字，或粘贴房主的完整邀请" else connect(Room(applicationContext),info)
        })
        status=label("房间码通过 Cloudflare 交换加密连接信息，影音由双方直连传输。",16,0xff90e5d4.toInt())
        panel.addView(status)
        val toggle=row()
        val options=row().apply{visibility=View.GONE}
        val note=label("房主选择一种方式建房，朋友在上方粘贴邀请。局域网支持 Tailscale，手动 WebRTC 需要互发邀请和应答。",15).apply{visibility=View.GONE}
        panel.addView(note)
        toggle.addView(button("其他连接方式"){
            options.visibility=if(options.visibility==View.GONE)View.VISIBLE else View.GONE
            note.visibility=options.visibility
        })
        options.addView(button("局域网 / IPv6 建房"){connect(Room(applicationContext,true),null)})
        options.addView(button("手动 WebRTC 建房"){beginRtc(null)})
    }
    private fun short(input:String?){
        val r=Room(applicationContext,input==null)
        pending=r
        panel.removeAllViews()
        panel.addView(label(if(r.host)"邀请朋友" else "加入房间",26))
        val code=label("",40,0xff90e5d4.toInt())
        panel.addView(code)
        status=label(if(r.host)"正在创建房间…" else "正在查找房间并尝试直连…")
        panel.addView(status)
        row().addView(button("取消"){pending=null;r.close();home()})
        thread{
            try{
                val broker=ShortRoom(input?:ShortRoom.generate())
                val reply=if(r.host)broker.host(r){digits->
                    runOnUiThread{
                        if(pending===r && !isDestroyed){
                            code.text=digits.chunked(4).joinToString(" ")
                            status.text="等待朋友加入。请在 3 分钟内把这 8 位数字私发给朋友，双方保持同映打开。"
                        }
                    }
                }else{broker.join(r);null}
                if(!r.closed)runOnUiThread{
                    if(pending===r && !isDestroyed){
                        code.text=""
                        status.text="已找到朋友，正在尝试直连…"
                        finishRtc(r,reply)
                    }
                }
            }catch(e:Exception){
                rtcError(r,(e as? ShortRoom.Failure)?.hint?:"房间码连接失败，请检查网络或选择其他连接方式",e)
            }
        }
    }
    private fun beginRtc(offer:String?){
        val r=Room(applicationContext,offer==null)
        pending=r
        panel.removeAllViews()
        panel.addView(label(if(r.host)"WebRTC  ·  邀请朋友" else "WebRTC  ·  回复房主",26))
        status=label("正在收集可用地址，最长约需 7 秒…",17,0xff90e5d4.toInt())
        panel.addView(status)
        row().addView(button("取消"){pending=null;r.close();home()})
        thread{
            try{
                val code=r.prepareRtc(offer)
                runOnUiThread{
                    if(isDestroyed || r!==pending)return@runOnUiThread
                    status.text=if(r.host)"1   私发邀请给朋友，让对方在同映首页粘贴并加入。" else "请把应答私发给房主。房主确认后自动进入影院，请在 90 秒内完成，发完回到同映。"
                    row().addView(button(if(r.host)"复制 WebRTC 邀请" else "复制应答",true){
                        val clip=ClipData.newPlainText("同映 WebRTC",code)
                        clip.description.extras=android.os.PersistableBundle().apply{putBoolean(ClipDescription.EXTRA_IS_SENSITIVE,true)}
                        getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
                        Toast.makeText(this,"已复制，请私发给对方",Toast.LENGTH_SHORT).show()
                    })
                    if(r.host){
                        panel.addView(label("2   把朋友返回的应答粘贴到这里，再点「连接」。"))
                        val input=EditText(this).apply{
                            setSingleLine();hint="TY5R- 开头的应答";setTextColor(-1);setHintTextColor(0xff98acbf.toInt())
                        }
                        val line=row()
                        line.addView(input,LinearLayout.LayoutParams(0,-2,1f));line.addView(pasteButton(input))
                        line.addView(button("连接",true){
                            val reply=input.text.toString().trim()
                            if(!reply.startsWith("TY5R-")){status.text="请粘贴朋友发回的 TY5R- 应答";return@button}
                            line.visibility=View.GONE
                            status.text="正在尝试直连，双方请保持同映打开…"
                            finishRtc(r,reply)
                        })
                    }else finishRtc(r,null)
                    panel.addView(label("只与可信朋友交换代码。此模式通过公共 STUN 寻址，无中继，部分网络无法打洞。",15))
                }
            }catch(e:Exception){rtcError(r,"生成失败，请检查邀请是否完整和网络是否可用",e)}
        }
    }
    private fun finishRtc(r:Room,answer:String?){
        thread{
            try{
                r.attachRtc(answer)
                runOnUiThread{
                    if(isDestroyed || pending!==r)return@runOnUiThread
                    status.text="正在进入影院…"
                    panel.post(object:Runnable{
                        override fun run(){
                            if(isDestroyed || pending!==r)return
                            if(r.closed || (resumed && r.connected))enter(r) else panel.postDelayed(this,200)
                        }
                    })
                }
            }catch(e:Exception){rtcError(r,"双方未能直连，请换网络，或选择局域网 / IPv6 建房。",e)}
        }
    }
    private fun rtcError(r:Room,message:String,e:Exception){
        android.util.Log.w("Duo","RTC "+e.javaClass.simpleName)
        r.close()
        runOnUiThread{if(!isDestroyed && pending===r){pending=null;home();status.text=message}}
    }
    private fun connect(r:Room,info:Invite?){
        busy=true;pending=r;status.text="正在连接…"
        thread {
            try{
                if(info==null)r.listen() else {r.join(info);repeat(100){if(!r.connected && !r.closed)Thread.sleep(10)};check(r.connected)}
                val addresses=if(info==null)routes() else emptyList()
                runOnUiThread{
                    if(isDestroyed || pending!==r){r.close();return@runOnUiThread}
                    busy=false
                    if(info==null)waiting(r,addresses) else enter(r)
                }
            }catch(e:Exception){
                r.close()
                runOnUiThread{busy=false;status.text=if(info==null)"建房失败，请检查网络并重试" else "未能连接。请确认房主还在等待，或让房主在「换个连接方式」里复制另一条邀请。"}
                android.util.Log.w("Duo","connection failed",e)
            }
        }
    }
    private data class Route(val ip:String,val title:String,val hint:String,val rank:Int)
    private fun routes()=NetworkInterface.getNetworkInterfaces().toList().filter{it.isUp}
        .flatMap { nic ->
            nic.inetAddresses.toList().filterNot{it.isLoopbackAddress || it.isLinkLocalAddress || it.isMulticastAddress}
                .mapNotNull { address ->
                    val ip=address.hostAddress?.substringBefore("%") ?: return@mapNotNull null
                    when{
                        nic.name.startsWith("tun") || nic.name.startsWith("wg") ->
                            Route(ip,"虚拟局域网","仅适用于双方已加入且能互访的虚拟局域网。普通代理无法建房直连。",2)
                        address is java.net.Inet4Address ->
                            Route(ip,"同一局域网","两台头显连着同一路由器时优先用这条。访客 Wi-Fi 可能禁止设备互访。",1)
                        (address.address[0].toInt() and 0xe0)==0x20 ->
                            Route(ip,"异地直连","两人在不同地方时先试这条。双方网络都要支持 IPv6 并允许直连。",0)
                        else -> Route(ip,"本地 IPv6","同一网络下的备用连接。",3)
                    }
                }
        }.distinctBy{it.ip}.sortedBy{it.rank}

    private var waitingFor:Room?=null
    private var shownRoutes=emptyList<Route>()
    private var checking=false
    private fun refresh(r:Room,manual:Boolean){
        if(checking || pending!==r || waitingFor!==r || r.closed || r.connected)return
        checking=true
        thread{
            val latest=runCatching{routes()}.getOrNull()
            runOnUiThread{
                checking=false
                if(isDestroyed || pending!==r || waitingFor!==r || r.closed || r.connected)return@runOnUiThread
                val message=when{
                    latest==null -> "未能读取网络，请稍后重试"
                    latest!=shownRoutes -> {
                        renderWaiting(r,latest)
                        "网络已变化，请重新复制邀请"
                    }
                    !manual -> null
                    latest.none{it.rank==0} -> "仍未检测到公网 IPv6，请换用支持 IPv6 的 Wi-Fi"
                    else -> "已检测到公网 IPv6，是否能直连还需朋友尝试加入"
                }
                if(message!=null && resumed)Toast.makeText(this,message,Toast.LENGTH_LONG).show()
            }
        }
    }
    private fun renderWaiting(r:Room,addresses:List<Route>){
        shownRoutes=addresses
        panel.removeAllViews()
        panel.addView(label("等待朋友加入",27))
        val direct=row()
        val detected=addresses.any{it.rank==0}
        direct.addView(label(if(detected)"异地直连  ·  已检测到公网 IPv6" else "异地直连  ·  暂不可用",
            18,if(detected)0xff90e5d4.toInt() else 0xffffcf91.toInt()),LinearLayout.LayoutParams(0,-2,1f))
        direct.addView(button("重新检测"){refresh(r,true)})
        if(!detected)panel.addView(label("当前网络没有公网 IPv6。请换到支持 IPv6 的 Wi-Fi，或让双方加入同一虚拟局域网。局域网邀请不能跨网直连。",16))
        if(addresses.isEmpty()){
            panel.addView(label("未找到可用地址，连接 Wi-Fi 后点「重新检测」。"))
        }else{
            val names=addresses.mapIndexed{i,a->
                val n=addresses.take(i).count{it.title==a.title}
                if(n==0)a.title else a.title+" · 备用 "+n
            }
            val heading=label("",21,0xff90e5d4.toInt())
            val hint=label("",16)
            panel.addView(heading);panel.addView(hint)
            val controls=row()
            val raw=label("",15).apply{setTextIsSelectable(true);visibility=View.GONE}
            val feedback=label("",16,0xff90e5d4.toInt())
            val options=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;visibility=View.GONE}
            val details=button("查看邀请"){
                raw.visibility=if(raw.visibility==View.VISIBLE)View.GONE else View.VISIBLE
            }
            val toggle=button("换个连接方式"){
                options.visibility=if(options.visibility==View.VISIBLE)View.GONE else View.VISIBLE
            }
            fun choose(i:Int){
                heading.text="当前方式  ·  "+names[i]
                hint.text=addresses[i].hint
                raw.text=r.invite.copy(address=addresses[i].ip).format()
                raw.visibility=View.GONE;options.visibility=View.GONE
                feedback.text=if(i==0)"只需发送一条邀请，朋友加入后自动进入影院。" else "已切换，请重新复制邀请发给朋友。"
            }
            controls.addView(button("复制邀请",true){
                val clip=ClipData.newPlainText("同映",raw.text.toString())
                clip.description.extras=android.os.PersistableBundle().apply{putBoolean(ClipDescription.EXTRA_IS_SENSITIVE,true)}
                getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
                feedback.text="已复制。请把整条邀请私发给朋友，然后回到这里等待。"
            })
            if(addresses.size>1)controls.addView(toggle)
            controls.addView(details)
            panel.addView(feedback)
            panel.addView(raw)
            options.addView(label("这些邀请都通往同一个房间。连接失败时再换一条。",16))
            addresses.forEachIndexed{i,a->
                val item=LinearLayout(this).apply{gravity=Gravity.CENTER_VERTICAL;setPadding(0,dp(4),0,dp(4))}
                item.addView(button(names[i]){choose(i)})
                item.addView(label("   "+a.hint,15),LinearLayout.LayoutParams(0,-2,1f))
                options.addView(item)
            }
            panel.addView(options)
            panel.addView(label("朋友打开同映，在「加入朋友的房间」粘贴整条邀请，点「加入房间」。",16))
            panel.addView(label("邀请包含连接地址和房间凭证。请勿公开分享，重新建房后需发送新邀请。",15))
            choose(0)
        }
        row().addView(button("取消建房"){r.close();pending=null;home()})
    }
    private fun waiting(r:Room,addresses:List<Route>){
        waitingFor=r
        renderWaiting(r,addresses)
        panel.post(object:Runnable{
            private var ticks=0
            override fun run(){
                if(pending!==r || watching || isDestroyed)return
                if(r.closed){home();status.text=r.failure;return}
                if(resumed && ++ticks%10==0)refresh(r,false)
                if(r.connected && !isFinishing && !isDestroyed && resumed)enter(r) else panel.postDelayed(this,300)
            }
        })
    }
    private fun enter(r:Room){
        if(isFinishing || isDestroyed || r.closed){r.close();pending=null;home();status.text="连接已结束";return}
        watching=true;Room.active=r;pending=null
        startActivityForResult(Intent(this,LaunchActivity::class.java),20)
    }
    override fun onActivityResult(code:Int,result:Int,data:Intent?){
        super.onActivityResult(code,result,data)
        if(code==20){watching=false;Room.active?.close();Room.active=null;home()}
    }
    override fun onDestroy(){pending?.close();super.onDestroy()}
}
