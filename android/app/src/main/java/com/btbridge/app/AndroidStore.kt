package com.btbridge.app

import android.content.Context
import android.os.Build
import android.os.Environment
import com.btbridge.app.core.BrowserWay
import com.btbridge.app.core.SiteRules
import com.btbridge.app.core.SiteWay
import com.btbridge.app.core.SiteWays
import com.btbridge.app.core.WebAddress
import com.btbridge.app.core.Crypto
import com.btbridge.app.core.Identity
import com.btbridge.app.core.Store
import com.btbridge.app.core.TrustedDevice
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyFactory
import java.security.KeyPair
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec

/** A folder or file on another device that the user saved for quick access. */
data class SavedPlace(val name: String, val path: String, val isDir: Boolean)

/** Settings, password key and trusted devices, in the app's private storage. */
class AndroidStore(val ctx: Context) : Store {
    private val prefs = ctx.getSharedPreferences("btbridge", Context.MODE_PRIVATE)

    /** Bumped on every change, so the UI can refresh. */
    val version = MutableStateFlow(0)

    override val deviceName: String
        get() = prefs.getString("name", null) ?: "הטלפון שלי"

    fun setDeviceName(v: String) { prefs.edit().putString("name", v).apply(); version.value++ }

    /**
     * Access to all the phone's files: "all files access" on Android 11+, the storage permission on 6.0-10,
     * and always before 6.0 (permissions are given at install there).
     */
    val allFiles: Boolean
        get() = when {
            Build.VERSION.SDK_INT >= 30 -> Environment.isExternalStorageManager()
            Build.VERSION.SDK_INT >= 23 -> androidx.core.content.ContextCompat.checkSelfPermission(ctx,
                android.Manifest.permission.WRITE_EXTERNAL_STORAGE) == android.content.pm.PackageManager.PERMISSION_GRANTED
            else -> true
        }

    /** Download/גשר בלוטוס. Without "all files access" Android blocks it, so the app's own folder is used instead. */
    val downloadDir: File
        get() = if (allFiles)
            File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "גשר בלוטוס")
        else File(ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "גשר בלוטוס")

    /** Where "download" saves, in words for the user. */
    val downloadLabel: String
        get() = if (allFiles) "הורדות ← גשר בלוטוס"
        else "התיקייה הפנימית של האפליקציה"

    /** Files opened only for viewing are deleted after this many hours. */
    var viewCleanupHours: Int
        get() = prefs.getInt("viewCleanupHours", 1)
        set(v) { prefs.edit().putInt("viewCleanupHours", v).apply(); version.value++ }

    /** A new temporary folder for a file opened only for viewing (deleted automatically later). */
    fun newViewDir(): File = File(File(ctx.cacheDir, "צפייה"), System.currentTimeMillis().toString()).apply { mkdirs() }

    /** Lets known devices view and control this phone's screen. */
    var allowControl: Boolean
        get() = prefs.getBoolean("allowControl", true)
        set(v) { prefs.edit().putBoolean("allowControl", v).apply(); version.value++ }

    /** Text copied here can be pasted on the computer, and the other way. */
    var shareClipboard: Boolean
        get() = prefs.getBoolean("shareClipboard", true)
        set(v) { prefs.edit().putBoolean("shareClipboard", v).apply(); version.value++ }

    /** Notifications that appear on the phone also show up on the computer (needs "notification access"). */
    var forwardNotifications: Boolean
        get() = prefs.getBoolean("forwardNotifications", true)
        set(v) { prefs.edit().putBoolean("forwardNotifications", v).apply(); version.value++ }

    /** Optional permissions the user chose not to be reminded about on the home screen. */
    var dismissedPermissions: Set<String>
        get() = prefs.getStringSet("dismissedPermissions", emptySet()) ?: emptySet()
        set(v) { prefs.edit().putStringSet("dismissedPermissions", v).apply(); version.value++ }

    /** The saved key could not be read and a new one was made: known devices will ask for the password again. */
    @Volatile var identityWasReset = false

    /** "auto": open a temporary hotspot for the computer when there is no shared network. "off": never. */
    var directMode: String
        get() = prefs.getString("directMode", "auto") ?: "auto"
        set(v) { prefs.edit().putString("directMode", v).apply(); version.value++ }

    /** "Wi-Fi only": Bluetooth is not used at all, neither for listening nor for connecting (PROTOCOL.md section 9). */
    var wifiOnly: Boolean
        get() = prefs.getBoolean("wifiOnly", false)
        set(v) { prefs.edit().putBoolean("wifiOnly", v).apply(); version.value++ }

    /** Sort chosen for a folder of a device ("name|asc", "date|desc"...), or null for the usual order. */
    fun sortFor(fp: String, path: String): Pair<String, Boolean>? =
        prefs.getString("sort:$fp|$path", null)?.split('|')?.takeIf { it.size == 2 }?.let { it[0] to (it[1] == "desc") }

    fun setSort(fp: String, path: String, by: String, desc: Boolean) {
        prefs.edit().putString("sort:$fp|$path", "$by|${if (desc) "desc" else "asc"}").apply()
        version.value++
    }

    /** "Folders first" chosen for a folder of a device, or null for the usual choice ([FileOrder.defaultFoldersFirst]). */
    fun foldersFirstFor(fp: String, path: String): Boolean? =
        if (prefs.contains("sortff:$fp|$path")) prefs.getBoolean("sortff:$fp|$path", true) else null

    fun setFoldersFirst(fp: String, path: String, on: Boolean) {
        prefs.edit().putBoolean("sortff:$fp|$path", on).apply()
        version.value++
    }

    /** "Mouse mode" on the computer screen: a one-finger drag moves the mouse instead of scrolling. */
    var remoteMouseMode: Boolean
        get() = prefs.getBoolean("remoteMouseMode", false)
        set(v) { prefs.edit().putBoolean("remoteMouseMode", v).apply() }

    /** How the browser opens, and its new tabs. */
    var browserWay: BrowserWay
        get() = BrowserWay.of(prefs.getString("browserWay", null))
        set(v) { prefs.edit().putString("browserWay", v.id).apply(); version.value++ }

    /** A file that the browser on the computer downloaded: comes to the phone by itself ("auto"), after a question ("ask"), or stays there ("never"). */
    var browserFiles: String
        get() = prefs.getString("browserFiles", "auto") ?: "auto"
        set(v) { prefs.edit().putString("browserFiles", v).apply(); version.value++ }

    /** The numbers of such files that were already dealt with, so that none comes twice. Null: never asked a computer yet. */
    @Volatile var downloadsSeen: Set<String>? = prefs.getString("downloadsSeen", null)?.split(' ')?.filter { it.isNotEmpty() }?.toSet()
        private set

    @Synchronized fun sawDownloads(ids: List<String>) {
        // The newest at the end.
        val all = LinkedHashSet(downloadsSeen ?: emptySet()).apply { removeAll(ids.toSet()); addAll(ids) }.toList().takeLast(300)
        downloadsSeen = LinkedHashSet(all)
        prefs.edit().putString("downloadsSeen", all.joinToString(" ")).apply()
    }

    /** The pages of the fast way are kept in the phone's own history. */
    var keepHistory: Boolean
        get() = prefs.getBoolean("keepHistory", true)
        set(v) { prefs.edit().putBoolean("keepHistory", v).apply(); version.value++ }

    /** The sites with a way of their own. Until 0.14 there were two lists; they stay as they were, and aren't read again. */
    val sites = SiteWays(prefs.getString("sites", null) ?: SiteWays.ofOld(
        prefs.getStringSet("computerSites", null) ?: emptySet(),
        prefs.all.filterKeys { it.startsWith("siteWay:") }.map { (k, v) -> k.removePrefix("siteWay:") to BrowserWay.of(v as? String) }.toMap(),
    )) { prefs.edit().putString("sites", it).apply(); version.value++ }

    /** The ways that others chose, for sites that this user chose nothing for. */
    @Volatile var sharedSites: Map<String, BrowserWay> = SiteWays.shared(prefs.getString("sharedSites", null))
        private set
    val sharedSitesTag: String get() = prefs.getString("sharedSitesTag", "") ?: ""

    fun setSharedSites(tag: String, list: String) {
        prefs.edit().putString("sharedSites", list).putString("sharedSitesTag", tag).apply()
        sharedSites = SiteWays.shared(list)
        version.value++
    }

    /** Whether a choice for a site is also offered for that list: "ask", "auto" or "never". */
    var offerSites: String
        get() = prefs.getString("offerSites", "ask") ?: "ask"
        set(v) { prefs.edit().putString("offerSites", v).apply(); version.value++ }

    /** The last computer could send such offers. One that was built without the key for it can't. */
    var offersWork: Boolean
        get() = prefs.getBoolean("offersWork", false)
        set(v) { if (v != offersWork) { prefs.edit().putBoolean("offersWork", v).apply(); version.value++ } }

    /** How the page of an address opens. */
    val siteRules = SiteRules(sites, { sharedSites }) { browserWay }

    /** A choice was changed here, and the computers' copies of the list need it ([Bridge]). */
    @Volatile var onSite: ((String) -> Unit)? = null
    private fun setSite(site: String, change: (SiteWay) -> SiteWay) { if (sites.set(site, change = change)) onSite?.invoke(site) }

    /** What was chosen on this site for a page that a live copy can't show (a film). Null: ask. Keyed by [com.btbridge.app.core.WebAddress.siteOf]. */
    fun filmWay(site: String): BrowserWay? = sites.of(site)?.film
    fun setFilmWay(site: String, way: BrowserWay?) = setSite(site) { it.copy(film = way) }

    /** As a rule. "Automatic" is kept only where the shared list would say something else. */
    fun setSiteWay(site: String, way: BrowserWay) = (way != BrowserWay.AUTO || site in sharedSites).let { kept ->
        setSite(site) { it.copy(way = way.takeIf { kept }, own = kept) }
    }
    fun removeSite(site: String) = setSite(site) { SiteWay() }

    /**
     * The user went from one browser to the other with a page. To the computer's, because of its sign-ins: from now on the site opens
     * there. Back from it: not any more. What was chosen for the site as a rule stays, unless the user was told otherwise ([told]).
     */
    fun siteMoved(site: String, toComputer: Boolean, told: Boolean = false) {
        if (toComputer && WebAddress.isShared(site)) return
        setSite(site) { w ->
            when {
                w.own && w.way != null && !(told && !siteRules.there("https://$site/")) -> w
                toComputer -> w.copy(way = BrowserWay.LIVE, own = false)
                else -> w.copy(way = null, own = false)
            }
        }
    }

    /** The phone doesn't know who signs the computer's internet (a filter), so the fast way isn't offered by itself. */
    var fastBroken: Boolean
        get() = prefs.getBoolean("fastBroken", false)
        set(v) { prefs.edit().putBoolean("fastBroken", v).apply() }

    /** It was explained once what is different there. */
    var fastExplained: Boolean
        get() = prefs.getBoolean("fastExplained", false)
        set(v) { prefs.edit().putBoolean("fastExplained", v).apply() }

    /** Sites that are asked for as a phone in the fast way ([com.btbridge.app.core.WebAddress.siteOf]). The computer keeps its own list. */
    fun isMobileSite(site: String) = site in (prefs.getStringSet("mobileSites", null) ?: emptySet())
    fun setMobileSite(site: String, on: Boolean) {
        val now = prefs.getStringSet("mobileSites", null) ?: emptySet()
        prefs.edit().putStringSet("mobileSites", if (on) now + site else now - site).apply()
    }

    /** Android 13+: the notifications permission was asked once on the home screen (the permissions page can ask again). */
    var notificationsAsked: Boolean
        get() = prefs.getBoolean("notificationsAsked", false)
        set(v) { prefs.edit().putBoolean("notificationsAsked", v).apply() }

    /**
     * "Remove device": its nickname, saved places and sort choices. [fp] is its fingerprint (empty for a paired device
     * that never connected), [key] its Bluetooth address key (nicknames of such devices are kept by address).
     */
    fun removeDeviceData(fp: String, key: String) {
        val e = prefs.edit()
        if (key.isNotEmpty()) e.remove("nick:$key")
        if (fp.isNotEmpty()) {
            e.remove("nick:$fp").remove("saved:$fp")
            for (k in prefs.all.keys) if (k.startsWith("sort:$fp|") || k.startsWith("sortff:$fp|")) e.remove(k)
        }
        e.apply()
        version.value++
    }

    /** Saved places ("שמורים") on a device, by its fingerprint, in the order they were added. */
    @Synchronized
    fun savedFor(fp: String): List<SavedPlace> {
        val arr = JSONArray(prefs.getString("saved:$fp", "[]"))
        return (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            SavedPlace(o.getString("name"), o.getString("path"), o.optBoolean("dir", true))
        }
    }

    fun isSaved(fp: String, path: String) = savedFor(fp).any { it.path == path }

    @Synchronized
    fun addSaved(fp: String, p: SavedPlace) {
        val list = savedFor(fp)
        if (list.any { it.path == p.path }) return
        writeSaved(fp, list + p)
    }

    @Synchronized
    fun removeSaved(fp: String, path: String) = writeSaved(fp, savedFor(fp).filterNot { it.path == path })

    private fun writeSaved(fp: String, list: List<SavedPlace>) {
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("name", it.name).put("path", it.path).put("dir", it.isDir)) }
        prefs.edit().putString("saved:$fp", arr.toString()).apply()
        version.value++
    }

    /** Local nickname for a device, by fingerprint (or Bluetooth address for devices never connected). */
    fun nameFor(key: String, fallback: String): String = prefs.getString("nick:$key", null)?.takeIf { it.isNotBlank() } ?: fallback

    fun setNickname(key: String, name: String?) {
        if (name.isNullOrBlank()) prefs.edit().remove("nick:$key").apply()
        else prefs.edit().putString("nick:$key", name.trim()).apply()
        version.value++
    }

    override val pwSalt: String get() = prefs.getString("pwSalt", "") ?: ""
    override val pwIter: Int get() = prefs.getInt("pwIter", 50_000)
    override val hasPassword: Boolean get() = prefs.contains("pwKey")
    override fun passwordKey(): ByteArray = Crypto.unb64(prefs.getString("pwKey", "")!!)

    fun setPassword(password: String) {
        val salt = Crypto.random(16)
        val key = Crypto.pbkdf2(password, salt, 50_000)
        prefs.edit().putString("pwSalt", Crypto.b64(salt)).putInt("pwIter", 50_000).putString("pwKey", Crypto.b64(key)).apply()
        version.value++
    }

    // ------------------------------------------------------------------ apps that work through the bridge

    /** The apps the user approved ([AppLinks]). */
    @Synchronized
    fun linkedApps(): List<LinkedApp> {
        val arr = JSONArray(prefs.getString("linkedApps", "[]"))
        return (0 until arr.length()).map { LinkedApp.of(arr.getJSONObject(it)) }
    }

    /** Null removes it. */
    @Synchronized
    fun setLinkedApp(pkg: String, app: LinkedApp?) {
        val arr = JSONArray()
        (linkedApps().filterNot { it.pkg == pkg } + listOfNotNull(app)).forEach { arr.put(it.json()) }
        prefs.edit().putString("linkedApps", arr.toString()).apply()
        version.value++
    }

    /** The computer (its fingerprint) those apps work with, when several are connected. Empty: the first one. */
    var appComputer: String
        get() = prefs.getString("appComputer", "") ?: ""
        set(v) { prefs.edit().putString("appComputer", v).apply(); version.value++ }

    /** The computer is one of the places in Android's file picker, for every app ([ComputerFiles]). */
    var computerInPicker: Boolean
        get() = prefs.getBoolean("computerInPicker", false)
        set(v) { prefs.edit().putBoolean("computerInPicker", v).apply(); version.value++ }

    /** The files that apps made on the computer through that picker, the last 200: only these may be written again from there. */
    @Synchronized
    fun madeInPicker(): List<String> = JSONArray(prefs.getString("madeInPicker", "[]")).let { a -> (0 until a.length()).map { a.getString(it) } }

    @Synchronized
    fun addMadeInPicker(id: String) = prefs.edit().putString("madeInPicker", JSONArray((madeInPicker() - id + id).takeLast(200)).toString()).apply()

    // ------------------------------------------------------------------ trust

    @Synchronized
    fun trusted(): List<TrustedDevice> {
        val arr = JSONArray(prefs.getString("trusted", "[]"))
        return (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            TrustedDevice(o.getString("fp"), o.getString("pub"), o.getString("name"), o.optString("address"), o.optString("os"), o.optString("wifi"))
        }
    }

    @Synchronized
    private fun saveTrusted(list: List<TrustedDevice>) {
        val arr = JSONArray()
        list.forEach {
            arr.put(JSONObject().put("fp", it.fp).put("pub", it.pub).put("name", it.name).put("address", it.address).put("os", it.os).put("wifi", it.wifi))
        }
        prefs.edit().putString("trusted", arr.toString()).apply()
        version.value++
    }

    /** The user saw what is new up to this version, here or on a computer. Empty: not since this is kept. */
    var newsSeen: String
        get() = prefs.getString("newsSeen", "") ?: ""
        set(v) { if (com.btbridge.app.core.AppInfo.compare(v, newsSeen) > 0) prefs.edit().putString("newsSeen", v).apply() }

    /** The last message about a newer version that was shown, as the computer named it. */
    var newsTold: String
        get() = prefs.getString("newsTold", "") ?: ""
        set(v) { prefs.edit().putString("newsTold", v).apply() }

    /** The fingerprint of the device that was connected last, to go back to it after an update of the app. */
    var lastDevice: String
        get() = prefs.getString("lastDevice", "") ?: ""
        set(v) { if (v != lastDevice) prefs.edit().putString("lastDevice", v).apply() }

    override fun findByFp(fp: String) = trusted().firstOrNull { it.fp == fp }
    override fun findByAddress(address: String) =
        if (address.isEmpty()) null else trusted().firstOrNull { it.address == address }

    @Synchronized
    override fun trust(fp: String, pub: ByteArray, name: String, address: String, os: String) {
        // Over Wi-Fi the Bluetooth address isn't known: keep the one we have.
        val old = findByFp(fp)
        val at = address.ifEmpty { old?.address ?: "" }
        val list = trusted().filterNot { it.fp == fp || (at.isNotEmpty() && it.address == at) }
        saveTrusted(list + TrustedDevice(fp, Crypto.b64(pub), name, at, os, old?.wifi ?: ""))
    }

    /** Remembers where a known device was reached over Wi-Fi. */
    @Synchronized
    fun setWifi(fp: String, at: String) {
        val list = trusted()
        if (list.none { it.fp == fp && it.wifi != at }) return
        saveTrusted(list.map { if (it.fp == fp) it.copy(wifi = at) else it })
    }

    @Synchronized
    override fun touch(fp: String, name: String, address: String) {
        val list = trusted()
        val t = list.firstOrNull { it.fp == fp } ?: return
        if (t.name == name && (address.isEmpty() || t.address == address)) return
        saveTrusted(list.map { if (it.fp == fp) it.copy(name = name, address = address.ifEmpty { it.address }) else it })
    }

    @Synchronized
    fun forget(fp: String) {
        saveTrusted(trusted().filterNot { it.fp == fp })
        KeptTabs.drop(fp)
        // What the pages of its browser looked like goes with it. It may be a lot of files.
        val kept = liveFolder(fp)
        Thread { kept.deleteRecursively() }.start()
    }

    /** Files of the pages seen in the separate browser of this computer (PROTOCOL.md section 7, "live"). */
    fun liveFiles(fp: String) = com.btbridge.app.core.LiveFiles(liveFolder(fp))
    private fun liveFolder(fp: String) = File(File(ctx.cacheDir, "העתק חי"), fp)

    // ------------------------------------------------------------------ identity

    fun identity(): Identity {
        val f = File(ctx.filesDir, "identity.key")
        if (f.exists()) {
            try {
                val o = JSONObject(f.readText())
                val kf = KeyFactory.getInstance("EC")
                val pub = kf.generatePublic(X509EncodedKeySpec(Crypto.unb64(o.getString("pub"))))
                val priv = kf.generatePrivate(PKCS8EncodedKeySpec(Crypto.unb64(o.getString("priv"))))
                return Identity(KeyPair(pub, priv))
            } catch (e: Exception) {
                // Keep the unreadable file and tell the user once.
                com.btbridge.app.core.Log.w("identity load failed, creating new: ${e.message}")
                runCatching { f.copyTo(File(ctx.filesDir, "identity.key.bad-${System.currentTimeMillis()}"), overwrite = true) }
                identityWasReset = true
            }
        }
        val kp = Crypto.newKeyPair()
        f.writeText(JSONObject().put("pub", Crypto.b64(kp.public.encoded)).put("priv", Crypto.b64(kp.private.encoded)).toString())
        return Identity(kp)
    }
}
