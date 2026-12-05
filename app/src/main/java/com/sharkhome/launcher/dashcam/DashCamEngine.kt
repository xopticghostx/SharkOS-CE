package com.sharkhome.launcher.dashcam

import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import java.nio.ByteBuffer
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.SystemClock
import android.util.Log
import com.sharkhome.launcher.car.VehicleRepository
import com.sharkhome.launcher.system.LocalAdb
import com.sharkhome.launcher.system.LocalAdb.Companion.q
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import kotlinx.coroutines.sync.withLock
import java.text.SimpleDateFormat
import java.util.Locale

/** The four outside cameras. Input ids come from the car's camera service (verified 16 Nov 2026). */
enum class Cam(val inputId: Int, val folder: String, val label: String) {
    FRONT(8, "front", "Front"),
    REAR(5, "rear", "Rear"),
    DRIVER(9, "driver", "Driver side"),
    PASSENGER(4, "passenger", "Passenger side");

    companion object {
        fun fromFolder(f: String) = entries.firstOrNull { it.folder == f }
    }
}

enum class StartMode(val label: String) { MANUAL("Manual"), ASK("Ask me"), AUTO("Automatic") }

enum class Quality(val label: String, val fps: Int, val kbps: Int, val note: String) {
    STANDARD("Standard", 15, 3000, "15 fps · about 22 MB a minute per camera"),
    HIGH("High", 20, 5000, "20 fps · about 37 MB a minute per camera"),
}

data class DashCamSettings(
    val startMode: StartMode = StartMode.MANUAL,
    val cams: Set<Cam> = setOf(Cam.FRONT, Cam.REAR),
    val storageGb: Int = 25,
    val quality: Quality = Quality.STANDARD,
    /** "Save moment" keeps this many minutes before the tap. */
    val saveMinutes: Int = 3,
    /** Folder where loop/, saved/, live/ and status.json are stored. */
    val storagePath: String = DashCamEngine.DEFAULT_STORAGE_PATH,
    /** Photos are straightened (not fisheye). Recordings always keep the full fisheye picture. */
    val flatPhotos: Boolean = true,
    /** The Live view is straightened. */
    val flatLive: Boolean = false,
    /** Photos carry the car's GPS position in their EXIF data (off by default: sharing a photo shares where it was taken). */
    val photoGps: Boolean = false,
    /** A small SharkOS-CE icon in BYD's top bar (red dot while recording); tap to open the app. */
    val topBarIcon: Boolean = true,
)

data class StorageOption(
    val label: String,
    val path: String,
    val detail: String,
    val removable: Boolean = false,
)

data class Clip(val cam: Cam, val file: File, val startMs: Long, val durationMs: Long) {
    val endMs get() = startMs + durationMs
}

/** One drive (a recording session) or a saved moment ("last 3 minutes"). */
data class Trip(
    val id: String,
    val dir: File,
    val startMs: Long,
    val endMs: Long,
    val clips: List<Clip>,
    val kept: Boolean,
    val moment: Boolean,
    val active: Boolean,
    val distanceKm: Double?,
) {
    val sizeBytes get() = clips.sumOf { it.file.length() }
    val cams get() = clips.map { it.cam }.distinct().sortedBy { it.ordinal }
    val durationMs get() = (endMs - startMs).coerceAtLeast(0)
    fun clipsFor(cam: Cam) = clips.filter { it.cam == cam }.sortedBy { it.startMs }
}

/** One saved photo (JPEG), named `yyyyMMdd_HHmmss_<camera>.jpg`. */
data class Photo(val file: File, val cam: Cam?, val takenMs: Long)

data class RecStatus(
    val running: Boolean = false,
    val trip: String? = null,
    val frames: Map<String, Long> = emptyMap(),
    val bytes: Long = 0,
    val error: String = "",
    val startedMs: Long = 0,
    val helperVer: Int = 0,
    val pid: Int = 0,
    val stale: Boolean = false,
)

data class StorageInfo(val loopBytes: Long, val limitBytes: Long, val freeBytes: Long)

/**
 * Dash cam recorder control. The recording itself runs in a small native helper started as the adb shell user (the
 * only account allowed to open the car's cameras); this class installs/starts/stops it, watches its status file,
 * cleans up hung helpers, and manages the clips it writes under /sdcard/SharkDashCam.
 */
class DashCamEngine(
    private val ctx: Context,
    private val scope: CoroutineScope,
    private val adb: LocalAdb,
    private val vehicle: VehicleRepository,
    /** The latest GPS fix, for the optional location in photos. */
    private val gpsFix: () -> android.location.Location? = { null },
) {
    private val sp = ctx.getSharedPreferences("dashcam", Context.MODE_PRIVATE)
    private val helperDir = "/data/user_de/0/com.android.shell/sharkcam"
    private val fmt = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)

    private val _settings = MutableStateFlow(loadSettings())
    val settings: StateFlow<DashCamSettings> = _settings

    /**
     * Folder the running recorder writes to. Kept separate from the chosen save folder so changing the folder while
     * recording doesn't make the app lose the recorder's status.json (it would then miss Park/power-off auto-stop).
     * Cleared once nothing is recording, so the new folder takes over from the next start.
     */
    private var activeRoot: String?
        get() = sp.getString("activeRoot", null)
        set(v) { sp.edit().putString("activeRoot", v).apply() }

    /** Folder the recorder writes to now (shell path): the active recording's folder, else the chosen one. */
    val shellRoot: String
        get() = activeRoot ?: normalizeStoragePath(_settings.value.storagePath)

    val root: File
        get() = appFile(shellRoot)

    /** Shell path (`/sdcard/...`) to a File the app can open. */
    private fun appFile(p: String): File =
        if (p == "/sdcard" || p.startsWith("/sdcard/")) {
            val rel = p.removePrefix("/sdcard").trimStart('/')
            if (rel.isEmpty()) Environment.getExternalStorageDirectory()
            else File(Environment.getExternalStorageDirectory(), rel)
        } else {
            File(p)
        }
    private val _status = MutableStateFlow(RecStatus())
    val status: StateFlow<RecStatus> = _status
    private val _busy = MutableStateFlow<String?>(null)
    /** Short message while starting/stopping, or null. */
    val busy: StateFlow<String?> = _busy
    private val _lastResult = MutableStateFlow<String?>(null)
    val lastResult: StateFlow<String?> = _lastResult

    private var startedAtMs = 0L
    private var parkedSinceMs = 0L
    private var nextAutoTryMs = 0L
    private var autoStarted: Boolean
        get() = sp.getBoolean("autoStarted", false)
        set(v) { sp.edit().putBoolean("autoStarted", v).apply() }
    /** Set when the driver presses Stop while in D/R: Automatic mode then waits for the next shift through Park. */
    private var autoSuppressed: Boolean
        get() = sp.getBoolean("autoSuppressed", false)
        set(v) { sp.edit().putBoolean("autoSuppressed", v).apply() }
    /** pid of a recorder we already cleaned up, so a status.json we couldn't rewrite isn't "stale" forever. */
    private var cleanedPid: Int
        get() = sp.getInt("cleanedPid", 0)
        set(v) { sp.edit().putInt("cleanedPid", v).apply() }
    /** Car power level (BYDAutoBodyworkDevice.getPowerLevel) seen when recording started; a drop below it = car off. */
    private var powerLevelAtStart = -1

    // Stale-recorder detection. Timed with uptimeMillis (doesn't run while the unit sleeps), so a recorder that simply
    // hasn't written since the car woke up is never mistaken for a hung one.
    private var staleSinceUptime = 0L
    private var staleFrames: Map<String, Long>? = null

    /** Live view: the recorder serves frames on this localhost port to clients that know the per-recording token. */
    val livePort = LIVE_PORT
    val liveToken: String get() = sp.getString("liveToken", "") ?: ""

    // ------------------------------------------------------------ live view without recording
    // While a live view is on screen and nothing is recording, a live-only helper (`sc live`) keeps the cameras
    // streaming without saving anything. It reports in preview.json (never status.json, so it is never taken for a
    // recording), stops ~5 s after the last live view goes away, and stops itself after 20 s without a viewer.
    private val liveUsers = MutableStateFlow(0)
    private val _previewing = MutableStateFlow(false)
    /** True while the live-only helper is streaming (and nothing is recording). */
    val previewing: StateFlow<Boolean> = _previewing
    /** Start / stop of the helper never overlap (two helpers would both open the cameras). */
    private val helperLock = kotlinx.coroutines.sync.Mutex()
    private var previewIdleSinceMs = 0L
    private var nextPreviewTryMs = 0L

    /** A live view came on screen. */
    fun acquireLive() { liveUsers.value = liveUsers.value + 1; nextPreviewTryMs = 0L }
    /** A live view left the screen. */
    fun releaseLive() { liveUsers.value = (liveUsers.value - 1).coerceAtLeast(0) }

    private fun previewAlive(): Boolean = runCatching {
        val o = JSONObject(File(root, "preview.json").readText())
        val age = System.currentTimeMillis() / 1000 - o.optLong("updated")
        o.optBoolean("running") && age in -30..8
    }.getOrDefault(false)

    private suspend fun previewStep() {
        val rec = _status.value.running || _status.value.stale
        val alive = !rec && previewAlive()
        _previewing.value = alive
        if (rec || _busy.value != null) return
        val now = SystemClock.uptimeMillis()
        val want = liveUsers.value > 0
        if (want) previewIdleSinceMs = 0L
        if (want && !alive && now >= nextPreviewTryMs) {
            startPreview()
        } else if (!want && alive) {
            if (previewIdleSinceMs == 0L) previewIdleSinceMs = now
            else if (now - previewIdleSinceMs > 5000L) stopPreview()
        }
    }

    private suspend fun startPreview() {
        if (!helperLock.tryLock()) return
        try {
            nextPreviewTryMs = SystemClock.uptimeMillis() + 15_000L   // a failed start is retried after a pause
            if (adb.state.value != LocalAdb.State.CONNECTED && !runCatching { adb.connect() }.getOrDefault(false)) return
            if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager() && !ensureFilesAccess()) return
            refreshStatus()
            if (_status.value.running || _busy.value != null) return
            // Something else is holding the cameras (a recorder starting up, or an old helper): leave it alone.
            if (runCatching { adb.shell("pidof sc").output.trim() }.getOrDefault("x").isNotEmpty()) return
            val token = java.util.UUID.randomUUID().toString().replace("-", "")
            sp.edit().putString("liveToken", token).apply()
            val r0 = shellRoot
            val cams = Cam.entries.joinToString(" ") { "${it.inputId}:${it.folder}" }
            val cmd = "mkdir -p $helperDir ${q(r0)} && cp ${q(helperLib)} $helperDir/sc && chmod 755 $helperDir/sc && cd $helperDir && " +
                "(SC_LIVE=$LIVE_PORT:$token nohup ./sc live ${q(r0)} $cams > $helperDir/live-log.txt 2>&1 < /dev/null &) ; echo started"
            adb.shell(cmd)
            repeat(10) {
                delay(400)
                if (previewAlive()) { _previewing.value = true; Log.e(TAG, "live view started (no recording)"); return }
            }
            Log.e(TAG, "live view didn't start: ${runCatching { adb.shell("tail -n 3 $helperDir/live-log.txt").output.trim() }.getOrDefault("")}")
        } finally {
            helperLock.unlock()
        }
    }

    private suspend fun stopPreview() {
        if (!helperLock.tryLock()) return
        try {
            refreshStatus()
            if (_status.value.running) return
            killHelperShell()
            _previewing.value = false
            previewIdleSinceMs = 0L
            Log.e(TAG, "live view stopped")
        } finally {
            helperLock.unlock()
        }
    }

    private val powerReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            // A replayed (sticky) old power-off when the app restarts mid-drive must not stop a recording.
            if (isInitialStickyBroadcast) return
            if (i.action == ACTION_BYD_POWER && !i.getBooleanExtra("power_mode", true)) onCarPowerOff("ACTION_POWER power_mode=false")
        }
    }

    init {
        // Registered here (not in StartupService) so power-off always stops recording, even with Auto start turned off.
        val f = IntentFilter(ACTION_BYD_POWER)
        runCatching {
            if (Build.VERSION.SDK_INT >= 33) ctx.registerReceiver(powerReceiver, f, Context.RECEIVER_EXPORTED)
            else ctx.registerReceiver(powerReceiver, f)
        }
        scope.launch(Dispatchers.IO) {
            while (true) {
                try { previewStep() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (t: Throwable) {
                    android.util.Log.e("SharkCar", "dashcam live view step failed: $t")
                }
                delay(1000)
            }
        }
        scope.launch(Dispatchers.IO) {
            while (true) {
                // One failing step (a missing folder, a helper that isn't answering) must not end this loop for good,
                // or recording would stop being supervised until the app restarts.
                try {
                    refreshStatus()
                    cleanupStaleHelperIfNeeded()
                    upgradeHelperIfNeeded()
                    powerStep()
                    autoStep()
                    splitStep()
                    parkGuardStep()
                    joinStep()
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    android.util.Log.e("SharkCar", "dashcam supervisor step failed: $t")
                }
                delay(2000)
            }
        }
    }

    // ------------------------------------------------------------ settings

    private fun loadSettings(): DashCamSettings {
        val cams = sp.getString("cams", null)?.split(",")?.mapNotNull { Cam.fromFolder(it) }?.toSet()
        return DashCamSettings(
            startMode = StartMode.entries.firstOrNull { it.name == sp.getString("startMode", null) } ?: StartMode.MANUAL,
            cams = if (cams.isNullOrEmpty()) setOf(Cam.FRONT, Cam.REAR) else cams,
            storageGb = sp.getInt("storageGb", 25),
            quality = Quality.entries.firstOrNull { it.name == sp.getString("quality", null) } ?: Quality.STANDARD,
            saveMinutes = sp.getInt("saveMinutes", 3),
            storagePath = normalizeStoragePath(sp.getString("storagePath", null) ?: DEFAULT_STORAGE_PATH),
            flatPhotos = sp.getBoolean("flatPhotos", true),
            flatLive = sp.getBoolean("flatLive", false),
            photoGps = sp.getBoolean("photoGps", false),
            topBarIcon = sp.getBoolean("topBarIcon", true),
        )
    }

    fun update(block: (DashCamSettings) -> DashCamSettings) {
        val raw = block(_settings.value)
        val s = raw.copy(storagePath = normalizeStoragePath(raw.storagePath))
        sp.edit()
            .putString("startMode", s.startMode.name)
            .putString("cams", s.cams.joinToString(",") { it.folder })
            .putInt("storageGb", s.storageGb)
            .putString("quality", s.quality.name)
            .putInt("saveMinutes", s.saveMinutes)
            .putString("storagePath", s.storagePath)
            .putBoolean("flatPhotos", s.flatPhotos)
            .putBoolean("flatLive", s.flatLive)
            .putBoolean("photoGps", s.photoGps)
            .putBoolean("topBarIcon", s.topBarIcon)
            .apply()
        _settings.value = s
    }

    /** Lists built-in internal folders plus any mounted external USB/SD volumes under /storage. */
    fun availableStorageLocations(): List<StorageOption> {
        val out = ArrayList<StorageOption>()
        fun freeDetail(path: String, baseLabel: String): String {
            val probe = nearestExistingDir(path)
            val free = runCatching { StatFs(probe.path).availableBytes }.getOrNull()
            return if (free != null && free > 0L) "$baseLabel · %.1f GB free".format(free / (1024.0 * 1024 * 1024)) else baseLabel
        }
        out += StorageOption("Internal · Default", DEFAULT_STORAGE_PATH, freeDetail(DEFAULT_STORAGE_PATH, "Internal storage"))
        out += StorageOption("Internal · Movies", "/sdcard/Movies/SharkDashCam", freeDetail("/sdcard/Movies/SharkDashCam", "Inside Movies"))
        out += StorageOption("Internal · DCIM", "/sdcard/DCIM/SharkDashCam", freeDetail("/sdcard/DCIM/SharkDashCam", "Inside DCIM"))
        val storageDir = File("/storage")
        storageDir.listFiles()?.sortedBy { it.name }?.forEach { vol ->
            if (vol.name in setOf("emulated", "self")) return@forEach
            if (!vol.isDirectory) return@forEach
            val stats = runCatching { StatFs(vol.path) }.getOrNull() ?: return@forEach
            if (stats.totalBytes <= 0L) return@forEach
            val freeGb = stats.availableBytes / (1024.0 * 1024 * 1024)
            val totalGb = stats.totalBytes / (1024.0 * 1024 * 1024)
            out += StorageOption(
                label = "USB / External (${vol.name})",
                path = "${vol.absolutePath}/SharkDashCam",
                detail = "%.1f GB free of %.1f GB".format(freeGb, totalGb),
                removable = true,
            )
        }
        return out
    }

    /** Updates the save location and ensures the directory exists when possible. */
    fun setStoragePath(rawPath: String): String {
        val clean = normalizeStoragePath(rawPath)
        update { it.copy(storagePath = clean) }
        runCatching { appFile(clean).mkdirs() }
        refreshStatus()
        return if (_status.value.running) {
            "Save location set to $clean (applies next time recording starts)"
        } else {
            "Save location set to $clean"
        }
    }

    private fun nearestExistingDir(path: String): File {
        var f = appFile(path)
        while (!f.exists() && f.parentFile != null) f = f.parentFile!!
        return if (f.exists()) f else Environment.getExternalStorageDirectory()
    }

    // ------------------------------------------------------------ status

    private fun refreshStatus() {
        val f = File(root, "status.json")
        var parsed = false
        val s = runCatching {
            val o = JSONObject(f.readText())
            parsed = true
            val ageSec = System.currentTimeMillis() / 1000 - o.optLong("updated")
            val pid = o.optInt("pid", 0)
            val claimedRunning = o.optBoolean("running") && (pid == 0 || pid != cleanedPid)
            val fresh = ageSec in -30..8
            val fr = o.optJSONObject("cams")
            val frames = fr?.keys()?.asSequence()?.associateWith { fr.optLong(it) } ?: emptyMap()
            RecStatus(
                running = claimedRunning && fresh,
                trip = o.optString("trip").ifEmpty { null },
                frames = frames,
                bytes = o.optLong("bytes"),
                error = o.optString("error"),
                startedMs = parseId(o.optString("trip")) ?: 0,
                helperVer = o.optInt("ver", 1),
                pid = pid,
                stale = claimedRunning && !fresh,
            )
        }.getOrDefault(RecStatus())
        _status.value = s
        // Nothing recording any more: the chosen save folder takes over (from the next start). A half-written
        // status.json (exists but didn't parse) doesn't count; a missing one (USB stick pulled) does.
        val confirmedIdle = !s.running && !s.stale && (parsed || !f.exists())
        if (confirmedIdle && _busy.value == null && activeRoot != null) activeRoot = null
        // A recorder that is running now makes any earlier start error stale.
        if (s.running && _lastResult.value != null && _busy.value == null) _lastResult.value = null
        if (s.running) updateTripMeta(s.trip)
    }

    /**
     * Kills a hung recorder: status.json says running but has stopped updating. Only acts when the file has been stale
     * for 20 s of awake time (uptime, so sleep doesn't count), the frame counts haven't moved, and `pidof sc` still
     * finds a process. A recorder that just woke up writes again within a second, long before this fires.
     */
    private suspend fun cleanupStaleHelperIfNeeded() {
        val s = _status.value
        if (!s.stale || _busy.value != null) { staleSinceUptime = 0L; staleFrames = null; return }
        val now = SystemClock.uptimeMillis()
        if (staleSinceUptime == 0L || staleFrames != s.frames) {
            staleSinceUptime = now; staleFrames = s.frames
            return
        }
        if (now - staleSinceUptime < 20_000L) return
        staleSinceUptime = 0L; staleFrames = null
        if (adb.state.value != LocalAdb.State.CONNECTED && !runCatching { adb.connect() }.getOrDefault(false)) return
        val alive = runCatching { adb.shell("pidof sc").output.trim() }.getOrDefault("")
        Log.e(TAG, "stale recorder (pid=${s.pid}, ver=${s.helperVer}, alive='$alive'); cleaning up")
        if (alive.isNotEmpty()) killHelperShell()
        markStopped(s.pid)
        refreshStatus()
    }

    /** True when the app can read the recorder's files; grants All files access through the shell if it's missing. */
    private suspend fun ensureFilesAccess(): Boolean {
        if (Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager()) return true
        runCatching { adb.shell("appops set ${ctx.packageName} MANAGE_EXTERNAL_STORAGE allow") }
        repeat(10) {
            if (Environment.isExternalStorageManager()) { Log.e(TAG, "granted All files access via shell"); return true }
            delay(200)
        }
        Log.e(TAG, "All files access missing and could not be granted")
        return false
    }

    private val helperLib get() = ctx.applicationInfo.nativeLibraryDir + "/libsharkcam_exe.so"

    /** True when the installed shell copy of the helper is byte-identical to the one in this APK. */
    private suspend fun helperBinaryCurrent(): Boolean {
        if (adb.state.value != LocalAdb.State.CONNECTED) return true      // can't check; don't disturb a recording
        val r = runCatching { adb.shell("cmp -s ${q(helperLib)} $helperDir/sc && echo same || echo diff").output.trim() }.getOrDefault("")
        return r != "diff"
    }

    /**
     * After an app update the old recorder keeps running. Restart it once (a ~2 s gap in the footage) so the new
     * helper takes effect without the driver stopping and starting. Only when the binary really changed.
     */
    private var checkedBinaryForPid = 0
    private suspend fun upgradeHelperIfNeeded() {
        val s = _status.value
        if (!s.running || _busy.value != null || s.pid == checkedBinaryForPid) return
        checkedBinaryForPid = s.pid           // one attempt per recorder process
        if (adb.state.value != LocalAdb.State.CONNECTED && !runCatching { adb.connect() }.getOrDefault(false)) return
        if (s.helperVer >= HELPER_VERSION && helperBinaryCurrent()) return
        Log.e(TAG, "recorder pid=${s.pid} ver=${s.helperVer} is not this app's helper; restarting it")
        val auto = autoStarted
        start(fromAuto = auto)
    }

    /** Stops whatever `sc` is running (by name only, never a remembered pid that Android may have reused). */
    private suspend fun killHelperShell() {
        val cmd = "P=\$(pidof sc); if [ -n \"\$P\" ]; then kill -TERM \$P 2>/dev/null; i=0; while [ \$i -lt 10 ] && [ -n \"\$(pidof sc)\" ]; do sleep 0.5; i=\$((i+1)); done; " +
            "P2=\$(pidof sc); if [ -n \"\$P2\" ]; then kill -KILL \$P2 2>/dev/null; echo forced:\$P2; fi; echo killed:\$P; else echo none; fi"
        val r = runCatching { adb.shell(cmd) }.getOrNull()
        Log.e(TAG, "killHelper -> ${r?.output?.trim()?.replace('\n', ' ')?.take(120)}")
    }

    /**
     * Marks status.json as stopped. The recorder (shell user) owns the file, so the app usually can't write it; the
     * shell rewrites it, and the pid is remembered either way so a leftover running:true is ignored.
     */
    private suspend fun markStopped(pid: Int) {
        if (pid > 0) cleanedPid = pid
        val f = File(root, "status.json")
        val o = runCatching { JSONObject(f.readText()) }.getOrDefault(JSONObject())
        o.put("running", false)
        o.put("updated", System.currentTimeMillis() / 1000)
        val json = o.toString()
        if (runCatching { f.writeText(json) }.isFailure) {
            runCatching { adb.shell("printf '%s\\n' ${q(json)} > ${q("$shellRoot/status.json")}") }
        }
    }

    private fun parseId(id: String): Long? = synchronized(fmt) {
        runCatching { fmt.parse(id.take(15))?.time }.getOrNull()
    }

    private fun formatNow(ms: Long): String = synchronized(fmt) { fmt.format(ms) }

    // ------------------------------------------------------------ start / stop

    suspend fun start(fromAuto: Boolean = false): Boolean = helperLock.withLock { startLocked(fromAuto) }

    private suspend fun startLocked(fromAuto: Boolean): Boolean {
        refreshStatus()
        val cur = _status.value
        if (_busy.value != null) return false
        // Already running the helper this app ships (same version and same binary): nothing to do.
        if (cur.running && cur.helperVer >= HELPER_VERSION && helperBinaryCurrent()) return true
        _busy.value = if (cur.running) "Updating the recorder…" else "Starting the cameras…"
        _lastResult.value = null
        try {
            if (adb.state.value != LocalAdb.State.CONNECTED && !adb.connect()) {
                _lastResult.value = "Couldn't reach the car's shell. Turn on Wireless debugging and accept the prompt, then try again."
                return false
            }
            // The recorder (shell user) writes status.json and clips to /sdcard/SharkDashCam; the app can only see them
            // with All files access, which a fresh install (or a factory reset) doesn't have.
            if (!ensureFilesAccess()) {
                _lastResult.value = "SharkOS-CE needs All files access to see the recordings. Turn it on in Android Settings › Apps › SharkOS-CE › Permissions, then try again."
                return false
            }
            // Always clear any hung, stale, or outdated sc process before launching a fresh helper.
            killHelperShell()
            if (cur.pid > 0) markStopped(cur.pid)
            cleanedPid = 0

            val lib = helperLib
            val s = _settings.value
            val cams = s.cams.joinToString(" ") { "${it.inputId}:${it.folder}" }
            val limitMb = s.storageGb * 1024L
            val token = java.util.UUID.randomUUID().toString().replace("-", "")
            sp.edit().putString("liveToken", token).apply()
            // The old recorder (if any) was stopped above using its own folder; the new one uses the chosen folder.
            val targetRoot = normalizeStoragePath(s.storagePath)
            activeRoot = targetRoot
            val cmd = "mkdir -p $helperDir ${q(targetRoot)} && cp ${q(lib)} $helperDir/sc && chmod 755 $helperDir/sc && cd $helperDir && " +
                "(SC_LIVE=$LIVE_PORT:$token nohup ./sc record ${q(targetRoot)} $CLIP_SECONDS ${s.quality.fps} ${s.quality.kbps} $limitMb $cams > $helperDir/log.txt 2>&1 < /dev/null &) ; echo started"
            val r = adb.shell(cmd)
            Log.e(TAG, "start(auto=$fromAuto) -> ${r.output.take(200)}")
            // Wait for the helper to report in with a fresh status.json.
            repeat(16) {
                delay(500)
                refreshStatus()
                if (_status.value.running) {
                    startedAtMs = System.currentTimeMillis()
                    autoStarted = fromAuto
                    autoSuppressed = false
                    parkedSinceMs = 0L
                    powerLevelAtStart = powerLevel() ?: -1
                    beginTripMeta(_status.value.trip)
                    Log.e(TAG, "started trip=${_status.value.trip} pid=${_status.value.pid} ver=${_status.value.helperVer}")
                    return true
                }
            }
            val log = runCatching { adb.shell("tail -n 5 $helperDir/log.txt").output.trim() }.getOrDefault("")
            Log.e(TAG, "start failed; helper log: $log")
            _lastResult.value = "The recorder didn't start. ${log.take(160)}"
            return false
        } finally {
            _busy.value = null
        }
    }

    /** [byUser] = the Stop button: in Automatic mode that also pauses auto-start until the next shift through Park. */
    suspend fun stop(byUser: Boolean = false) {
        if (_busy.value != null) return
        _busy.value = "Stopping and saving the last clip…"
        if (byUser) resumeOnDrive = false
        try {
            if (byUser && _settings.value.startMode != StartMode.MANUAL && currentGear().let { it == "D" || it == "R" }) autoSuppressed = true
            if (adb.state.value != LocalAdb.State.CONNECTED) adb.connect()
            val pid = _status.value.pid
            adb.shell("P=\$(pidof sc); [ -n \"\$P\" ] && kill -TERM \$P; echo sent")
            repeat(20) {
                delay(500)
                val alive = runCatching { adb.shell("pidof sc").output.trim() }.getOrDefault("")
                if (alive.isEmpty()) {
                    refreshStatus()
                    if (_status.value.running) markStopped(pid)
                    autoStarted = false
                    parkedSinceMs = 0L
                    refreshStatus()
                    Log.e(TAG, "stopped cleanly")
                    return
                }
            }
            // Still alive after 10 s (the recorder gives itself 8 s to finish its clips): force-kill.
            Log.e(TAG, "stop timed out; force-killing sc")
            killHelperShell()
            markStopped(pid)
            refreshStatus()
            autoStarted = false
            parkedSinceMs = 0L
        } finally {
            _busy.value = null
        }
    }

    /** The car was switched off. Dash cam only records while driving, so this always stops it. */
    fun onCarPowerOff(why: String) {
        scope.launch(Dispatchers.IO) {
            refreshStatus()
            if (_status.value.running || _status.value.stale) {
                Log.e(TAG, "car off ($why) -> stopping dashcam")
                // A Stop already in progress finishes on its own; otherwise wait for any start to settle first.
                repeat(20) { if (_busy.value == null) return@repeat; delay(500) }
                stop()
            }
        }
    }

    private fun powerLevel(): Int? = vehicle.readings.value["vehicle.powerLevel"]?.raw?.toInt()

    private fun currentGear(): String? {
        val raw = vehicle.readings.value["vehicle.gear"]?.raw ?: return null
        return vehicle.labelFor("vehicle.gear", raw)
    }

    /**
     * Fallback for a missed power broadcast: BYDAutoBodyworkDevice.getPowerLevel dropping below the level seen when
     * recording started (and to 1 or less) means the car went from on to accessory/off. Encoding not fully verified,
     * so it only ever acts on a drop, never on an absolute value.
     */
    private fun powerStep() {
        val s = _status.value
        if (!s.running) return
        val lvl = powerLevel() ?: return
        if (powerLevelAtStart < 0) { powerLevelAtStart = lvl; return }   // recording adopted after an app restart
        if (lvl < powerLevelAtStart && lvl <= 1 && _busy.value == null) {
            onCarPowerOff("power level $powerLevelAtStart -> $lvl")
            powerLevelAtStart = -1
        }
    }

    // ------------------------------------------------------------ auto start

    private var askedThisDrive = false
    private val _askPrompt = MutableStateFlow(false)
    /** True while "Record this drive?" should be on screen (start mode Ask me, in D or R, not recording). */
    val askPrompt: StateFlow<Boolean> = _askPrompt

    /** ADB test hook only: raises the question as if the car had just been shifted into D. */
    fun showAskPromptForTest() { askTestUntil = SystemClock.uptimeMillis() + 25_000L; _askPrompt.value = true }
    private var askTestUntil = 0L

    /** The driver's answer to "Record this drive?". Not now = no more questions until the next time in Park. */
    fun answerAsk(record: Boolean) {
        _askPrompt.value = false
        if (record) scope.launch(Dispatchers.IO) { start(fromAuto = true) } else autoSuppressed = true
    }

    private suspend fun autoStep() {
        val mode = _settings.value.startMode
        if (mode == StartMode.MANUAL || _busy.value != null) return
        val gear = currentGear() ?: return
        val now = System.currentTimeMillis()
        val running = _status.value.running
        if (gear == "P") { askedThisDrive = false; if (SystemClock.uptimeMillis() > askTestUntil) _askPrompt.value = false }
        if (gear == "P" && autoSuppressed) autoSuppressed = false
        if ((gear == "D" || gear == "R")) {
            parkedSinceMs = 0L
            if (!running && !autoSuppressed) {
                if (mode == StartMode.AUTO) {
                    if (now >= nextAutoTryMs && !start(fromAuto = true)) nextAutoTryMs = now + 60_000L
                } else if (!askedThisDrive) {
                    // Ask me: one question per drive, shown on whatever screen is open (see DashCamAskDialog).
                    askedThisDrive = true
                    _askPrompt.value = true
                }
            }
        } else if (gear == "P" && running && autoStarted) {
            if (parkedSinceMs == 0L) parkedSinceMs = now
            // Keep recording for two minutes after parking so a drive isn't cut mid-manoeuvre.
            if (now - parkedSinceMs > 120_000L) {
                Log.e(TAG, "auto-stopping after 2 min in Park")
                stop()
                parkedSinceMs = 0L
                autoStarted = false
            }
        }
    }

    // ------------------------------------------------------------ one trip per drive

    private var splitTrip: String? = null
    private var splitDrove = false
    private var splitParkedSinceMs = 0L

    /**
     * A recorder left running (Manual mode, or started by hand in Automatic) used to keep one trip going across many
     * drives, so the timer climbed to hours. Once a trip that has been driven (D/R seen) sits in Park for 2 minutes,
     * its trip is closed and a new one starts, so the timer resets and every drive is its own entry in Trips.
     * Automatic mode started by the app already ends the trip after 2 minutes in Park (autoStep), so it's left alone.
     */
    private suspend fun splitStep() {
        val s = _status.value
        if (!s.running || _busy.value != null) return
        if (s.trip != splitTrip) { splitTrip = s.trip; splitDrove = false; splitParkedSinceMs = 0L }
        if (_settings.value.startMode != StartMode.MANUAL && autoStarted) return
        val gear = currentGear() ?: return
        val now = System.currentTimeMillis()
        if (gear == "D" || gear == "R") { splitDrove = true; splitParkedSinceMs = 0L; return }
        if (gear != "P" || !splitDrove) return
        if (splitParkedSinceMs == 0L) { splitParkedSinceMs = now; return }
        if (now - splitParkedSinceMs < 120_000L) return
        Log.e(TAG, "2 min in Park after a drive -> ending trip ${s.trip}; resumes on next drive")
        splitParkedSinceMs = 0L
        stop()
        resumeOnDrive = true
    }

    private var notDrivingSinceMs = 0L
    /** A recording the park guard ended: restarts by itself at the next shift into D or R. */
    private var resumeOnDrive: Boolean
        get() = sp.getBoolean("resumeOnDrive", false)
        set(v) { sp.edit().putBoolean("resumeOnDrive", v).apply() }

    /** Moving by the car's speed or a fresh GPS fix: counts as driving even when the gear can't be read. */
    private fun moving(): Boolean {
        val kmh = vehicle.readings.value["vehicle.speedKmh"]?.raw
        if (kmh != null && kmh > 3.0) return true
        val fix = runCatching { gpsFix() }.getOrNull() ?: return false
        val ageMs = System.currentTimeMillis() - fix.time
        return fix.hasSpeed() && fix.speed > 2f && ageMs in -5_000L..15_000L
    }

    /**
     * Park guard: records only while driving, in every start mode however it was started. Never restarts in Park.
     * Stops after 2 minutes with the gear READ as P or N and no movement. With no gear reading at all (the car service
     * dropped out, e.g. after an app restart) it waits 10 minutes and still needs no movement: on 4 Dec 2026 a drive was
     * cut at 16:01 because a missing gear reading counted as Park. Switching the car off stops it via [onCarPowerOff].
     */
    private suspend fun parkGuardStep() {
        if (_busy.value != null) return
        val s = _status.value
        val gear = currentGear()
        val driving = gear == "D" || gear == "R" || moving()
        if (!s.running) {
            notDrivingSinceMs = 0L
            if (resumeOnDrive && driving) {
                resumeOnDrive = false
                Log.e(TAG, "driving again -> resuming recording")
                start(fromAuto = false)
            }
            return
        }
        if (driving) { notDrivingSinceMs = 0L; return }
        val now = System.currentTimeMillis()
        if (notDrivingSinceMs == 0L) { notDrivingSinceMs = now; return }
        val limitMs = if (gear == null) 600_000L else 120_000L
        if (now - notDrivingSinceMs < limitMs) return
        Log.e(TAG, "${limitMs / 60_000} min without D/R or movement (gear=$gear) -> stopping trip ${s.trip}; resumes on next drive")
        notDrivingSinceMs = 0L
        val wasManual = !autoStarted
        stop()
        if (wasManual) resumeOnDrive = true
    }

    // ------------------------------------------------------------ join a finished trip into one clip

    private val joining = java.util.concurrent.atomic.AtomicBoolean(false)
    private var lastJoinScanMs = 0L
    private val durCache = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** Duration of an MP4 in ms (cached), or null if it can't be read. */
    private fun durationOf(f: File): Long? {
        val key = "${f.path}:${f.length()}"
        durCache[key]?.let { return it }
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(f.path)
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.also { durCache[key] = it }
        } catch (_: Exception) { null } finally { runCatching { r.release() } }
    }

    private fun joinStep() {
        val now = SystemClock.uptimeMillis()
        if (now - lastJoinScanMs < 30_000L) return
        lastJoinScanMs = now
        if (!joining.compareAndSet(false, true)) return
        scope.launch(Dispatchers.IO) {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            try { joinFinishedTrips() } catch (e: Exception) { Log.e(TAG, "join failed: $e") }
            finally {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DEFAULT)
                joining.set(false)
            }
        }
    }

    /** Joins the 1-minute pieces of every trip that has ended into one clip per camera. The running trip is never touched. */
    private suspend fun joinFinishedTrips() {
        val s = _status.value
        val activeId = if (s.running || s.stale) s.trip else null
        val trips = File(root, "loop").listFiles { f -> f.isDirectory }?.sortedBy { it.name } ?: return
        // Only trips recorded after this feature was installed: older history (some of it many GB) is left as it is.
        if (!sp.contains("joinFromMs")) sp.edit().putLong("joinFromMs", System.currentTimeMillis()).apply()
        val joinFrom = sp.getLong("joinFromMs", Long.MAX_VALUE)
        for (trip in trips) {
            if (trip.name == activeId) continue
            if ((parseId(trip.name) ?: 0L) < joinFrom) continue
            for (camDir in trip.listFiles { f -> f.isDirectory } ?: continue) joinCam(camDir)
        }
    }

    private suspend fun removeClip(f: File) {
        if (!f.delete() && f.exists() && safeToRemove(f)) runCatching { adb.shell("rm -f ${q(shellPath(f))}") }
    }

    private suspend fun joinCam(dir: File) {
        File(dir, "join.tmp").delete()
        val all = dir.listFiles { f -> f.isFile && f.name.endsWith(".mp4") && f.length() > 1024 }?.sortedBy { it.name } ?: return
        // A join interrupted after the new clip was in place but before the pieces were removed: finish removing them.
        for (a in all.filter { it.name.endsWith(JOINED_SUFFIX) }) {
            val from = parseId(a.name.removeSuffix(".mp4")) ?: continue
            val to = from + (durationOf(a) ?: continue) + 5_000
            all.filter { !it.name.endsWith(JOINED_SUFFIX) && (parseId(it.name.removeSuffix(".mp4")) ?: -1L) in from..to }.forEach { removeClip(it) }
        }
        val pieces = dir.listFiles { f -> f.isFile && f.name.endsWith(".mp4") && !f.name.endsWith(JOINED_SUFFIX) && f.length() > 1024 }
            ?.sortedBy { it.name } ?: return
        if (pieces.size < 2) return
        if (System.currentTimeMillis() - pieces.maxOf { it.lastModified() } < 90_000L) return   // may still be written
        for (group in pieces.chunked(JOIN_MAX_PIECES)) {
            if (group.size < 2) continue
            val tmp = File(dir, "join.tmp")
            val ok = joinPieces(group, tmp) && tmp.length() > 1024
            if (!ok) { Log.e(TAG, "join of ${dir.parentFile?.name}/${dir.name} failed; keeping the pieces"); tmp.delete(); return }
            val out = File(dir, group[0].name.removeSuffix(".mp4") + JOINED_SUFFIX)
            if (!tmp.renameTo(out)) { tmp.delete(); return }
            Log.e(TAG, "joined ${group.size} pieces -> ${dir.parentFile?.name}/${dir.name}/${out.name} (${out.length() shr 20} MB)")
            group.forEach { removeClip(it) }
        }
    }

    /** Copies the H.264 samples of [pieces] into one MP4 (no re-encoding). */
    private fun joinPieces(pieces: List<File>, out: File): Boolean {
        var mux: MediaMuxer? = null
        var started = false
        try {
            fun videoTrack(ex: MediaExtractor): Int = (0 until ex.trackCount).first {
                ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
            }
            val first = MediaExtractor()
            first.setDataSource(pieces[0].path)
            val fmt = first.getTrackFormat(videoTrack(first))
            first.release()
            val fps = if (fmt.containsKey(MediaFormat.KEY_FRAME_RATE)) fmt.getInteger(MediaFormat.KEY_FRAME_RATE).coerceAtLeast(1) else 15
            val frameUs = 1_000_000L / fps
            mux = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val track = mux.addTrack(fmt)
            mux.start(); started = true
            val buf = ByteBuffer.allocateDirect(4 shl 20)
            val info = MediaCodec.BufferInfo()
            var base = 0L
            for (p in pieces) {
                val ex = MediaExtractor()
                try {
                    ex.setDataSource(p.path)
                    ex.selectTrack(videoTrack(ex))
                    var last = -1L
                    while (true) {
                        buf.clear()
                        val n = ex.readSampleData(buf, 0)
                        if (n < 0) break
                        val t = ex.sampleTime
                        val key = ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0
                        info.set(0, n, base + t, if (key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                        mux.writeSampleData(track, buf, info)
                        last = t
                        ex.advance()
                    }
                    if (last < 0) return false
                    base += last + frameUs
                } finally { ex.release() }
            }
            mux.stop(); started = false
            return true
        } catch (e: Exception) {
            Log.e(TAG, "joinPieces: $e")
            return false
        } finally {
            runCatching { if (started) mux?.stop() }
            runCatching { mux?.release() }
        }
    }

    // ------------------------------------------------------------ trip metadata (distance)

    private val metaFile get() = File(root, "trips.json")
    private fun odometer(): Double? = vehicle.readings.value["vehicle.odometerKm"]?.value

    private fun readMeta(): JSONObject = runCatching { JSONObject(metaFile.readText()) }.getOrDefault(JSONObject())

    private fun beginTripMeta(trip: String?) {
        val id = trip ?: return
        val odo = odometer() ?: return
        val m = readMeta()
        if (!m.has(id)) m.put(id, JSONObject().put("start", odo).put("end", odo))
        runCatching { root.mkdirs(); metaFile.writeText(m.toString()) }
    }

    private fun updateTripMeta(trip: String?) {
        val id = trip ?: return
        val odo = odometer() ?: return
        val m = readMeta()
        val e = m.optJSONObject(id) ?: JSONObject().put("start", odo)
        if (e.optDouble("end") != odo) {
            e.put("end", odo); m.put(id, e)
            runCatching { metaFile.writeText(m.toString()) }
        }
    }

    // ------------------------------------------------------------ clips

    /** Reads all trips (and saved moments) from disk. */
    suspend fun scan(): List<Trip> = withContext(Dispatchers.IO) {
        val meta = readMeta()
        val activeId = _status.value.trip.takeIf { _status.value.running }
        val out = ArrayList<Trip>()
        for ((base, moment) in listOf(File(root, "loop") to false, File(root, "saved") to true)) {
            base.listFiles()?.filter { it.isDirectory }?.forEach { dir ->
                val clips = ArrayList<Clip>()
                dir.listFiles()?.filter { it.isDirectory }?.forEach camDir@{ cd ->
                    val cam = Cam.fromFolder(cd.name) ?: return@camDir
                    cd.listFiles()?.filter { it.isFile && it.name.endsWith(".mp4") && it.length() > 1024 }?.forEach { f ->
                        val start = parseId(f.name.removeSuffix(".mp4")) ?: return@forEach
                        val dur = if (f.name.endsWith(JOINED_SUFFIX)) (durationOf(f) ?: (f.lastModified() - start)).coerceIn(1_000, (CLIP_SECONDS * JOIN_MAX_PIECES + 60L) * 1000L)
                        else (f.lastModified() - start).coerceIn(1_000, 70_000)
                        clips += Clip(cam, f, start, dur)
                    }
                }
                if (clips.isEmpty()) return@forEach
                val start = clips.minOf { it.startMs }
                val end = clips.maxOf { it.endMs }
                val e = meta.optJSONObject(dir.name)
                val dist = e?.let { (it.optDouble("end") - it.optDouble("start")).takeIf { d -> !d.isNaN() && d >= 0 } }
                out += Trip(dir.name, dir, start, end, clips, kept = !moment && File(dir, ".keep").exists(), moment = moment,
                    active = !moment && dir.name == activeId, distanceKm = dist)
            }
        }
        out.sortedByDescending { it.startMs }
    }

    fun storage(trips: List<Trip>): StorageInfo {
        val loop = trips.filter { !it.moment && !it.kept }.sumOf { it.sizeBytes }
        val probe = nearestExistingDir(shellRoot)
        val free = runCatching { StatFs(probe.path).availableBytes }.getOrDefault(0L)
        return StorageInfo(loop, _settings.value.storageGb * 1024L * 1024 * 1024, free)
    }

    /** True only for a trip/moment folder (or something inside one) under SharkDashCam/loop or /saved. Nothing broader is ever removed. */
    private fun safeToRemove(f: File): Boolean {
        val rel = runCatching { f.canonicalFile.relativeTo(root.canonicalFile).path.replace("\\", "/") }.getOrNull() ?: return false
        val parts = rel.split('/')
        return parts.size >= 2 && parts[0] in setOf("loop", "saved") && parts[1].isNotEmpty() && !parts.any { it == ".." || it.isEmpty() }
    }

    /** The recorder runs as the shell user, so files it wrote can only be removed by the shell user too. */
    private suspend fun shellPath(f: File): String {
        val rel = runCatching { f.canonicalFile.relativeTo(root.canonicalFile).path.replace("\\", "/") }.getOrNull()
        return if (rel != null) "$shellRoot/$rel" else f.absolutePath
    }

    suspend fun setKept(t: Trip, kept: Boolean) = withContext(Dispatchers.IO) {
        val k = File(t.dir, ".keep")
        if (kept) runCatching { k.writeText("keep") }
        else if (!runCatching { k.delete() }.getOrDefault(false) && k.exists() && safeToRemove(k)) runCatching { adb.shell("rm -f ${q(shellPath(k))}") }
        Unit
    }

    suspend fun delete(t: Trip): Boolean = withContext(Dispatchers.IO) {
        if (t.active) return@withContext false
        runCatching { t.dir.deleteRecursively() }
        if (t.dir.exists() && safeToRemove(t.dir)) runCatching { adb.shell("rm -rf ${q(shellPath(t.dir))}") }
        !t.dir.exists()
    }

    /**
     * Saves "an event": copies the last [minutes] minutes (all cameras) into Saved. While recording, the recorder is
     * first told to finish the clips it is writing, so the saved footage runs right up to the moment of the tap.
     * Returns the number of clips saved.
     */
    suspend fun saveLastMinutes(minutes: Int = _settings.value.saveMinutes): Int = withContext(Dispatchers.IO) {
        if (_status.value.running) {
            runCatching { adb.shell("P=\$(pidof sc); [ -n \"\$P\" ] && kill -USR1 \$P") }
            delay(2500)            // the clips close at the next key frame (within about a second)
        }
        val now = System.currentTimeMillis()
        val from = now - minutes * 60_000L
        val picked = scan().filter { !it.moment }.flatMap { it.clips }.filter { it.endMs >= from && it.startMs <= now }
        if (picked.isEmpty()) return@withContext 0
        val dest = File(root, "saved/${formatNow(now)}_last${minutes}min")
        var n = 0
        for (c in picked) {
            val d = File(dest, c.cam.folder).apply { mkdirs() }
            runCatching { c.file.copyTo(File(d, c.file.name), overwrite = true); n++ }
        }
        n
    }

    fun previewFile(cam: Cam) = File(root, "live/${cam.folder}.bmp")

    // ------------------------------------------------------------ photos

    private val photosDir get() = File(root, "photos")

    /**
     * Takes a full-size photo from every selected camera and saves JPEGs named by date and time
     * (`yyyyMMdd_HHmmss_<camera>.jpg`) in the save folder's photos/ folder. While recording, the running recorder is
     * signalled (SIGUSR2) so no second client opens the cameras; otherwise the helper's one-shot `snap` is used.
     * Returns how many photos were saved.
     */
    suspend fun takePhoto(): Int = withContext(Dispatchers.IO) {
        if (!photoLock.compareAndSet(false, true)) return@withContext 0
        try {
            if (adb.state.value != LocalAdb.State.CONNECTED && !runCatching { adb.connect() }.getOrDefault(false)) return@withContext 0
            if (!ensureFilesAccess()) return@withContext 0
            runCatching { photosDir.mkdirs() }
            val rawDir = File(photosDir, "raw")
            val shellRaw = "$shellRoot/photos/raw"
            val startedAt = System.currentTimeMillis() - 2000
            refreshStatus()
            val cfg = _settings.value
            val cams = cfg.cams.sortedBy { it.ordinal }
            // A GPS fix younger than 5 minutes (MotionRepository keeps it fresh while the app runs).
            val fix = if (cfg.photoGps) gpsFix()?.takeIf { (SystemClock.elapsedRealtimeNanos() - it.elapsedRealtimeNanos) < 300_000_000_000L } else null
            lastPhotoNote = if (cfg.photoGps && fix == null) "No GPS fix yet, so these photos have no location." else null
            var saved = 0
            suspend fun convertNew(): Int {
                var n = 0
                for (raw in rawDir.listFiles { f -> f.name.endsWith(".bmp") && f.lastModified() >= startedAt } ?: emptyArray()) {
                    val jpg = File(photosDir, raw.name.removeSuffix(".bmp") + ".jpg")
                    val ok = runCatching {
                        val decoded = android.graphics.BitmapFactory.decodeFile(raw.path) ?: error("undecodable")
                        val bmp = if (cfg.flatPhotos) Flatten.flat(decoded).also { decoded.recycle() } else decoded
                        jpg.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }
                        bmp.recycle()
                        val t = parseId(jpg.name.take(15))
                        runCatching {
                            val ex = android.media.ExifInterface(jpg.path)
                            if (t != null) ex.setAttribute(android.media.ExifInterface.TAG_DATETIME_ORIGINAL,
                                SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).format(t))
                            if (fix != null) {
                                fun dms(v: Double): String {
                                    val a = Math.abs(v)
                                    val d = a.toInt(); val m = ((a - d) * 60).toInt()
                                    val s = ((a - d) * 60 - m) * 60
                                    return "$d/1,$m/1,${(s * 1000).toLong()}/1000"
                                }
                                ex.setAttribute(android.media.ExifInterface.TAG_GPS_LATITUDE, dms(fix.latitude))
                                ex.setAttribute(android.media.ExifInterface.TAG_GPS_LATITUDE_REF, if (fix.latitude >= 0) "N" else "S")
                                ex.setAttribute(android.media.ExifInterface.TAG_GPS_LONGITUDE, dms(fix.longitude))
                                ex.setAttribute(android.media.ExifInterface.TAG_GPS_LONGITUDE_REF, if (fix.longitude >= 0) "E" else "W")
                                if (fix.hasAltitude()) {
                                    ex.setAttribute(android.media.ExifInterface.TAG_GPS_ALTITUDE, "${(Math.abs(fix.altitude) * 100).toLong()}/100")
                                    ex.setAttribute(android.media.ExifInterface.TAG_GPS_ALTITUDE_REF, if (fix.altitude >= 0) "0" else "1")
                                }
                            }
                            ex.saveAttributes()
                        }
                    }.isSuccess
                    if (!raw.delete()) runCatching { adb.shell("rm -f ${q("$shellRaw/${raw.name}")}") }
                    if (ok) n++ else jpg.delete()
                }
                return n
            }
            if (_status.value.running || _previewing.value) {
                val expected = if (_status.value.running) cams.count { _status.value.frames.containsKey(it.folder) }.coerceAtLeast(1) else Cam.entries.size
                adb.shell("P=\$(pidof sc); [ -n \"\$P\" ] && kill -USR2 \$P")
                var waited = 0
                while (waited < 6000) {
                    delay(300); waited += 300
                    val ready = rawDir.listFiles { f -> f.name.endsWith(".bmp") && f.lastModified() >= startedAt }?.size ?: 0
                    if (ready >= expected) break
                }
                saved += convertNew()
            } else {
                if (adb.shell("[ -x $helperDir/sc ] && echo ok").output.trim() != "ok") {
                    adb.shell("mkdir -p $helperDir && cp ${q(helperLib)} $helperDir/sc && chmod 755 $helperDir/sc")
                }
                adb.shell("mkdir -p ${q(shellRaw)}")
                for (cam in cams) {
                    val path = "$shellRaw/${formatNow(System.currentTimeMillis())}_${cam.folder}.bmp"
                    val r = runCatching { adb.shell("cd $helperDir && ./sc snap ${cam.inputId} ${q(path)}").output }.getOrDefault("")
                    Log.e(TAG, "photo ${cam.folder}: ${r.trim().lines().lastOrNull()?.take(100)}")
                    saved += convertNew()
                }
            }
            Log.e(TAG, "photo: saved $saved")
            saved
        } finally {
            photoLock.set(false)
        }
    }

    private val photoLock = java.util.concurrent.atomic.AtomicBoolean(false)

    /** A short note about the last [takePhoto] (e.g. no GPS fix), or null. */
    @Volatile var lastPhotoNote: String? = null
        private set

    // ------------------------------------------------------------ clearing space

    /** Size of the recordings that "Delete recordings" would remove: loop trips that aren't kept or being recorded. */
    suspend fun deletableRecordings(): Pair<Int, Long> {
        val t = scan().filter { !it.moment && !it.kept && !it.active }
        return t.size to t.sumOf { it.sizeBytes }
    }

    /** Deletes every loop trip that isn't kept or being recorded. Kept trips and Saved moments stay. Returns trips removed. */
    suspend fun deleteRecordings(): Int {
        var n = 0
        for (t in scan().filter { !it.moment && !it.kept && !it.active }) if (delete(t)) n++
        return n
    }

    fun photosSize(): Pair<Int, Long> = listPhotos().let { it.size to it.sumOf { p -> p.file.length() } }

    fun deleteAllPhotos(): Int = listPhotos().count { deletePhoto(it) }

    fun listPhotos(): List<Photo> =
        photosDir.listFiles { f -> f.isFile && f.name.endsWith(".jpg") }?.mapNotNull { f ->
            val t = parseId(f.name.take(15)) ?: f.lastModified()
            Photo(f, Cam.fromFolder(f.name.removeSuffix(".jpg").substringAfter('_').substringAfter('_')), t)
        }?.sortedByDescending { it.takenMs } ?: emptyList()

    fun deletePhoto(p: Photo): Boolean = runCatching { p.file.delete() }.getOrDefault(false)

    companion object {
        private const val TAG = "SharkDashCam"
        const val DEFAULT_STORAGE_PATH = "/sdcard/SharkDashCam"
        /** Must match sc::HELPER_VERSION in app/src/main/cpp/sharkcam.cpp. */
        const val HELPER_VERSION = 6
        const val LIVE_PORT = 47821
        /**
         * The recorder writes pieces this long, so a crash or power cut loses at most one piece. Once a trip has ended,
         * [joinFinishedTrips] joins its pieces (no re-encoding) into one clip per camera, up to [JOIN_MAX_PIECES] long.
         */
        const val CLIP_SECONDS = 60
        const val JOIN_MAX_PIECES = 60       // = 1 hour per joined clip
        private const val JOINED_SUFFIX = "_all.mp4"
        /** BYD's power broadcast; power_mode = false when the car is switched off. */
        private const val ACTION_BYD_POWER = "com.byd.autoservice.ACTION_POWER"

        /** Hours of driving a loop of [storageGb] holds with [cams] cameras at [quality] (video only, no sound). */
        fun loopHours(storageGb: Int, cams: Int, quality: Quality): Double {
            val mbPerMinPerCam = quality.kbps * 1000.0 / 8 * 60 / (1024.0 * 1024)
            return storageGb * 1024.0 / (mbPerMinPerCam * cams.coerceAtLeast(1)) / 60.0
        }

        fun normalizeStoragePath(raw: String): String {
            val cleaned = raw.trim().replace('\\', '/').trimEnd('/')
            if (cleaned.isEmpty() || cleaned == "/" || cleaned == "/sdcard" || cleaned == "/storage" || cleaned == "/storage/emulated/0") {
                return DEFAULT_STORAGE_PATH
            }
            if (cleaned.contains("..")) return DEFAULT_STORAGE_PATH
            return if (cleaned.startsWith("/")) cleaned else "/sdcard/$cleaned"
        }
    }
}
