package com.dovgro.dovscratchpad.data

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import androidx.core.os.CancellationSignal
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import kotlin.coroutines.resume

/** One-shot "where am I", without Google Play services. */
object Locator {
    fun hasPermission(ctx: Context) =
        granted(ctx, Manifest.permission.ACCESS_FINE_LOCATION) || granted(ctx, Manifest.permission.ACCESS_COARSE_LOCATION)

    private fun granted(ctx: Context, p: String) = ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED

    /** Null when location is off, unavailable or timed out. Needs a location permission (fine or approximate). */
    @SuppressLint("MissingPermission")
    suspend fun current(ctx: Context): Location? {
        val lm = ctx.getSystemService(LocationManager::class.java) ?: return null
        val fine = granted(ctx, Manifest.permission.ACCESS_FINE_LOCATION)
        // With approximate permission only, asking the GPS provider throws, so choose from what we were granted.
        val wanted = buildList {
            if (Build.VERSION.SDK_INT >= 31) add(LocationManager.FUSED_PROVIDER)
            if (fine) add(LocationManager.GPS_PROVIDER)
            add(LocationManager.NETWORK_PROVIDER)
        }
        val providers = wanted.filter { runCatching { lm.isProviderEnabled(it) }.getOrDefault(false) }
        if (providers.isEmpty()) return null
        withTimeoutOrNull(25_000) {
            for (p in providers) {
                val loc = withTimeoutOrNull(12_000) { fix(ctx, lm, p) }
                if (loc != null) return@withTimeoutOrNull loc
            }
            null
        }?.let { return it }
        // No fresh fix in time: a recent known position is better than nothing.
        return providers.mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }.maxByOrNull { it.time }
    }

    @SuppressLint("MissingPermission")
    private suspend fun fix(ctx: Context, lm: LocationManager, provider: String): Location? =
        suspendCancellableCoroutine { cont ->
            val signal = CancellationSignal()
            cont.invokeOnCancellation { signal.cancel() }
            LocationManagerCompat.getCurrentLocation(lm, provider, signal, ContextCompat.getMainExecutor(ctx)) { loc ->
                if (cont.isActive) cont.resume(loc)
            }
        }

    /** The message text for a position: coordinates, then a link that opens in a maps app or any browser. */
    fun message(loc: Location): String {
        val lat = "%.6f".format(Locale.US, loc.latitude)
        val lon = "%.6f".format(Locale.US, loc.longitude)
        val acc = if (loc.hasAccuracy()) " (±${loc.accuracy.toInt()} m)" else ""
        return "📍 $lat, $lon$acc\nhttps://maps.google.com/?q=$lat,$lon"
    }
}
