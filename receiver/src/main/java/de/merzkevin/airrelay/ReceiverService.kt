/*
 * AirRelay, Copyright (C) 2026 Kevin Merz
 * SPDX-License-Identifier: GPL-3.0-or-later WITH LicenseRef-AirRelay-Amazon-Appstore-SDK-exception
 * GNU GPL version 3 or later, with the additional permission in LICENSE-EXCEPTION.md.
 */
package de.merzkevin.airrelay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.database.ContentObserver
import android.hardware.display.DisplayManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.Display
import de.merzkevin.airrelay.billing.Subscriptions
import de.merzkevin.airrelay.bridge.NativeBridge
import de.merzkevin.airrelay.bridge.NativeCallbacks
import de.merzkevin.airrelay.core.Entitlement
import de.merzkevin.airrelay.core.FreeTrialRules
import de.merzkevin.airrelay.core.HlsPolicy
import de.merzkevin.airrelay.core.LicenseGate
import de.merzkevin.airrelay.core.NetworkCatchUps
import de.merzkevin.airrelay.core.NetworkKey
import de.merzkevin.airrelay.core.RatingStore
import de.merzkevin.airrelay.core.ReceiverConfig
import de.merzkevin.airrelay.core.ReceiverState
import de.merzkevin.airrelay.core.ServerStatus
import de.merzkevin.airrelay.core.Size
import de.merzkevin.airrelay.core.TestPackage
import de.merzkevin.airrelay.core.TrialCounter
import de.merzkevin.airrelay.core.TrialDecision
import de.merzkevin.airrelay.core.WifiAdvice
import de.merzkevin.airrelay.core.advertisedSize
import de.merzkevin.airrelay.core.airplayVolumeToGainQ15
import de.merzkevin.airrelay.core.announcedReceiverName
import de.merzkevin.airrelay.core.bandClass
import de.merzkevin.airrelay.core.catchUpClass
import de.merzkevin.airrelay.core.deviceIdFor
import de.merzkevin.airrelay.core.needsFullScreenAlert
import de.merzkevin.airrelay.core.pickIpv4
import de.merzkevin.airrelay.core.rssiClass
import de.merzkevin.airrelay.core.startOutcome
import de.merzkevin.airrelay.core.wifiAdvice
import de.merzkevin.airrelay.core.withSuccess
import de.merzkevin.airrelay.core.localEpochDay
import de.merzkevin.airrelay.video.HlsVideo
import de.merzkevin.airrelay.video.HlsVideoFactory
import de.merzkevin.airrelay.video.VideoRenderer
import java.net.NetworkInterface
import java.io.File

/**
 * Foreground service that owns the receiver: native server, dns-sd announcement, video
 * decoder and the state the activity renders. Runs without the activity, starts at boot
 * and brings the activity to the front when a sender starts mirroring.
 *
 * Idle cost: no timers, no polling. Work happens only on events (sender connects, network
 * or device name changes). The "server" thread only runs start/stop/restart. The Wi-Fi
 * signal is read at those events too, never on a timer.
 */
class ReceiverService : Service(), NativeCallbacks, VideoRenderer.Listener {

    interface Listener {
        fun onStateChanged(state: ReceiverState)
    }

    inner class LocalBinder : Binder() {
        val service: ReceiverService get() = this@ReceiverService
    }

    private val main = Handler(Looper.getMainLooper())
    private lateinit var serverThread: HandlerThread
    private lateinit var server: Handler
    private val binder = LocalBinder()

    private val stateLock = Any()
    @Volatile var state = ReceiverState()
        private set
    private var notifyPending = false
    var listener: Listener? = null
        set(value) {
            field = value
            value?.onStateChanged(state)
        }

    lateinit var renderer: VideoRenderer
        private set

    // server thread only
    private var handle = 0L
    private var multicastLock: WifiManager.MulticastLock? = null
    private var nsdRegistrations = ArrayList<NsdManager.RegistrationListener>()
    private var startedName: String? = null
    private var startedIp: String? = null
    /** Phases in which the picture fell behind since the receiver started, on the network the
     *  stick is on now: another network or band starts again at 0 (memory only). */
    private val catchUpsOnNetwork = NetworkCatchUps()

    private var wakeLock: PowerManager.WakeLock? = null
    @Volatile private var senderDb = 0f

    /** HLS player (HlsPolicy), set in onCreate. ExoPlayer itself only exists while a video plays. */
    private var hls: HlsVideo? = null

    /** Player state goes to native code on the server thread, like every other native call. */
    private val hlsReporter = HlsVideo.Reporter { position, duration, rate, ready ->
        server.post { if (handle != 0L) NativeBridge.nativeUpdatePlaybackInfo(handle, position, duration, rate, ready) }
    }

    /** Side-by-side test package (".dev", debug): announces "<name> Dev" (TestPackage). */
    private val testPackage by lazy { TestPackage.isTestPackage(packageName, BuildConfig.DEBUG) }

    private val nsd by lazy { getSystemService(Context.NSD_SERVICE) as NsdManager }
    private val connectivity by lazy { getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager }

    override fun onCreate() {
        super.onCreate()
        startInForeground()
        // before the server: the gate must know the stored status when the first sender comes
        Subscriptions.init(this)
        trialCounter = TrialCounter(UsageStore(this))
        LicenseGate.trialUsed = trialCounter.used
        serverThread = HandlerThread("server").apply { start() }
        server = Handler(serverThread.looper)
        renderer = VideoRenderer(this, codecSize())
        hls = HlsVideoFactory.create(this, hlsReporter)
        wakeLock = (getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "airrelay:session")
            .apply { setReferenceCounted(false) }
        server.post { startServer() }
        connectivity.registerDefaultNetworkCallback(networkCallback)
        contentResolver.registerContentObserver(
            Settings.Global.getUriFor(DEVICE_NAME_SETTING), false, nameObserver)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // debug builds: a test stream can be fed while the app is in the background
        DebugHooks.onIntent(this, intent, this)
        return START_STICKY
    }

    override fun onBind(intent: Intent): IBinder = binder

    override fun onDestroy() {
        main.removeCallbacks(trialTick)
        contentResolver.unregisterContentObserver(nameObserver)
        try { connectivity.unregisterNetworkCallback(networkCallback) } catch (_: Exception) {}
        server.post { stopServer() }
        serverThread.quitSafely()
        try { serverThread.join(SERVER_JOIN_MS) } catch (_: InterruptedException) {}
        renderer.stopSession()
        hls?.release()
        wakeLock?.release()
        super.onDestroy()
    }

    // ---- actions from the activity ----

    /** Retry after an error screen. */
    fun retry() {
        server.post { restartServer("retry") }
    }

    /** Back pressed twice during mirroring. */
    fun stopMirroring() {
        Log.i(TAG, "stop requested on the TV")
        server.post { if (handle != 0L) NativeBridge.nativeDisconnect(handle) }
        renderer.stopSession()
        update { it.copy(mirroring = false, firstFrameShown = false, videoSize = null) }
    }

    /** Debug builds only (DebugHooks): show a server state without breaking the network.
     *  Unused in release, R8 removes it. */
    fun debugShowStatus(status: ServerStatus) = update { it.copy(server = status) }

    // ---- server lifecycle (server thread) ----

    private fun startServer() {
        if (handle != 0L) return
        val name = announcedReceiverName(Settings.Global.getString(contentResolver, DEVICE_NAME_SETTING), testPackage)
        val ip = currentIpv4()
        // the hint counter keeps counting up, so a screen never mistakes a new hint for one it showed
        update { it.restarting(name, ip) }
        if (ip == null) {
            finishStart(startOutcome(null, false, null), name, null, 0)
            return
        }
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        NativeBridge.nativeSetDefaultStreamValues(
            am.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull() ?: 0,
            am.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER)?.toIntOrNull() ?: 0,
        )
        val helper = File(applicationInfo.nativeLibraryDir, ReceiverConfig.PLAYFAIR_HELPER)
        if (!helper.canExecute() || !NativeBridge.nativeSetPlayfairHelper(helper.path)) {
            // the receiver still starts; a sender then gets an error at SETUP (patch 0008)
            Log.e(TAG, "playfair helper not usable: $helper")
        }
        val size = advertisedSize(displaySize(), null)
        val deviceId = deviceIdFor(Settings.Secure.getString(contentResolver, Settings.Secure.ANDROID_ID))
        handle = NativeBridge.nativeInit(this, deviceId, name, size.width, size.height,
            ReceiverConfig.MAX_FPS, ReceiverConfig.ADVERTISE_ALAC)
        if (handle == 0L) {
            finishStart(startOutcome(ip, false, null), name, ip, 0)
            return
        }
        if (hls != null) {
            val locales = resources.configuration.locales
            val langs = HlsPolicy.systemLanguages((0 until locales.size()).map { locales[it].language })
            Log.i(TAG, "HLS video ${if (NativeBridge.nativeSetHlsEnabled(handle, langs)) "on" else "NOT available"} ($langs)")
        }
        var port: Int? = null
        for (p in ReceiverConfig.PORTS_TO_TRY) {
            val bound = NativeBridge.nativeStart(handle, p)
            if (bound > 0) { port = bound; break }
        }
        if (port == null) {
            NativeBridge.nativeDestroy(handle)
            handle = 0L
            finishStart(startOutcome(ip, true, null), name, ip, 0)
            return
        }
        multicastLock = (applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
            .createMulticastLock("airrelay:mdns").apply {
                setReferenceCounted(false)
                acquire()
            }
        register("_airplay._tcp", name, port, NativeBridge.nativeTxtRecords(handle, false))
        register("_raop._tcp", NativeBridge.nativeRaopServiceName(handle) ?: name, port,
            NativeBridge.nativeTxtRecords(handle, true))
        startedName = name
        startedIp = ip
        Log.i(TAG, "receiver '$name' running on $ip:$port, ${size.width}x${size.height}@${ReceiverConfig.MAX_FPS}")
        finishStart(startOutcome(ip, true, port), name, ip, port)
    }

    private fun finishStart(status: ServerStatus, name: String, ip: String?, port: Int) {
        if (status != ServerStatus.RUNNING) Log.w(TAG, "receiver not started: $status")
        update { it.copy(server = status, name = name, ip = ip, port = port) }
        if (status == ServerStatus.RUNNING) refreshWifiAdvice(announce = true)
    }

    /**
     * Server thread. Reads the Wi-Fi signal once (no polling) and raises the hint counter when
     * the advice is worth showing: always when [announce] (receiver ready, mirroring starts),
     * otherwise only if the advice changed (the picture fell behind once more).
     */
    private fun refreshWifiAdvice(announce: Boolean, catchUp: Boolean = false) {
        var rssi: Int? = null
        var freq: Int? = null
        var network: Long? = null
        try {
            val active = connectivity.activeNetwork
            network = active?.networkHandle
            val caps = connectivity.getNetworkCapabilities(active)
            if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true) {
                @Suppress("DEPRECATION")
                val info = (applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager).connectionInfo
                rssi = info?.rssi
                freq = info?.frequency
            }
        } catch (e: Exception) {
            Log.w(TAG, "Wi-Fi signal not readable: ${e.message}")
        }
        val key = NetworkKey(network, bandClass(freq))
        val catchUps = if (catchUp) catchUpsOnNetwork.add(key) else catchUpsOnNetwork.countOn(key)
        val advice = wifiAdvice(rssiClass(rssi), key.band, catchUpClass(catchUps))
        Log.i(TAG, "Wi-Fi rssi=$rssi dBm freq=$freq MHz network=$network catchUps=$catchUps -> $advice")
        update { it.withWifiAdvice(advice, announce) }
    }

    private fun stopServer() {
        nsdRegistrations.forEach { try { nsd.unregisterService(it) } catch (_: Exception) {} }
        nsdRegistrations.clear()
        multicastLock?.release()
        multicastLock = null
        if (handle != 0L) {
            NativeBridge.nativeStop(handle)
            NativeBridge.nativeDestroy(handle)
            handle = 0L
        }
        hls?.stop()
        startedName = null
        startedIp = null
        catchUpsOnNetwork.reset()
        renderer.stopSession()
        update { it.withoutSession() }
    }

    private fun restartServer(reason: String) {
        Log.i(TAG, "restarting receiver: $reason")
        stopServer()
        startServer()
    }

    private fun register(type: String, serviceName: String, port: Int, txt: Array<String>?) {
        val info = NsdServiceInfo().apply {
            this.serviceName = serviceName
            serviceType = type
            this.port = port
            txt?.let { for (i in 0 until it.size / 2) setAttribute(it[2 * i], it[2 * i + 1]) }
        }
        val l = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) {
                Log.i(TAG, "$type registered as '${info.serviceName}'")
                // dns-sd renames on a clash ("Name (2)"); show what the iPhone will list
                if (type == "_airplay._tcp") update { it.copy(name = info.serviceName) }
            }
            override fun onRegistrationFailed(info: NsdServiceInfo, code: Int) {
                Log.e(TAG, "$type registration failed: $code")
                // without the announcement no iPhone can find the receiver: say so
                if (type == "_airplay._tcp") update { it.copy(server = ServerStatus.START_FAILED) }
            }
            override fun onServiceUnregistered(info: NsdServiceInfo) {}
            override fun onUnregistrationFailed(info: NsdServiceInfo, code: Int) {}
        }
        nsdRegistrations.add(l)
        nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, l)
    }

    // delivered on the system's connectivity thread; all work moves to the server thread
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { server.post { onNetworkEvent() } }
        override fun onLost(network: Network) { server.post { onNetworkEvent() } }
        override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) { server.post { onNetworkEvent() } }
    }

    // server thread
    private fun onNetworkEvent() {
        val ip = currentIpv4()
        val s = state.server
        when {
            ip == startedIp && s == ServerStatus.RUNNING -> Unit
            ip == null && handle == 0L -> update { it.copy(server = ServerStatus.NO_NETWORK, ip = null) }
            else -> restartServer("network $startedIp -> $ip")
        }
    }

    private val nameObserver = object : ContentObserver(main) {
        override fun onChange(selfChange: Boolean) {
            val name = announcedReceiverName(Settings.Global.getString(contentResolver, DEVICE_NAME_SETTING), testPackage)
            server.post { if (startedName != null && name != startedName) restartServer("device name changed") }
        }
    }

    private fun currentIpv4(): String? = try {
        pickIpv4(NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .map { nif -> nif.name to nif.inetAddresses.toList().mapNotNull { a -> a.hostAddress?.takeIf { '.' in it } } })
    } catch (e: Exception) {
        Log.w(TAG, "network interfaces not readable", e)
        null
    }

    private fun displaySize(): Size {
        val mode = getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)?.mode
        return if (mode != null) Size(mode.physicalWidth, mode.physicalHeight)
        else resources.displayMetrics.let { Size(it.widthPixels, it.heightPixels) }
    }

    private fun codecSize(): Size = advertisedSize(displaySize(), null)

    // ---- state ----

    private fun update(change: (ReceiverState) -> ReceiverState) {
        val wakeChange: Boolean
        synchronized(stateLock) {
            val old = state
            val new = change(old)
            if (new == old) return
            state = new
            sessionRunning = new.mirroring
            wakeChange = old.needsWakeLock != new.needsWakeLock
            if (notifyPending) return@synchronized
            notifyPending = true
            main.post {
                synchronized(stateLock) { notifyPending = false }
                listener?.onStateChanged(state)
            }
        }
        if (wakeChange) {
            if (state.needsWakeLock) wakeLock?.acquire(WAKE_LOCK_MAX_MS) else wakeLock?.release()
        }
    }

    // ---- NativeCallbacks (UxPlay threads) ----

    override fun onConnectionInit() {
        update { it.copy(connections = it.connections + 1) }
        // measure.sh reads this line
        Log.i(TAG, "Client connected (${state.connections}) at ${SystemClock.elapsedRealtime()} ms")
    }

    override fun onConnectionDestroy() {
        var last = false
        update {
            val n = (it.connections - 1).coerceAtLeast(0)
            last = n == 0
            if (last) it.withoutSession() else it.copy(connections = n)
        }
        Log.i(TAG, "Client disconnected (${state.connections})")
        if (last) {
            server.post { if (handle != 0L) NativeBridge.nativeAudioStop(handle) }
            renderer.stopSession()
            main.post { endFreeTransfer(null) }
        }
    }

    // ---- free trial (T-AIRRELAY-GRATISPROBE, FreeTrial.kt) ----

    private lateinit var trialCounter: TrialCounter
    private val trialMutex = Any()

    /** UxPlay thread, before the gate is asked: starts and counts a free transfer if one is due. */
    private fun startFreeTransferIfDue() {
        synchronized(trialMutex) {
            when (LicenseGate.trial(SystemClock.elapsedRealtime())) {
                TrialDecision.START_FREE -> {
                    if (!trialCounter.countOne()) {
                        Log.w(TAG, "free transfer not stored, refused")
                        return
                    }
                    LicenseGate.trialUsed = trialCounter.used
                    LicenseGate.trialLock = null
                    LicenseGate.freeSinceMs = SystemClock.elapsedRealtime()
                    Log.i(TAG, "free transfer ${LicenseGate.trialUsed} of ${FreeTrialRules.FREE_TRANSFERS} started")
                    main.removeCallbacks(trialTick)
                    main.postDelayed(trialTick, FreeTrialRules.TICK_MS)
                }
                TrialDecision.USED_UP -> LicenseGate.trialLock = TrialDecision.USED_UP
                else -> return
            }
        }
        update { it.copy(trialSeq = it.trialSeq + 1) }
    }

    /** Main thread, every [FreeTrialRules.TICK_MS] while a free transfer runs. */
    private val trialTick: Runnable = object : Runnable {
        override fun run() {
            if (LicenseGate.freeSinceMs < 0) {
                return
            }
            when (LicenseGate.trial(SystemClock.elapsedRealtime())) {
                TrialDecision.SUBSCRIBED -> endFreeTransfer(null)
                TrialDecision.TIME_UP -> {
                    Log.i(TAG, "free transfer over after ${FreeTrialRules.MAX_TRANSFER_MS / 60_000} minutes")
                    hls?.stop()
                    stopMirroring()
                    endFreeTransfer(TrialDecision.TIME_UP)
                    bringToFront(FrontReason.SENDER_REFUSED)
                }
                TrialDecision.WARN -> {
                    update { it.copy(trialWarning = true) }
                    main.postDelayed(this, FreeTrialRules.TICK_MS)
                }
                else -> main.postDelayed(this, FreeTrialRules.TICK_MS)
            }
        }
    }

    /** A picture or sound arrived: today counts as a day with a successful transfer
     *  (T-AIRRELAY-BEWERTUNG). Any thread; stored on the main thread. */
    private fun recordSuccessfulTransfer() {
        main.post {
            val now = System.currentTimeMillis()
            val today = localEpochDay(now, java.util.TimeZone.getDefault().getOffset(now))
            val store = RatingStore(UsageStore(this))
            val before = store.load()
            val after = before.withSuccess(today)
            if (after != before) {
                store.save(after)
            }
        }
    }

    /** Main thread: the free transfer is over (sender gone, time up, or subscribed meanwhile). */
    private fun endFreeTransfer(lock: TrialDecision?) {
        main.removeCallbacks(trialTick)
        synchronized(trialMutex) {
            if (LicenseGate.freeSinceMs < 0 && lock == null) {
                return
            }
            LicenseGate.freeSinceMs = -1
            if (lock != null) {
                LicenseGate.trialLock = lock
            }
        }
        update { it.copy(trialWarning = false, trialSeq = it.trialSeq + 1) }
    }

    /**
     * First SETUP of a sender (UxPlay thread). Without a subscription the sender is refused
     * before any stream exists (native side answers 403), and the TV shows why.
     * A session that was admitted keeps running even if the subscription runs out during it.
     */
    override fun onClientRequest(): Boolean {
        startFreeTransferIfDue()
        val admitted = LicenseGate.admitsSender()
        if (!admitted) {
            Log.i(TAG, "sender refused: ${LicenseGate.access}")
            Subscriptions.onSenderRefused()
            main.post { bringToFront(FrontReason.SENDER_REFUSED) }
        }
        return admitted
    }

    override fun onMirrorRunning(running: Boolean) {
        Log.i(TAG, "Mirroring ${if (running) "started" else "stopped"} at ${SystemClock.elapsedRealtime()} ms")
        if (running) {
            renderer.startSession()
            update { it.copy(mirroring = true, firstFrameShown = false, videoSize = null) }
            main.post { bringToFront(FrontReason.MIRRORING) }
            server.post { refreshWifiAdvice(announce = true) }
        } else {
            renderer.stopSession()
            update { it.copy(mirroring = false, firstFrameShown = false, videoSize = null) }
            server.post { refreshWifiAdvice(announce = false) }
        }
    }

    override fun onVideoData(data: ByteArray, ptsNs: Long) = renderer.onFrame(data, ptsNs)

    // ---- HLS video (see HlsPolicy) ----

    /**
     * /play (UxPlay thread). Native code already refused a sender without a subscription with
     * 403 (patch 0009); this is the second lock, so a native slip still plays nothing.
     */
    override fun onVideoPlay(url: String, startSec: Float) {
        if (!LicenseGate.admitsSender()) {
            Log.i(TAG, "HLS play refused: ${LicenseGate.access}")
            hlsReporter.report(0f, -1f, 0f, false) // "ended": the sender stops waiting
            Subscriptions.onSenderRefused()
            main.post { bringToFront(FrontReason.SENDER_REFUSED) }
            return
        }
        Log.i(TAG, "HLS play requested from $startSec s")
        hls?.play(url, startSec)
    }

    override fun onVideoScrub(sec: Float) { hls?.scrub(sec) }
    override fun onVideoRate(rate: Float) { hls?.rate(rate) }
    override fun onVideoStop() { hls?.stop() }

    override fun onAudioFormat(ct: Int, spf: Int, usingScreen: Boolean) {
        val h = handle
        if (h != 0L) {
            NativeBridge.nativeAudioStart(h)
            NativeBridge.nativeAudioFormat(h, ct, spf)
            NativeBridge.nativeSetGain(h, airplayVolumeToGainQ15(senderDb))
        }
        Log.i(TAG, "audio ct=$ct spf=$spf screen=$usingScreen")
        if (!usingScreen) {
            update { it.copy(audioSession = true) }
            recordSuccessfulTransfer()
        }
    }

    override fun onAudioTeardown() {
        val h = handle
        if (h != 0L) NativeBridge.nativeAudioStop(h)
        update { it.copy(audioSession = false) }
    }

    override fun onVolume(db: Float) {
        senderDb = db
        val h = handle
        if (h != 0L) NativeBridge.nativeSetGain(h, airplayVolumeToGainQ15(db))
    }

    override fun onClientVolume(): Float = senderDb

    // ---- VideoRenderer.Listener (video thread) ----

    override fun onVideoSize(size: Size) = update { it.copy(videoSize = size) }

    override fun onFirstFrameRendered() {
        update { it.copy(firstFrameShown = true) }
        recordSuccessfulTransfer()
    }

    override fun onCatchUp(phases: Long) {
        // counted on the network the stick is on at this moment
        server.post { refreshWifiAdvice(announce = false, catchUp = true) }
    }

    // ---- helpers ----

    private enum class FrontReason { MIRRORING, SENDER_REFUSED }

    private fun bringToFront(reason: FrontReason) {
        when (reason) {
            FrontReason.MIRRORING -> if (LicenseGate.current() != Entitlement.UNLOCKED || !state.mirroring) return
            FrontReason.SENDER_REFUSED -> if (LicenseGate.current() == Entitlement.UNLOCKED) return
        }
        // Allowed from a foreground service up to Android 9 (Fire OS 7). Android 10+
        // (Fire OS 8) ignores it while the app is in the background; there the full-screen
        // notification is the way back (README "Fire OS 8"). If the start does work, the
        // activity removes the notification again as soon as it is visible.
        try {
            startActivity(Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        } catch (e: Exception) {
            Log.w(TAG, "could not bring the app to the front", e)
        }
        if (needsFullScreenAlert(Build.VERSION.SDK_INT) && !MainActivity.visible) showOpenAlert(reason)
    }

    /** Android 10+: high-priority notification with a full-screen intent that opens the app. */
    private fun showOpenAlert(reason: FrontReason) {
        try {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(
                ALERT_CHANNEL_ID, getString(R.string.alert_channel), NotificationManager.IMPORTANCE_HIGH))
            val open = PendingIntent.getActivity(this, 1,
                Intent(this, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val text = if (reason == FrontReason.MIRRORING) R.string.alert_mirroring else R.string.alert_refused
            val n = Notification.Builder(this, ALERT_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(getString(R.string.app_name))
                .setContentText(getString(text))
                .setCategory(Notification.CATEGORY_CALL)
                .setFullScreenIntent(open, true)
                .setContentIntent(open)
                .setAutoCancel(true)
                .setTimeoutAfter(ALERT_TIMEOUT_MS)
                .build()
            nm.notify(ALERT_NOTIFICATION_ID, n)
        } catch (e: Exception) {
            Log.w(TAG, "could not show the open alert", e)
        }
    }

    private fun startInForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel(
                CHANNEL_ID, getString(R.string.notification_channel), NotificationManager.IMPORTANCE_LOW))
        }
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE)
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        val notification = builder
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(getString(R.string.notification_text))
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    companion object {
        private const val TAG = "AirRelayService"
        private const val CHANNEL_ID = "receiver"
        private const val NOTIFICATION_ID = 1
        /** Android 10+ only: full-screen "open the app" alert (Fire OS 8). */
        private const val ALERT_CHANNEL_ID = "open_request"
        const val ALERT_NOTIFICATION_ID = 2
        private const val ALERT_TIMEOUT_MS = 60_000L
        private const val SERVER_JOIN_MS = 2000L
        /** Safety net only; released as soon as the session ends. */
        private const val WAKE_LOCK_MAX_MS = 6 * 60 * 60 * 1000L
        /** Settings.Global.DEVICE_NAME (constant is API 25, the key exists on Fire OS 6 too). */
        const val DEVICE_NAME_SETTING = "device_name"

        /** A mirror session is running (the activity skips the Amazon calls then). */
        @Volatile var sessionRunning = false
            private set

        fun start(context: Context) {
            val intent = Intent(context, ReceiverService::class.java)
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent) else context.startService(intent)
        }
    }
}
