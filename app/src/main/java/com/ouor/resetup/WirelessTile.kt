package com.ouor.resetup

import android.Manifest
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast

/** Wireless debugging on/off. Needs WRITE_SECURE_SETTINGS once, granted through Shizuku; works without Shizuku after that. */
class WirelessTile : TileService() {
    private val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) = show()
    }
    private val on get() = Settings.Global.getInt(contentResolver, KEY, 0) == 1

    override fun onStartListening() {
        contentResolver.registerContentObserver(Settings.Global.getUriFor(KEY), false, observer)
        show()
    }

    override fun onStopListening() = contentResolver.unregisterContentObserver(observer)

    override fun onClick() {
        if (!granted(this)) return openApp()
        val turnOn = !on
        if (turnOn) Settings.Global.putInt(contentResolver, Settings.Global.ADB_ENABLED, 1)
        Settings.Global.putInt(contentResolver, KEY, if (turnOn) 1 else 0)
        // Android switches it straight back off without Wi-Fi.
        if (turnOn) Handler(Looper.getMainLooper()).postDelayed({
            if (!on) Toast.makeText(this, "Wi-Fi에 연결되어 있어야 켜집니다", Toast.LENGTH_SHORT).show()
            show()
        }, 800)
    }

    private fun show() {
        qsTile?.apply {
            state = if (on) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            updateTile()
        }
    }

    @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated")
    private fun openApp() {
        val intent = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE))
        else startActivityAndCollapse(intent)
    }

    companion object {
        private const val KEY = "adb_wifi_enabled"
        fun granted(context: Context) = context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED
        fun spec(context: Context) = "custom(${ComponentName(context, WirelessTile::class.java).flattenToShortString()})"
    }
}
