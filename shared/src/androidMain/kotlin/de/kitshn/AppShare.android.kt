package de.kitshn

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import co.touchlab.kermit.Logger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Must match the provider authority in androidApp's AndroidManifest.xml. */
private const val SHARE_AUTHORITY_SUFFIX = ".dateien"

@Composable
actual fun appShareHandler(): (() -> Unit)? {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    return {
        scope.launch {
            try {
                val intent = withContext(Dispatchers.IO) { createAppShareIntent(context) }
                context.startActivity(intent)
            } catch(e: Exception) {
                Logger.e("AppShare", e) { "sharing the app failed" }
            }
        }
    }
}

/** Copies the installed APK into the cache and builds a share intent for it. */
private fun createAppShareIntent(context: Context): Intent {
    val packageInfo = context.packageManager.getPackageInfo(context.packageName, 0)
    val label = context.applicationInfo.loadLabel(context.packageManager).toString()
    val fileName = "${label.replace(Regex("[^A-Za-z0-9+_-]"), "")}-${packageInfo.versionName}.apk"

    val dir = File(context.cacheDir, "teilen").apply {
        mkdirs()
        listFiles()?.forEach { it.delete() }
    }
    val file = File(dir, fileName)
    File(context.applicationInfo.sourceDir).copyTo(file, overwrite = true)

    val uri = FileProvider.getUriForFile(context, context.packageName + SHARE_AUTHORITY_SUFFIX, file)

    val send = Intent(Intent.ACTION_SEND)
        .setType("application/vnd.android.package-archive")
        .putExtra(Intent.EXTRA_STREAM, uri)
        .putExtra(
            Intent.EXTRA_TEXT,
            "$label ${packageInfo.versionName} – Rezepte aus unserem Tandoor. " +
                    "Datei antippen und installieren (einmalig „Unbekannte Apps installieren“ erlauben)."
        )
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)

    return Intent.createChooser(send, label).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}
