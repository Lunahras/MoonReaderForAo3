package com.moonreader.app.ui

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import com.moonreader.app.MainActivity

/**
 * Opens a link in a real web browser – never in MoonReader itself, even when MoonReader is set to
 * open AO3 links (otherwise an AO3 page MoonReader can't show would bounce straight back).
 */
fun openInBrowser(context: Context, url: String) {
    val uri = Uri.parse(url)
    val view = Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    // the default browser, found by asking who opens an ordinary website
    val probe = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")).addCategory(Intent.CATEGORY_BROWSABLE)
    val browser = context.packageManager.resolveActivity(probe, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
    try {
        if (browser != null && browser != "android" && browser != context.packageName) {
            context.startActivity(Intent(view).setPackage(browser))
            return
        }
    } catch (_: ActivityNotFoundException) {
    }
    val chooser = Intent.createChooser(view, null)
        .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(ComponentName(context, MainActivity::class.java)))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    context.startActivity(chooser)
}
