package com.inspiredandroid.kai.tools

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import com.inspiredandroid.kai.network.tools.Tool
import com.inspiredandroid.kai.network.tools.ToolInfo
import com.inspiredandroid.kai.network.tools.ToolSchema
import kai.composeapp.generated.resources.Res
import kai.composeapp.generated.resources.tool_get_gps_location_description
import kai.composeapp.generated.resources.tool_get_gps_location_name
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.java.KoinJavaComponent.inject
import java.time.Instant
import kotlin.coroutines.resume
import kotlin.time.Duration.Companion.seconds

/**
 * Returns the phone's current location. Prefers the newest last-known fix from an enabled
 * provider; when that is missing or older than [MAX_STALE_MS] it requests a fresh fix (GPS and
 * network providers) for up to [FRESH_FIX_TIMEOUT].
 */
object GetGpsLocationTool {

    const val ID = "get_gps_location"

    /** A last-known fix older than this triggers a fresh-fix request. */
    private const val MAX_STALE_MS = 60_000L

    val toolInfo = ToolInfo(
        id = ID,
        name = "Get GPS Location",
        description = "Get the phone's current GPS location (latitude, longitude, accuracy)",
        nameRes = Res.string.tool_get_gps_location_name,
        descriptionRes = Res.string.tool_get_gps_location_description,
    )

    fun create(permissionController: PermissionController): Tool = object : Tool {
        override val schema = ToolSchema(
            name = ID,
            description = "Get the user's current location from the phone's GPS. Returns latitude, longitude, accuracy in meters, and the fix time. Asks the user for location permission on first use.",
            parameters = emptyMap(),
        )

        override val timeout = 30.seconds

        @SuppressLint("MissingPermission") // requestPermission() gates this call.
        override suspend fun execute(args: Map<String, Any>): Any {
            if (!permissionController.requestPermission()) {
                return mapOf("success" to false, "error" to "Location permission not granted")
            }
            val context: Context by inject(Context::class.java)
            val manager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
            val lastKnown = manager.getProviders(true)
                .mapNotNull { runCatching { manager.getLastKnownLocation(it) }.getOrNull() }
                .maxByOrNull { it.time }
            if (lastKnown != null && System.currentTimeMillis() - lastKnown.time <= MAX_STALE_MS) {
                return toResult(lastKnown, fresh = false)
            }
            val fix = requestFreshFix(manager)
            return when {
                fix != null -> toResult(fix, fresh = true)
                lastKnown != null -> toResult(lastKnown, fresh = false, stale = true)
                else -> mapOf(
                    "success" to false,
                    "error" to "No location available — GPS may be switched off, or no fix was obtained in time",
                )
            }
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun requestFreshFix(manager: LocationManager): Location? =
        withTimeoutOrNull(FRESH_FIX_TIMEOUT) {
            suspendCancellableCoroutine { cont ->
                val listener = LocationListener { location ->
                    if (cont.isActive) cont.resume(location)
                }
                // The 4-arg overload builds a Handler on the *calling* thread, which has no
                // Looper here (tools run on coroutine workers) — pin the callbacks to the main looper.
                val providers = manager.getProviders(true)
                providers.forEach { manager.requestLocationUpdates(it, 0L, 0f, listener, Looper.getMainLooper()) }
                cont.invokeOnCancellation {
                    providers.forEach { runCatching { manager.removeUpdates(listener) } }
                }
            }
        }

    private fun toResult(location: Location, fresh: Boolean, stale: Boolean = false): Map<String, Any> =
        mapOf(
            "success" to true,
            "latitude" to location.latitude,
            "longitude" to location.longitude,
            "accuracy_meters" to location.accuracy,
            "fix_time" to Instant.ofEpochMilli(location.time).toString(),
            "fresh_fix" to fresh,
        ).let { if (stale) it + ("stale" to true) else it }

    private val FRESH_FIX_TIMEOUT = 15.seconds
}
