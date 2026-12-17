package dev.cxr.duo.platform
import android.os.Bundle
import com.pico.spatial.ui.platform.stub.SpatialLaunchActivity

class LaunchActivity : SpatialLaunchActivity() {
    var picked:((android.net.Uri)->Unit)?=null
    var command:((String)->Unit)?=null
    private val file=registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()){uri->
        if(uri?.scheme=="content")picked?.invoke(uri)
    }
    fun chooseVideo(){file.launch(arrayOf("video/*"))}
    private val shelf=registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()){result->
        val uri=result.data?.data
        if(result.resultCode==RESULT_OK && uri!=null && uri.scheme=="content" &&
            uri.authority=="dev.cxr.banying.progress" &&
            (uri.path?.matches(Regex("/(videos/[0-9]+|stream/[a-f0-9-]{36}/[0-9]+)"))==true)){
            picked?.invoke(uri)
        }
    }
    fun hasShelf()=runCatching {
        val pkg="dev.cxr.banying"
        val pm=packageManager
        checkSelfPermission("dev.cxr.banying.PROGRESS")==android.content.pm.PackageManager.PERMISSION_GRANTED &&
            pm.checkSignatures(packageName,pkg)==android.content.pm.PackageManager.SIGNATURE_MATCH &&
            pm.getActivityInfo(android.content.ComponentName(pkg,"$pkg.Shelf\$Pick"),0).enabled
    }.getOrDefault(false)
    fun chooseShelf(){
        shelf.launch(android.content.Intent().setClassName("dev.cxr.banying","dev.cxr.banying.Shelf\$Pick"))
    }
    var onLeave: (() -> Unit)? = null
    var onReturn:(()->Unit)?=null
    fun toggleMic(){
        val room=dev.cxr.duo.Room.active ?: return
        if(room.mic)room.mic=false
        else if(checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)==android.content.pm.PackageManager.PERMISSION_GRANTED)room.mic=true
        else requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO),18)
    }
    override fun onRequestPermissionsResult(code:Int,names:Array<out String>,results:IntArray){
        super.onRequestPermissionsResult(code,names,results)
        if(code==18 && results.firstOrNull()==android.content.pm.PackageManager.PERMISSION_GRANTED)dev.cxr.duo.Room.active?.mic=true
    }
    override fun onResume(){super.onResume();onReturn?.invoke()}
    override fun onPause() {
        onLeave?.invoke()
        super.onPause()
    }
    companion object { var current: LaunchActivity? = null }
    override fun onCreate(savedInstanceState: Bundle?) {
        current = this
        super.onCreate(savedInstanceState)
    }
    override fun onDestroy() {
        if (current === this) {current = null;if(!isChangingConfigurations) dev.cxr.duo.Room.active?.close()}
        super.onDestroy()
    }
}
