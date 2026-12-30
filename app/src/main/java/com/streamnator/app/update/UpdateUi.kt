package com.streamnator.app.update

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.util.Log
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.streamnator.app.sync.Sync
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID

class UpdateUi(private val activity: AppCompatActivity, private val status: TextView? = null) {
    private val prefs by lazy { activity.getSharedPreferences("updates", Context.MODE_PRIVATE) }
    private val directory get() = File(activity.cacheDir, "updates")
    private val pending get() = File(directory, "nova-update.apk")
    private var busy = false
    private val permission = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (activity.packageManager.canRequestPackageInstalls()) {
            installPending()
        } else {
            show("Android did not allow this app to install updates.")
        }
    }

    fun checkAutomatically() {
        if (autoChecked || !prefs.getBoolean("auto_check", true) || Sync.user.isBlank() || Sync.password.isBlank()) return
        autoChecked = true
        check(false)
    }

    fun check(manual: Boolean = true) {
        if (busy) {
            if (manual) show("An update operation is already running.")
            return
        }
        val client = try {
            KoofrUpdates(Sync.url, Sync.user, Sync.password)
        } catch (error: UpdateException) {
            if (manual) show(error.message.orEmpty())
            return
        }
        busy = true
        if (manual) show("Checking for updates…")
        activity.lifecycleScope.launch {
            try {
                val artifact = withContext(Dispatchers.IO) { client.manifest() }
                if (artifact.versionCode <= installedVersion()) {
                    if (manual) show("You are using the latest version.")
                } else if (!activity.isFinishing) {
                    AlertDialog.Builder(activity).setTitle("Update available")
                        .setMessage("Install NovaIPTV ${artifact.version} from your Koofr account?\n\nOnly install files you trust.")
                        .setPositiveButton("Download") { _, _ -> download(client, artifact) }
                        .setNegativeButton("Cancel", null).show()
                }
            } catch (error: UpdateException) {
                if (manual) show(error.message.orEmpty())
                else Log.w("NovaIPTV", "Koofr update check failed.")
            } catch (_: PackageManager.NameNotFoundException) {
                if (manual) show("Could not verify the installed app.")
                else Log.w("NovaIPTV", "Could not verify the installed app.")
            } finally {
                busy = false
            }
        }
    }

    private fun download(client: KoofrUpdates, artifact: UpdateArtifact) {
        if (busy) return
        busy = true
        show("Downloading update…")
        activity.lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    if (!directory.exists() && !directory.mkdirs()) throw UpdateException("Could not create update storage.")
                    val temporary = File(directory, "download-${UUID.randomUUID()}.apk")
                    try {
                        client.download(artifact, temporary)
                        verifyApk(temporary, artifact)
                        Files.move(temporary.toPath(), pending.toPath(),
                            StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                    } catch (_: IOException) {
                        throw UpdateException("Could not save the update.")
                    } finally {
                        if (temporary.exists() && !temporary.delete()) {
                            Log.w("NovaIPTV", "Could not remove a temporary update file.")
                        }
                    }
                }
                if (!prefs.edit().putString("version", artifact.version)
                        .putLong("code", artifact.versionCode).putLong("size", artifact.size)
                        .putString("sha256", artifact.sha256).commit()) {
                    throw UpdateException("Could not save the update installation state.")
                }
                if (activity.packageManager.canRequestPackageInstalls()) {
                    installPending()
                } else {
                    show("Allow NovaIPTV to install updates, then return to the app.")
                    try {
                        permission.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)
                            .setData(Uri.parse("package:${activity.packageName}")))
                    } catch (_: ActivityNotFoundException) {
                        show("Android could not open the installation permission screen.")
                    } catch (_: SecurityException) {
                        show("Android blocked the installation permission screen.")
                    }
                }
            } catch (error: UpdateException) {
                show(error.message.orEmpty())
            } finally {
                busy = false
            }
        }
    }

    private fun installPending() {
        val artifact = UpdateArtifact(prefs.getString("version", "").orEmpty(),
            prefs.getLong("code", 0), "nova-update.apk", prefs.getLong("size", 0),
            prefs.getString("sha256", "").orEmpty())
        activity.lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) { verifyApk(pending, artifact) }
                val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.updates", pending)
                val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                try {
                    activity.startActivity(intent)
                } catch (_: ActivityNotFoundException) {
                    show("Android could not open the package installer.")
                } catch (_: SecurityException) {
                    show("Android blocked the package installer.")
                }
            } catch (error: UpdateException) {
                show(error.message.orEmpty())
            } catch (_: IllegalArgumentException) {
                show("Android could not share the downloaded update.")
            }
        }
    }

    private fun installedVersion(): Long =
        activity.packageManager.getPackageInfo(activity.packageName, 0).longVersionCode

    private fun verifyApk(file: File, artifact: UpdateArtifact) {
        try {
            if (!file.isFile || file.length() != artifact.size || artifact.size <= 0) {
                throw UpdateException("The update file has an unexpected size.")
            }
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(1024 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                }
            }
            if (digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) } != artifact.sha256) {
                throw UpdateException("The update file failed its integrity check.")
            }
            val manager = activity.packageManager
            val archive = manager.getPackageArchiveInfo(file.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES)
                ?: throw UpdateException("The downloaded file is not a valid Android app.")
            val installed = manager.getPackageInfo(activity.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            if (archive.packageName != activity.packageName || archive.longVersionCode != artifact.versionCode
                || archive.longVersionCode <= installed.longVersionCode) {
                throw UpdateException("The update has the wrong app identity or version.")
            }
            val expected = installed.signingInfo?.apkContentsSigners?.toList()
                ?: throw UpdateException("Could not read the installed app signature.")
            val actual = archive.signingInfo?.apkContentsSigners?.toList()
                ?: throw UpdateException("The update is not signed.")
            if (expected.isEmpty() || actual.size != expected.size || actual.any { it !in expected }) {
                throw UpdateException("The update was signed with a different key.")
            }
        } catch (_: IOException) {
            throw UpdateException("Could not read the downloaded update.")
        } catch (_: PackageManager.NameNotFoundException) {
            throw UpdateException("Could not verify the installed app.")
        }
    }

    private fun show(message: String) {
        if (status != null) status.text = message
        else Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
    }

    companion object {
        private var autoChecked = false
        fun autoEnabled(context: Context): Boolean =
            context.getSharedPreferences("updates", Context.MODE_PRIVATE).getBoolean("auto_check", true)
        fun setAutoEnabled(context: Context, enabled: Boolean) {
            context.getSharedPreferences("updates", Context.MODE_PRIVATE).edit().putBoolean("auto_check", enabled).apply()
        }
    }
}
