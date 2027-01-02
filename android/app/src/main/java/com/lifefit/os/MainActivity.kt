package com.lifefit.os

import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.time.LocalDate

/** Lightweight bridge, not a second training dashboard. Test package installs separately by default. */
class MainActivity : ComponentActivity() {
    private lateinit var status:TextView
    private lateinit var details:TextView
    private lateinit var firstDate:EditText
    private lateinit var endpoint:EditText
    private lateinit var device:EditText
    private lateinit var key:EditText
    private lateinit var config:BridgeConfig
    private var job:Job?=null
    private val permissionLauncher=registerForActivityResult(PermissionController.createRequestPermissionResultContract()){ refresh() }
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        config=BridgeConfig(this)
        val view=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(26,40,26,32)}
        val scroll=ScrollView(this).apply{addView(view)}
        fun label(text:String,size:Float=16f)=TextView(this).apply{this.text=text;textSize=size;setPadding(0,8,0,8);view.addView(this)}
        fun field(hint:String,value:String="",secret:Boolean=false)=EditText(this).apply{
            this.hint=hint;setText(value);isSingleLine=true;inputType=if(secret)InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_CLASS_TEXT;view.addView(this)
        }
        fun button(text:String,f:()->Unit)=Button(this).apply{this.text=text;setAllCaps(false);setOnClickListener{f()};view.addView(this)}
        label("LifeFit Health Bridge • Test 2",25f)
        label("Private test • Training & Nutrition remains your main app")
        label("Package: "+packageName)
        status=label("Checking Health Connect…")
        button("Review read permissions"){hc()?.let{permissionLauncher.launch(BridgeHealthReader.reads)}}
        button("Request older history (if supported)"){hc()?.let{if(BridgeSync.historySupported(it))permissionLauncher.launch(BridgeHealthReader.reads+HealthPermissionName.history)else status.text="Older history permission unavailable on this Android version."}}
        firstDate=field("Audit / backfill start (YYYY-MM-DD)",LocalDate.now(BridgeHealthReader.zone).toString())
        button("Read-only audit (no upload)"){work{
            val client=hc()?:error("Health Connect unavailable")
            val reader=BridgeHealthReader(client)
            val start=LocalDate.parse(firstDate.text.toString())
            val today=LocalDate.now(BridgeHealthReader.zone)
            require(!start.isAfter(today)&&!start.isBefore(today.minusYears(10)))
            var cursor=start
            val counts=linkedMapOf<String,Int>();val earliest=mutableMapOf<String,String>();val latest=mutableMapOf<String,String>()
            val gaps=mutableSetOf<String>()
            while(!cursor.isAfter(today)){
                val end=minOf(cursor.plusDays(6),today)
                status.text="Reading "+cursor+" to "+end+"…"
                val r=reader.readWindow(cursor,end)
                gaps.addAll(r.missingPermissions.map{"Missing permission: "+it});gaps.addAll(r.errors)
                for(p in r.records){
                    val k=p.getString("metric")+" · "+p.getString("source")
                    val instant=p.getString("start")
                    counts[k]=(counts[k]?:0)+1
                    earliest[k]=minOf(earliest[k]?:instant,instant);latest[k]=maxOf(latest[k]?:instant,instant)
                }
                cursor=end.plusDays(1)
            }
            details.text=if(counts.isEmpty())"No records returned (not zero measurements)." else counts.entries.joinToString("\n") { (k,n)->"$k: $n\n  "+earliest[k]+" to "+latest[k] }
            if(gaps.isNotEmpty())details.append("\n\nUnavailable / incomplete:\n"+gaps.joinToString("\n"))
            config.saveAudit(details.text.toString())
            status.text="Local audit finished. No measurements uploaded."
        }}
        details=label(config.lastAudit()?:"Audit results will appear here.",15f)
        label("Secure pairing (not enabled during audit)",20f)
        label("Use only the private test endpoint and device key supplied during approved setup. The app never contains your Site's master credentials.")
        endpoint=field("HTTPS pairing endpoint",config.endpoint())
        device=field("Device ID",config.device())
        key=field("Device signing key (64 hex characters)",secret=true)
        button("Save pairing"){try{config.pair(endpoint.text.toString(),device.text.toString().trim(),key.text.toString().trim());key.setText("");status.text="Paired locally. Sync Now to test upload."}catch(_:Exception){status.text="Pairing details invalid."}}
        button("Sync Now (last 7 days)"){work{
            val today=LocalDate.now(BridgeHealthReader.zone);show(BridgeSync(this).sync(BridgeSync.recentStart(config,today),today))
        }}
        button("Backfill from selected date"){work{
            val start=LocalDate.parse(firstDate.text.toString())
            val today=LocalDate.now(BridgeHealthReader.zone)
            require(!start.isAfter(today)&&!start.isBefore(today.minusYears(10)))
            show(BridgeSync(this).sync(start,today,true))
        }}
        button("Restart backfill cursor"){config.cursor(null);status.text="Backfill cursor reset; existing records untouched."}
        button("Enable background sync"){work{
            check(config.paired()){"Pair first"}
            val client=hc()?:error("Health Connect unavailable")
            if(!BridgeSync.backgroundSupported(client)){status.text="This Android version does not support background reads.";return@work}
            if(HealthPermissionName.background !in client.permissionController.getGrantedPermissions()){
                permissionLauncher.launch(BridgeHealthReader.reads+HealthPermissionName.background);status.text="Grant optional background read permission, then tap Enable again.";return@work
            }
            config.background(true);BridgeWorker.enable(this);status.text="Background sync enabled (approximately every six hours, Android may delay)."
        }}
        button("Pause background sync"){config.background(false);BridgeWorker.disable(this);status.text="Background sync paused."}
        button("Cancel current operation"){job?.cancel();status.text="Operation cancelled. Earlier accepted batches remain safe."}
        button("Unpair device"){BridgeWorker.disable(this);config.unpair();endpoint.setText("");device.setText("");key.setText("");refresh()}
        setContentView(scroll)
        refresh()
    }
    private fun hc():HealthConnectClient?=if(HealthConnectClient.getSdkStatus(this)==HealthConnectClient.SDK_AVAILABLE)HealthConnectClient.getOrCreate(this)else null
    private fun refresh(){
        if(!::status.isInitialized)return
        lifecycleScope.launch{
            try {
                val h=hc()
                val granted=h?.permissionController?.getGrantedPermissions().orEmpty()
                if(job?.isActive==true)return@launch
                status.text=(if(h==null)"Health Connect unavailable" else (BridgeHealthReader.reads.count{it in granted}.toString()+" of 6 core read permissions"))+
                    "\nHistory access: "+(HealthPermissionName.history in granted)+" · Background access: "+(HealthPermissionName.background in granted)+
                    "\nLast successful sync: "+(config.lastSuccess()?:"Never")+"\nPaired: "+config.paired()+" · Background enabled: "+config.background()
            }catch(_:Exception){status.text="Health Connect status unavailable"}
        }
    }
    private fun work(f:suspend ()->Unit){
        if(job?.isActive==true){status.text="An operation is already running.";return}
        job=lifecycleScope.launch{
            try{status.text="Working…";f()}catch(e:CancellationException){throw e}
            catch(_:Exception){status.text="Operation incomplete. No existing platform records were changed. Retry after checking access and pairing."}
        }
    }
    private fun show(o:BridgeSync.Outcome){
        status.text=(if(o.finished)"Sync successful" else "Sync incomplete — check permissions/history")+
            "\nAccepted records: "+o.count+"\nLast successful sync: "+(config.lastSuccess()?:"Never")
        details.text=(o.missing.map{"Missing: "+it}+o.errors).joinToString("\n")
    }
}
