package app.winters.octo.ui.settings

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri

object BrowserChoice {
    const val GITHUB_APP = "com.github.android"
    private const val SYSTEM_RESOLVER = "android"

    // The question put to the phone: who opens an https page.
    internal fun probe(): Intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://")).addCategory(Intent.CATEGORY_BROWSABLE)

    private fun isBrowser(pkg: String?): Boolean = !pkg.isNullOrEmpty() && pkg != GITHUB_APP && pkg != SYSTEM_RESOLVER

    private fun defaultPackage(manager: PackageManager): String? = try {
        manager.resolveActivity(probe(), PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
    } catch (e: ActivityNotFoundException) {
        null
    }

    private fun firstOther(manager: PackageManager): String? = try {
        manager.queryIntentActivities(probe(), PackageManager.MATCH_DEFAULT_ONLY)
            .mapNotNull { it.activityInfo?.packageName }
            .firstOrNull { isBrowser(it) }
    } catch (e: ActivityNotFoundException) {
        null
    }

    // The intent that opens `url`: aimed at the default browser's package, else
    // at the first other browser listed, else the plain VIEW intent.
    fun intentFor(context: Context, url: String): Intent {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val manager = context.packageManager
        val chosen = defaultPackage(manager)?.takeIf(::isBrowser) ?: firstOther(manager)
        return if (chosen != null) intent.setPackage(chosen) else intent
    }
}
