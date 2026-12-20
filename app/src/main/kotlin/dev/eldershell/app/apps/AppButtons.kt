package dev.eldershell.app.apps

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log

sealed interface AppTarget {
    data class Package(val name: String) : AppTarget
    data class Action(val action: String, val category: String? = null) : AppTarget
}

data class AppButton(val labelRes: Int, val target: AppTarget)

/** Label of an app button: a string resource (fixed entries) or plain text (apps added by the caregiver). */
sealed interface AppLabel {
    data class Res(val id: Int) : AppLabel
    data class Text(val value: String) : AppLabel
}

/**
 * [intent] is null when no app can handle the button; the button is then shown disabled.
 * [key] is unique and stable within a list: fixed entries use `res:<id>`, managed packages `pkg:<name>`.
 */
data class ResolvedAppButton(val label: AppLabel, val intent: Intent?, val key: String = keyOf(label)) {
    constructor(labelRes: Int, intent: Intent?) : this(AppLabel.Res(labelRes), intent)

    private companion object {
        fun keyOf(label: AppLabel) = when (label) {
            is AppLabel.Res -> "res:${label.id}"
            is AppLabel.Text -> "text:${label.value}"
        }
    }
}

/**
 * The intent an action button launches. `ACTION_MAIN` with a category (e.g. `CATEGORY_APP_GALLERY`) is a main
 * selector intent, as the platform documents for these categories: the category finds the app, and the app starts
 * as from the launcher.
 */
fun actionIntent(target: AppTarget.Action): Intent =
    if (target.action == Intent.ACTION_MAIN && target.category != null) {
        Intent.makeMainSelectorActivity(target.action, target.category)
    } else {
        Intent(target.action).apply { target.category?.let(::addCategory) }
    }

/**
 * [resolve] for each item on its own; an item whose lookup throws (a `PackageManager` failure, an app in the middle of
 * an update) becomes [fallback] instead, so one broken app can neither empty the list nor crash the home screen.
 * Only the exception class is logged. Never throws for an item.
 */
fun <T, R> resolveEach(items: List<T>, fallback: (T) -> R, resolve: (T) -> R): List<R> = items.map { item ->
    try {
        resolve(item)
    } catch (t: Throwable) {
        appsWarning("app button lookup failed (${t.javaClass.simpleName})")
        fallback(item)
    }
}

/** Logcat, never throwing (also in JVM tests, where `Log` is a stub). */
internal fun appsWarning(message: String) {
    try {
        Log.w("ElderShellApps", message)
    } catch (ignored: Throwable) {
    }
}

/** Blocking (`PackageManager`): call off the main thread. A lookup that fails gives a disabled button. */
fun resolveAppButtons(context: Context, buttons: List<AppButton>): List<ResolvedAppButton> =
    resolveEach(buttons, fallback = { ResolvedAppButton(it.labelRes, null) }) { button ->
        val pm = context.packageManager
        val intent = when (val t = button.target) {
            is AppTarget.Package -> pm.getLaunchIntentForPackage(t.name)
            // The same intent is resolved and launched, with the flag startActivity resolves with: the button is
            // enabled exactly when the launch can find an app.
            is AppTarget.Action -> actionIntent(t)
                .takeIf { pm.resolveActivity(it, PackageManager.MATCH_DEFAULT_ONLY) != null }
        }
        ResolvedAppButton(button.labelRes, intent?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
