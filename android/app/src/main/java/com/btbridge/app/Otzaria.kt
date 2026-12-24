package com.btbridge.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.btbridge.app.core.Log
import com.btbridge.app.core.OneFile
import java.io.File

/**
 * Plugins of Otzaria that are on the computer. Otzaria installs a plugin from a link with its address, so the file is brought here
 * and given to it at an address inside the phone. Otzaria itself asks the user before it installs.
 */
object Otzaria {
    const val PLUGIN = ".otzplugin"

    fun isPlugin(name: String) = name.endsWith(PLUGIN, ignoreCase = true)

    private fun link(url: String) = Intent(Intent.ACTION_VIEW, Uri.parse("otzaria://plugin/install?url=" + Uri.encode(url)))

    /** It is installed on this phone, in a version that takes such links. */
    fun isHere(ctx: Context): Boolean = link("http://127.0.0.1/").resolveActivity(ctx.packageManager) != null

    /** Returns false when Otzaria didn't open. */
    fun install(ctx: Context, plugin: File): Boolean = try {
        val at = OneFile(plugin).start()
        try {
            ctx.startActivity(link(at.url).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (e: Exception) {
            at.close()
            throw e
        }
    } catch (e: Exception) {
        Log.w("otzaria: ${e.message}")
        false
    }
}
