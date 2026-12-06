package za.fleetcam.drivelog

import android.content.Context
import android.content.Intent
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

/** Reads steps, sleep and heart rate that a watch app (e.g. Volkano Fit) writes into Health Connect. Read-only. */
object HealthBridge {
    @JvmField
    val PERMS: Set<String> = setOf(
        HealthPermission.getReadPermission(StepsRecord::class),
        HealthPermission.getReadPermission(SleepSessionRecord::class),
        HealthPermission.getReadPermission(HeartRateRecord::class)
    )

    @JvmStatic
    fun sdkStatus(ctx: Context): Int = HealthConnectClient.getSdkStatus(ctx)

    @JvmStatic
    fun available(ctx: Context): Boolean = sdkStatus(ctx) == HealthConnectClient.SDK_AVAILABLE

    @JvmStatic
    fun needsUpdate(ctx: Context): Boolean = sdkStatus(ctx) == HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED

    @JvmStatic
    fun granted(ctx: Context): Boolean {
        if (!available(ctx)) return false
        return try {
            runBlocking { HealthConnectClient.getOrCreate(ctx).permissionController.getGrantedPermissions().containsAll(PERMS) }
        } catch (e: Exception) { false }
    }

    @JvmStatic
    fun permissionIntent(ctx: Context): Intent =
        PermissionController.createRequestPermissionResultContract().createIntent(ctx, PERMS)

    private fun range(a: Long, b: Long) = TimeRangeFilter.between(Instant.ofEpochMilli(a), Instant.ofEpochMilli(b))

    /** Day totals for each day start (ms), sleep sessions and heart-rate samples in the given ranges. Returns JSON. */
    @JvmStatic
    fun read(ctx: Context, dayStarts: LongArray, sleepFrom: Long, sleepTo: Long, hrFrom: Long, hrTo: Long): String = runBlocking {
        val c = HealthConnectClient.getOrCreate(ctx)
        val out = JSONObject()
        val days = JSONArray()
        for (s in dayStarts) {
            val d = JSONObject().put("start", s)
            try {
                val r = c.aggregate(AggregateRequest(
                    setOf(StepsRecord.COUNT_TOTAL, HeartRateRecord.BPM_AVG, HeartRateRecord.BPM_MIN, HeartRateRecord.BPM_MAX),
                    range(s, s + 86_400_000L)))
                r[StepsRecord.COUNT_TOTAL]?.let { d.put("steps", it) }
                r[HeartRateRecord.BPM_AVG]?.let { d.put("hrAvg", it) }
                r[HeartRateRecord.BPM_MIN]?.let { d.put("hrMin", it) }
                r[HeartRateRecord.BPM_MAX]?.let { d.put("hrMax", it) }
            } catch (e: Exception) { d.put("error", e.message ?: "read failed") }
            days.put(d)
        }
        out.put("days", days)
        val sleep = JSONArray()
        try {
            val r = c.readRecords(ReadRecordsRequest(SleepSessionRecord::class, range(sleepFrom, sleepTo)))
            for (x in r.records) {
                val o = JSONObject().put("s", x.startTime.toEpochMilli() / 1000.0).put("e", x.endTime.toEpochMilli() / 1000.0)
                    .put("src", x.metadata.dataOrigin.packageName)
                var awake = 0L
                for (st in x.stages) if (st.stage == SleepSessionRecord.STAGE_TYPE_AWAKE || st.stage == SleepSessionRecord.STAGE_TYPE_OUT_OF_BED)
                    awake += st.endTime.toEpochMilli() - st.startTime.toEpochMilli()
                o.put("awake", awake / 1000)
                sleep.put(o)
            }
        } catch (e: Exception) { out.put("sleepError", e.message ?: "read failed") }
        out.put("sleep", sleep)
        val hr = JSONArray()
        try {
            var token: String? = null
            var pages = 0
            do {
                val r = c.readRecords(ReadRecordsRequest(HeartRateRecord::class, range(hrFrom, hrTo), pageSize = 1000, pageToken = token))
                for (x in r.records) for (p in x.samples) hr.put(JSONArray().put(p.time.toEpochMilli() / 1000).put(p.beatsPerMinute))
                token = r.pageToken
                pages++
            } while (token != null && pages < 10)
        } catch (e: Exception) { out.put("hrError", e.message ?: "read failed") }
        out.put("hr", hr)
        out.toString()
    }
}
