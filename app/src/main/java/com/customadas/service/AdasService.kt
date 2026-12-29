package com.customadas.service

import com.customadas.util.tr

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import com.customadas.fusion.HorizonAutoApplier
import androidx.core.content.ContextCompat
import com.customadas.CustomAdasApplication
import com.customadas.MainActivity
import com.customadas.R
import com.customadas.widget.WidgetUpdater
import com.customadas.util.Voice

/**
 * Foreground service (Fase 2, Agent 1): pemilik siklus hidup pipeline ADAS,
 * GPS, monitor termal, dan bunyi peringatan.
 *
 *  - Activity memanggil [start] di onStart. Di onStop, service dihentikan KECUALI
 *    mode latar belakang aktif (AppPrefs.backgroundMode) — maka ADAS tetap memantau
 *    & berbunyi saat aplikasi navigasi ada di depan.
 *  - targetSdk 29: tidak perlu foregroundServiceType; izin FOREGROUND_SERVICE cukup.
 *  - Partial wake lock menjaga CPU saat layar head unit redup.
 */
class AdasService : Service() {

    private val app get() = application as CustomAdasApplication
    private var wakeLock: PowerManager.WakeLock? = null
    private var voice: Voice? = null
    private var widgets: WidgetUpdater? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        startForeground(NOTIF_ID, buildNotification())
        startPending = false

        wakeLock = (getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "CustomAdas:pipeline")
            .apply {
                setReferenceCounted(false)
                acquire(WAKELOCK_MAX_MS)
            }

        val pipeline = app.pipeline
        pipeline.start()
        // start() juga menyalakan OBD (tanpa izin lokasi); GPS gagal dengan aman bila izin belum ada
        app.speed.start()
        app.thermal.start { tempC, level ->
            val prev = pipeline.thermalLevel
            pipeline.thermalLevel = level
            if (level != prev) Log.w(TAG, "Termal $prev -> $level (%.1f°C)".format(tempC))
            app.nav.allowNetwork = !level.lowPoly
            checkAutoHorizon()
            checkPhoneMount()
        }
        if (com.customadas.BuildConfig.PHONE) phoneMount.start()
        app.recorder.start()
        // v1.2: satu suara bersama — peringatan (AssistCenter) memotong suara navigasi
        val v = Voice(this).also { voice = it }
        app.nav.start(v)
        app.assist.start(v)
        running = true
        widgets = WidgetUpdater(app).also { it.start() }
        Log.i(TAG, "Service mulai")
    }

    private val phoneMount by lazy { com.customadas.util.PhoneMount(this, app.roughRoad, app.crash) { app.speed.setYaw(it) } }

    /**
     * ADAS Mobile: selama belum dikalibrasi manual, ikuti sudut dudukan HP (sensor gravitasi, saat mobil diam)
     * dan HFOV lensa kamera HP. Tiap ~2 s, hanya bila berubah cukup besar.
     */
    private fun checkPhoneMount() {
        if (!com.customadas.BuildConfig.PHONE) return
        val p = app.pipeline
        val cal = app.calibration.current()
        if (cal.isCalibrated || p.demoMode || p.replay.isRunning) return
        if (p.camera !== p.androidCamera) return
        var next = cal
        val hf = p.androidCamera.lensHfovDeg
        if (!hf.isNaN() && hf in 40f..140f && kotlin.math.abs(hf - cal.hfovDeg) > 1f) next = next.copy(hfovDeg = hf)
        val pitch = phoneMount.pitchRad()
        if (!pitch.isNaN() && app.speed.currentKmh < 3f) {
            val hy = com.customadas.util.PhoneMount.horizonY(pitch, next)
            if (kotlin.math.abs(hy - next.horizonY) > 0.01f) next = next.copy(horizonY = hy)
        }
        if (next != cal) {
            Log.i(TAG, "Dudukan HP: HFOV %.0f° horizon %.3f".format(next.hfovDeg, next.horizonY))
            app.calibration.update(next)
        }
    }

    private val horizonApplier = HorizonAutoApplier()
    private val horizonOut = FloatArray(2)

    /** Dipanggil tiap ~2 s (tick termal, main thread). Tidak aktif saat DEMO/replay. */
    private fun checkAutoHorizon() {
        val p = app.pipeline
        if (!app.settings.current.autoHorizonApply || p.demoMode || p.replay.isRunning) {
            horizonApplier.reset()
            return
        }
        val cal = app.calibration.current()
        if (horizonApplier.check(System.currentTimeMillis(), p.autoHorizon.estimate, cal.horizonX, cal.horizonY, horizonOut)) {
            Log.i(TAG, "Horizon otomatis: (%.3f, %.3f) -> (%.3f, %.3f)".format(cal.horizonX, cal.horizonY, horizonOut[0], horizonOut[1]))
            app.calibration.update(cal.copy(horizonX = horizonOut[0], horizonY = horizonOut[1]))
            autoHorizonApplied++
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startPending = false
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        // Izin GPS mungkin baru diberikan setelah service dibuat
        if (hasPermission(Manifest.permission.ACCESS_FINE_LOCATION)) app.speed.start()
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        if (com.customadas.BuildConfig.PHONE) phoneMount.stop()
        widgets?.stop()
        widgets = null
        app.assist.stop()
        app.nav.shutdown()
        voice?.release()
        voice = null
        app.recorder.stop()
        app.session.stop()
        app.pipeline.replay.let { if (it.isRunning) app.pipeline.setReplay(null) }
        app.thermal.stop()
        app.speed.stop()
        app.pipeline.stop()
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        Log.i(TAG, "Service berhenti")
        super.onDestroy()
    }

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, tr("ADAS active", "ADAS aktif"), NotificationManager.IMPORTANCE_LOW).apply {
                    description = tr("ADAS monitoring status (lane & distance ahead)", "Status pemantauan ADAS (lajur & jarak depan)")
                    setShowBadge(false)
                }
            )
        }
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stop = PendingIntent.getService(
            this, 1,
            Intent(this, AdasService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_adas)
            .setContentTitle(tr("${com.customadas.BuildConfig.APP_NAME} active", "${com.customadas.BuildConfig.APP_NAME} aktif"))
            .setContentText(tr("Watching the lane & distance to the vehicle ahead", "Memantau lajur & jarak kendaraan di depan"))
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, tr("STOP", "HENTIKAN"), stop).build())
            .setOngoing(true)
            .build()
    }

    private fun hasPermission(p: String) =
        ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    companion object {
        private const val TAG = "AdasService"
        /** Jumlah penerapan horizon otomatis sejak app dibuka (ditampilkan di Pengaturan). */
        @Volatile var autoHorizonApplied = 0
            private set
        private const val CHANNEL_ID = "adas_status"
        private const val NOTIF_ID = 42
        private const val ACTION_STOP = "com.customadas.action.STOP"
        /** Batas aman wake lock (diperbarui tiap service dibuat ulang). */
        private const val WAKELOCK_MAX_MS = 12L * 60 * 60 * 1000

        @Volatile var running = false
            private set
        /** ADAS Mobile: Android Auto sedang menampilkan app → service jalan terus walau layar HP mati. */
        @Volatile var carActive = false
        /** ADAS Mobile: Lajur sedang TAMPIL di layar mobil (bukan app lain seperti Google Maps) → layar HP boleh gelap. */
        @Volatile var carVisible = false
        /** Layar app di HP sedang tampil (MainActivity onStart..onStop). */
        @Volatile var uiVisible = false

        /** start() sudah dipanggil tetapi service belum dibuat (startForeground belum jalan). */
        @Volatile private var startPending = false

        fun start(context: Context) {
            startPending = true
            ContextCompat.startForegroundService(context, Intent(context, AdasService::class.java))
        }

        fun stop(context: Context) {
            if (startPending && !running) {
                // stopService sebelum startForeground = app di-crash sistem (ForegroundServiceDidNotStartInTime);
                // terjadi bila mobil langsung diputus setelah tersambung. Antre STOP: onCreate tetap memanggil
                // startForeground, lalu onStartCommand berhenti.
                ContextCompat.startForegroundService(context,
                    Intent(context, AdasService::class.java).setAction(ACTION_STOP))
            } else {
                context.stopService(Intent(context, AdasService::class.java))
            }
        }
    }
}
