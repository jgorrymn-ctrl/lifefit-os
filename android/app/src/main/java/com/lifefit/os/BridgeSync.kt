package com.lifefit.os

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.HealthConnectFeatures
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import androidx.work.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

class BridgeConfig(context:Context) {
    private val prefs=EncryptedSharedPreferences.create(context,"lifefit_bridge_secure",
        MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM)
    fun endpoint()=prefs.getString("endpoint","")!!
    fun device()=prefs.getString("device","")!!
    fun key()=prefs.getString("key","")!!
    fun paired()=endpoint().isNotBlank()&&device().isNotBlank()&&key().isNotBlank()
    fun pair(endpoint:String,device:String,key:String){
        val u=URI(endpoint.trim())
        require(u.scheme=="https"&&u.host!=null&&u.userInfo==null&&u.port==-1&&u.path=="/v1/health-sync"&&u.query==null&&u.fragment==null)
        require(device.matches(Regex("[A-Za-z0-9_.:-]{1,120}"))&&key.matches(Regex("[a-f0-9]{64}")))
        check(prefs.edit().putString("endpoint",u.toString()).putString("device",device).putString("key",key).commit())
    }
    fun unpair(){check(prefs.edit().remove("endpoint").remove("device").remove("key").putBoolean("background",false).remove("backfillCursor").commit())}
    fun lastAudit()=prefs.getString("lastAudit",null)
    fun saveAudit(report:String){check(prefs.edit().putString("lastAudit",report).commit())}
    fun lastSuccess()=prefs.getString("lastSuccess",null)
    fun markSuccess(){check(prefs.edit().putString("lastSuccess",Instant.now().toString()).commit())}
    fun background()=prefs.getBoolean("background",false)
    fun background(v:Boolean){check(prefs.edit().putBoolean("background",v).commit())}
    fun cursor()=prefs.getString("backfillCursor",null)
    fun cursor(day:LocalDate?){check(prefs.edit().apply{if(day==null)remove("backfillCursor")else putString("backfillCursor",day.toString())}.commit())}
}
class BridgeSync(private val context:Context){
    companion object {
        private val mutex=Mutex()
        fun hex(b:ByteArray)=b.joinToString(""){"%02x".format(it.toInt() and 255)}
        fun sha(s:String)=hex(MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8)))
        fun signature(key:String,timestamp:String,body:String):String {
            val secret=key.chunked(2).map{it.toInt(16).toByte()}.toByteArray()
            return hex(Mac.getInstance("HmacSHA256").apply{init(SecretKeySpec(secret,"HmacSHA256"))}.doFinal((timestamp+"\n"+body).toByteArray(Charsets.UTF_8)))
        }
        fun recentStart(config:BridgeConfig,today:LocalDate):LocalDate {
            val last=config.lastSuccess()?.let { runCatching { Instant.parse(it).atZone(BridgeHealthReader.zone).toLocalDate() }.getOrNull() }
            return minOf(today.minusDays(6),last?.minusDays(2)?:today.minusDays(6))
        }
        fun backgroundSupported(hc:HealthConnectClient)=hc.features.getFeatureStatus(HealthConnectFeatures.FEATURE_READ_HEALTH_DATA_IN_BACKGROUND)==HealthConnectFeatures.FEATURE_STATUS_AVAILABLE
        fun historySupported(hc:HealthConnectClient)=hc.features.getFeatureStatus(HealthConnectFeatures.FEATURE_READ_HEALTH_DATA_HISTORY)==HealthConnectFeatures.FEATURE_STATUS_AVAILABLE
    }
    private val http=OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .callTimeout(30,TimeUnit.SECONDS).build()
    data class Outcome(val count:Int,val missing:List<String>,val errors:List<String>,val finished:Boolean)
    suspend fun sync(first:LocalDate,last:LocalDate,fullBackfill:Boolean=false):Outcome=mutex.withLock {
        withContext(Dispatchers.IO){
            val config=BridgeConfig(context);check(config.paired()){"Pair the device first"}
            val hc=HealthConnectClient.getOrCreate(context);val reader=BridgeHealthReader(hc)
            var cursor=if(fullBackfill)config.cursor()?.let(LocalDate::parse)?.coerceAtLeast(first)?:first else first
            var count=0;val missing=mutableSetOf<String>();val errors=mutableListOf<String>()
            // One bounded week at a time; a failed upload never advances the cursor.
            while(!cursor.isAfter(last)){
                val stop=minOf(cursor.plusDays(6),last)
                val result=reader.readWindow(cursor,stop)
                missing.addAll(result.missingPermissions);errors.addAll(result.errors)
                for(chunk in result.records.chunked(40)){
                    val records=JSONArray(chunk)
                    val id=sha(config.device()+"|"+records.toString())
                    val payload=JSONObject().put("schema","health-connect-1").put("deviceId",config.device()).put("batchId",id).put("records",records).toString()
                    val timestamp=System.currentTimeMillis().toString()
                    val req=Request.Builder().url(config.endpoint())
                        .header("x-health-timestamp",timestamp)
                        .header("x-health-signature",signature(config.key(),timestamp,payload))
                        .post(payload.toRequestBody("application/json".toMediaType())).build()
                    http.newCall(req).execute().use{r->
                        check(r.isSuccessful){"Upload failed (HTTP "+r.code+")"}
                        val ack=JSONObject(r.body?.string()?:error("Missing acknowledgement"))
                        check(ack.optString("batchId")==id&&ack.optInt("accepted",-1)==chunk.size){"Invalid acknowledgement"}
                    }
                    count+=chunk.size
                }
                if(result.errors.isNotEmpty()){
                    // For older history, attempt newer windows even when one is permission-restricted.
                    // Do not advance persistent backfill cursor past the earliest failed window.
                    if(!fullBackfill)break
                }
                cursor=stop.plusDays(1)
                if(fullBackfill&&errors.isEmpty()&&missing.isEmpty())config.cursor(cursor)
            }
            val complete=errors.isEmpty()&&missing.isEmpty()&&cursor.isAfter(last)
            if(complete){config.markSuccess();if(fullBackfill)config.cursor(null)}
            Outcome(count,missing.toList(),errors,complete)
        }
    }
}
class BridgeWorker(context:Context,params:WorkerParameters):CoroutineWorker(context,params){
    override suspend fun doWork():Result {
        val config=BridgeConfig(applicationContext)
        if(!config.paired()||!config.background())return Result.success()
        if(HealthConnectClient.getSdkStatus(applicationContext)!=HealthConnectClient.SDK_AVAILABLE)return Result.success()
        val hc=HealthConnectClient.getOrCreate(applicationContext)
        if(!BridgeSync.backgroundSupported(hc)||HealthPermissionName.background !in hc.permissionController.getGrantedPermissions())return Result.success()
        return try{
            val today=LocalDate.now(BridgeHealthReader.zone)
            val r=BridgeSync(applicationContext).sync(BridgeSync.recentStart(config,today),today)
            if(r.finished)Result.success() else Result.failure()
        }catch(e:CancellationException){throw e}catch(e:Exception){Result.retry()}
    }
    companion object{
        private const val name="lifefit-health-sync"
        fun enable(context:Context) {
            val request=PeriodicWorkRequestBuilder<BridgeWorker>(6,TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).setRequiresBatteryNotLow(true).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL,30,TimeUnit.MINUTES)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(name,ExistingPeriodicWorkPolicy.KEEP,request)
        }
        fun disable(context:Context){WorkManager.getInstance(context).cancelUniqueWork(name)}
    }
}
object HealthPermissionName {
    const val background="android.permission.health.READ_HEALTH_DATA_IN_BACKGROUND"
    const val history="android.permission.health.READ_HEALTH_DATA_HISTORY"
}
