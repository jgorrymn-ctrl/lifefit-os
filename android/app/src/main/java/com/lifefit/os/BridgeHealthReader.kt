package com.lifefit.os

import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.*
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.reflect.KClass

// Uses the same Health Connect record classes as the original app; never writes to Health Connect.
class BridgeHealthReader(private val hc: HealthConnectClient) {
    companion object {
        val zone: ZoneId = ZoneId.of("America/Toronto")
        val reads = setOf(StepsRecord::class, WeightRecord::class, BodyFatRecord::class,
            RestingHeartRateRecord::class, HeartRateVariabilityRmssdRecord::class, SleepSessionRecord::class)
            .map { HealthPermission.getReadPermission(it) }.toSet()
    }
    data class WindowResult(val records: List<JSONObject>, val missingPermissions: List<String>,
                            val errors: List<String>)
    suspend fun readWindow(first: LocalDate, last: LocalDate, now: Instant = Instant.now()): WindowResult {
        require(!last.isBefore(first) && !last.isAfter(now.atZone(zone).toLocalDate()))
        val start = first.atStartOfDay(zone).toInstant()
        val end = minOf(last.plusDays(1).atStartOfDay(zone).toInstant(), now)
        if (!end.isAfter(start)) return WindowResult(emptyList(), emptyList(), emptyList())
        val range = TimeRangeFilter.between(start,end)
        val permissions = hc.permissionController.getGrantedPermissions()
        val all = mutableListOf<JSONObject>()
        val missing = mutableListOf<String>()
        val errors = mutableListOf<String>()
        suspend fun <T:Record> page(type: KClass<T>, name:String, transform:(T)->JSONObject) {
            if (HealthPermission.getReadPermission(type) !in permissions) { missing.add(name); return }
            try {
                val records = mutableListOf<JSONObject>()
                var token: String? = null
                val visited = mutableSetOf<String>()
                do {
                    val reply = hc.readRecords(ReadRecordsRequest(type,range,pageSize=500,pageToken=token))
                    records.addAll(reply.records.map(transform))
                    token = reply.pageToken
                    if (token != null && !visited.add(token)) error("Repeated Health Connect page")
                } while (token != null)
                all.addAll(records)
            } catch(e: CancellationException) { throw e }
            catch(e: Exception) { errors.add(name + ": " + e.javaClass.simpleName) }
        }
        fun instant(metric:String,unit:String,record:Record,time:Instant,offset:Int?,value:Number?=null):JSONObject =
            JSONObject().put("metric",metric).put("unit",unit)
                .put("id",record.metadata.id).put("source",record.metadata.dataOrigin.packageName)
                .put("modified",record.metadata.lastModifiedTime.toString()).put("start",time.toString())
                .put("startOffset",offset?:JSONObject.NULL).apply { if(value!=null)put("value",value) }
        page(StepsRecord::class,"steps") { r ->
            instant("steps","count",r,r.startTime,r.startZoneOffset?.totalSeconds,r.count)
                .put("end",r.endTime.toString()).put("endOffset",r.endZoneOffset?.totalSeconds?:JSONObject.NULL)
        }
        page(WeightRecord::class,"weight") { r -> instant("weight","kg",r,r.time,r.zoneOffset?.totalSeconds,r.weight.inKilograms) }
        page(BodyFatRecord::class,"bodyFat") { r -> instant("bodyFat","%",r,r.time,r.zoneOffset?.totalSeconds,r.percentage.value) }
        page(RestingHeartRateRecord::class,"rhr") { r -> instant("rhr","bpm",r,r.time,r.zoneOffset?.totalSeconds,r.beatsPerMinute) }
        page(HeartRateVariabilityRmssdRecord::class,"hrv") { r -> instant("hrv","ms",r,r.time,r.zoneOffset?.totalSeconds,r.heartRateVariabilityMillis) }
        page(SleepSessionRecord::class,"sleep") { r ->
            val stages=JSONArray()
            r.stages.forEach { stages.put(JSONObject().put("start",it.startTime.toString()).put("end",it.endTime.toString()).put("stage",it.stage)) }
            instant("sleep","session",r,r.startTime,r.startZoneOffset?.totalSeconds)
                .put("end",r.endTime.toString()).put("endOffset",r.endZoneOffset?.totalSeconds?:JSONObject.NULL)
                .put("title",r.title?:JSONObject.NULL).put("stages",stages)
        }
        // Official aggregate API respects user-configured activity priority, rather than summing raw steps.
        // Null is omitted, not converted to a zero. Daily intervals use Toronto local midnights (DST-aware).
        if(HealthPermission.getReadPermission(StepsRecord::class) in permissions) {
            var day=first
            while(!day.isAfter(last)) {
                val a=day.atStartOfDay(zone)
                val b=day.plusDays(1).atStartOfDay(zone)
                val actualEnd=minOf(b.toInstant(),now)
                if(actualEnd.isAfter(a.toInstant())) {
                    try {
                        val totals=hc.aggregate(AggregateRequest(setOf(StepsRecord.COUNT_TOTAL),TimeRangeFilter.between(a.toInstant(),actualEnd)))
                        val count=totals[StepsRecord.COUNT_TOTAL]
                        if(count!=null) all.add(JSONObject().put("metric","stepsTotal").put("unit","count")
                            .put("id",day.toString()).put("source","health-connect-aggregate")
                            .put("modified",now.toString()).put("start",a.toInstant().toString()).put("end",actualEnd.toString())
                            .put("startOffset",a.offset.totalSeconds).put("endOffset",actualEnd.atZone(zone).offset.totalSeconds)
                            .put("value",count).put("origins",JSONArray(totals.dataOrigins.map{it.packageName}.sorted())))
                    } catch(e:CancellationException){throw e}
                    catch(e:Exception){errors.add("steps aggregate "+day+": "+e.javaClass.simpleName)}
                }
                day=day.plusDays(1)
            }
        }
        return WindowResult(all.sortedWith(compareBy({it.getString("metric")},{it.getString("source")},{it.getString("id")},{it.getString("modified")})),missing,errors)
    }
}
