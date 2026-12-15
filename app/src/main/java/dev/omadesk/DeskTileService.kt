package dev.omadesk

import dev.omadesk.wm.*

import dev.omadesk.adb.Adb
import dev.omadesk.config.Prefs
import dev.omadesk.config.Sys

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import dev.omadesk.shell.ShellClient

/** Quick Settings tile to toggle Omadesk's accessibility service or jump into setup. */
class DeskTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        Prefs.init(this)
        updateTileState()
    }

    override fun onClick() {
        super.onClick()
        Prefs.init(this)
        if (!Sys.canWrite(this)) {
            val intent = Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (Build.VERSION.SDK_INT >= 34) {
                startActivityAndCollapse(
                    PendingIntent.getActivity(
                        this,
                        0,
                        intent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                    ),
                )
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(intent)
            }
            return
        }

        if (Sys.serviceOn(this) || DeskService.instance != null) {
            Sys.disableService(this)
            qsTile?.let { tile ->
                tile.state = Tile.STATE_INACTIVE
                tile.subtitle = "Paused (a11y off)"
                tile.updateTile()
            }
        } else {
            Sys.enableService(this)
            qsTile?.let { tile ->
                tile.state = Tile.STATE_ACTIVE
                tile.subtitle = "Starting…"
                tile.updateTile()
            }
            if (Sys.monitor(this) != null && !ShellClient.connected) {
                Adb.start(this, quiet = true)
            }
        }
    }

    private fun updateTileState() {
        val active = DeskService.instance != null || Sys.serviceOn(this)
        qsTile?.let { tile ->
            when {
                !Sys.canWrite(this) -> {
                    tile.state = Tile.STATE_INACTIVE
                    tile.subtitle = "Open setup"
                }
                !active -> {
                    tile.state = Tile.STATE_INACTIVE
                    tile.subtitle = "Paused (a11y off)"
                }
                DeskService.instance != null -> {
                    tile.state = Tile.STATE_ACTIVE
                    tile.subtitle = when {
                        Sys.monitor(this) != null -> "Docked"
                        ShellClient.connected -> "On · Helper"
                        else -> "On"
                    }
                }
                else -> {
                    tile.state = Tile.STATE_ACTIVE
                    tile.subtitle = "Starting…"
                }
            }
            tile.updateTile()
        }
    }
}
