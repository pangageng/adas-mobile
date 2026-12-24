package com.customadas.car

import android.content.Intent
import android.content.pm.ApplicationInfo
import androidx.car.app.CarAppService
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.validation.HostValidator
import com.customadas.service.AdasService

/**
 * Android Auto (ADAS Mobile): app kategori NAVIGASI, satu-satunya kategori yang boleh menggambar sendiri di layar
 * mobil. Kamera, YOLO, lajur, dan suara peringatan tetap jalan di HP (AdasService); layar mobil menampilkan
 * tampilan jalan 3D yang sama + petunjuk navigasi. Video kamera tidak pernah ditampilkan di mobil (kebijakan Android Auto).
 */
class AdasCarAppService : CarAppService() {

    override fun createHostValidator(): HostValidator =
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
        else HostValidator.Builder(applicationContext)
            .addAllowedHosts(androidx.car.app.R.array.hosts_allowlist_sample)
            .build()

    override fun onCreateSession(): Session = AdasSession()
}

class AdasSession : Session() {
    init {
        // Layar HP boleh mati selama Android Auto aktif: kamera + deteksi tetap jalan di foreground service
        // (wake lock parsial), tampilan 3D digambar di layar mobil.
        lifecycle.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
            override fun onCreate(owner: androidx.lifecycle.LifecycleOwner) { AdasService.carActive = true }
            override fun onStart(owner: androidx.lifecycle.LifecycleOwner) { AdasService.carVisible = true }
            override fun onStop(owner: androidx.lifecycle.LifecycleOwner) { AdasService.carVisible = false }
            override fun onDestroy(owner: androidx.lifecycle.LifecycleOwner) {
                AdasService.carActive = false
                // Mobil diputus & app tidak tampil di HP → hentikan kamera (hemat baterai), kecuali mode latar
                val app = carContext.applicationContext as com.customadas.CustomAdasApplication
                if (!AdasService.uiVisible && !app.settings.current.backgroundMode) AdasService.stop(carContext)
            }
        })
    }

    override fun onCreateScreen(intent: Intent): Screen {
        // Pipeline (kamera HP + deteksi) hidup di foreground service; mobil hanya menampilkan hasilnya.
        AdasService.start(carContext)
        return AdasNavScreen(carContext)
    }
}
