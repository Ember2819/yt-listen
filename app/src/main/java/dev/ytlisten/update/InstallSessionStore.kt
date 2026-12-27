package dev.ytlisten.update

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.util.Log
import androidx.core.content.edit

/** Device-local state for a single PackageInstaller session. Never persist arbitrary intents or extras. */
internal class InstallSessionStore(private val app: Context) {
    private val prefs = app.getSharedPreferences("update-installer", Context.MODE_PRIVATE)

    fun sessionId(): Int? = prefs.getInt("session", -1).takeUnless { it == -1 }

    // The KTX edit block discards commit()'s result. Don't start an install if persistence failed.
    @SuppressLint("UseKtx")
    fun save(id: Int?): Boolean {
        val edit = prefs.edit().clear()
        if (id != null) edit.putInt("session", id)
        return edit.commit().also { if (!it) Log.w("UpdateInstaller", "Couldn't save installer session $id") }
    }

    /**
     * Android's standard confirmation names the installer package and the session. An OEM request
     * with additional data still works in memory but cannot safely be reconstructed from these fields.
     */
    fun saveRequest(id: Int, request: Intent?) {
        val standard = request?.takeIf {
            it.action != null && it.`package` != null && it.component == null && it.selector == null &&
                it.data == null && it.type == null && it.clipData == null && it.categories.isNullOrEmpty() &&
                it.extras?.size() == 1 && it.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1) == id
        }
        prefs.edit(commit = true) {
            putString("action", standard?.action)
            putString("installer", standard?.`package`)
            if (standard == null) remove("flags") else putInt("flags", standard.flags)
        }
    }

    fun readRequest(id: Int): Intent? {
        val action = prefs.getString("action", null) ?: return null
        val installer = prefs.getString("installer", null) ?: return null
        // A session may have been completed or removed by Android while Listen was gone.
        if (app.packageManager.packageInstaller.mySessions.none { it.sessionId == id && it.appPackageName == app.packageName }) {
            save(null)
            return null
        }
        return Intent(action).setPackage(installer).setFlags(prefs.getInt("flags", 0))
            .putExtra(PackageInstaller.EXTRA_SESSION_ID, id)
    }
}
