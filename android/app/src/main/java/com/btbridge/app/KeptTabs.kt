package com.btbridge.app

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.mutableStateMapOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * The browser of each computer ([Browsers], by the computer's fingerprint), also while its screen isn't open: whoever comes back finds the
 * same tabs. They stay for as long as the computer is connected, and a quarter of an hour after it went away, as on the computer itself
 * (PROTOCOL.md section 7, "keep"). All of it on the main thread.
 */
object KeptTabs {
    private const val AWAY_MS = 15 * 60_000L

    private val main = Handler(Looper.getMainLooper())
    private val all = mutableStateMapOf<String, Browsers>()
    /** Since when each computer is away. */
    private val away = HashMap<String, Long>()

    fun start() {
        CoroutineScope(SupervisorJob() + Dispatchers.Main).launch { App.bridge.sessions.collect { check() } }
    }

    /** How many tabs are open with this computer. */
    fun count(fp: String): Int = all[fp]?.tabs?.size ?: 0

    fun find(fp: String): Browsers? = all[fp]?.takeIf { it.tabs.isNotEmpty() }

    fun put(fp: String, b: Browsers) {
        val old = all[fp]
        if (old === b) return
        all[fp] = b
        old?.end()
        check()
    }

    /** Closes the phone's part of them. [only]: if it is still this one. From any thread. */
    fun drop(fp: String, only: Browsers? = null) {
        if (Looper.myLooper() != Looper.getMainLooper()) { main.post { drop(fp, only) }; return }
        val b = all[fp] ?: return
        if (only != null && b !== only) return
        all.remove(fp)
        away.remove(fp)
        b.end()
    }

    /** All the pages that this phone draws go through one computer at a time ([FastWeb.use]): those of the others close. */
    fun onlyPhoneOf(fp: String) {
        for ((other, b) in all.toMap()) if (other != fp && b.phoneOpen && !b.endPhone()) drop(other, b)
    }

    /** The phone is short of memory: pages that nobody sees close, and open again when they are looked at. */
    fun sleep() { for (b in all.values.toList()) b.fast?.sleep() }

    private val later = Runnable { check() }

    private fun check() {
        val now = SystemClock.elapsedRealtime()
        for ((fp, b) in all.toMap()) {
            if (App.bridge.sessionFor(fp) != null) {
                // The phone may have slept all that time, and only now sees that it passed.
                val since = away.remove(fp) ?: continue
                if (now - since >= AWAY_MS && !b.onScreen) drop(fp, b)
            } else if (now - away.getOrPut(fp) { now } >= AWAY_MS) {
                if (b.onScreen) b.computerLost() else drop(fp, b)
            }
        }
        away.keys.retainAll(all.keys.toSet())
        main.removeCallbacks(later)
        if (away.isNotEmpty()) main.postDelayed(later, 60_000)
    }
}
