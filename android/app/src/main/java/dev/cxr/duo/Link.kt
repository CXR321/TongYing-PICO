package dev.cxr.duo

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.*
import java.net.*
import java.security.*
import java.security.cert.X509Certificate
import javax.net.ssl.*

private fun fingerprint(cert:X509Certificate) =
    MessageDigest.getInstance("SHA-256").digest(cert.encoded).take(12).joinToString(""){"%02x".format(it)}

class Identity {
    private val alias = "duo-key2"
    private val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    val pin:String
    val tls:SSLContext
    init {
        if (!store.containsAlias(alias)) {
            val generator = KeyPairGenerator.getInstance("EC","AndroidKeyStore")
            generator.initialize(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN or
                KeyProperties.PURPOSE_VERIFY).setDigests(KeyProperties.DIGEST_SHA256,KeyProperties.DIGEST_NONE).build())
            generator.generateKeyPair()
        }
        pin=fingerprint(store.getCertificate(alias) as X509Certificate)
        val keys=object:X509ExtendedKeyManager(){
            override fun getPrivateKey(name:String)=store.getKey(alias,null) as PrivateKey
            override fun getCertificateChain(name:String)=arrayOf(store.getCertificate(alias) as X509Certificate)
            override fun getClientAliases(type:String?,issuers:Array<out Principal>?)=null
            override fun chooseClientAlias(types:Array<out String>?,issuers:Array<out Principal>?,s:Socket?)=null
            override fun getServerAliases(type:String?,issuers:Array<out Principal>?)=if(type=="EC") arrayOf(alias) else null
            override fun chooseServerAlias(type:String?,issuers:Array<out Principal>?,s:Socket?)=if(type=="EC")alias else null
            override fun chooseEngineServerAlias(type:String?,issuers:Array<out Principal>?,e:SSLEngine?)=if(type=="EC")alias else null
        }
        tls=SSLContext.getInstance("TLS").apply { init(arrayOf(keys),null,null) }
    }
}

data class Invite(val address:String,val port:Int,val pin:String,val code:String){
    fun format()="$address/$port/$pin/$code"
    companion object {
        fun parse(text:String):Invite {
            val parts=text.trim().lowercase().split("/")
            require(parts.size==4 && parts[0].matches(Regex("[0-9a-f:.]+")) &&
                parts[1].toInt() in 1..65535 && parts[2].matches(Regex("[0-9a-f]{24}")) &&
                parts[3].matches(Regex("[0-9]{10}")))
            return Invite(parts[0],parts[1].toInt(),parts[2],parts[3])
        }
    }
    fun client():SSLContext {
        val trust=object:X509TrustManager{
            override fun getAcceptedIssuers()=emptyArray<X509Certificate>()
            override fun checkClientTrusted(c:Array<X509Certificate>,a:String):Unit=error("client")
            override fun checkServerTrusted(c:Array<X509Certificate>,a:String){
                if(c.isEmpty() || fingerprint(c.first())!=pin)
                    throw java.security.cert.CertificateException("房间指纹不符")
            }
        }
        return SSLContext.getInstance("TLS").apply { init(null,arrayOf(trust),null) }
    }
}

class Pipe(src:InputStream,sink:OutputStream,private val stop:()->Unit):Closeable {
    constructor(s:SSLSocket):this(s.inputStream,s.outputStream,{s.close()})
    val input=DataInputStream(BufferedInputStream(src,65536))
    val output=DataOutputStream(BufferedOutputStream(sink,65536))
    @Volatile var closed=false
    fun write(s:String){output.writeUTF(s);output.flush()}
    override fun close(){closed=true;runCatching{stop()}}
}

data class Film(val id:Int,val size:Long,val dmSize:Int,val uri:android.net.Uri?=null,val comments:ByteArray?=null)

class RemoteMovie(private val room:Room,private val film:Film):android.media.MediaDataSource(){
    private val pageSize=256*1024
    private val cache=object:LinkedHashMap<Long,ByteArray>(16,0.75f,true){
        override fun removeEldestEntry(eldest:MutableMap.MutableEntry<Long,ByteArray>?)=size>16
    }
    private var misses=0
    @Volatile private var stopped=false
    override fun getSize()=film.size
    @Synchronized override fun readAt(position:Long,buffer:ByteArray,start:Int,size:Int):Int {
        if(size==0)return 0
        if(stopped || position<0 || position>=film.size || film!==room.film)return -1
        var copied=0
        while(copied<size && position+copied<film.size && !stopped){
            val off=position+copied
            val base=off-off%pageSize
            val page=cache.getOrPut(base){
                val bytes=ByteArray(minOf(pageSize.toLong(),film.size-base).toInt())
                val t=android.os.SystemClock.elapsedRealtime()
                room.fetch(film,base,bytes,bytes.size)
                val ms=android.os.SystemClock.elapsedRealtime()-t
                if(++misses%32==0 || ms>500)android.util.Log.i("Duo","media page $misses in $ms ms")
                bytes
            }
            val from=(off-base).toInt()
            val n=minOf(size-copied,page.size-from)
            page.copyInto(buffer,start+copied,from,from+n)
            copied+=n
        }
        return if(copied>0)copied else -1
    }
    override fun close(){stopped=true}
}
