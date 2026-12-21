package dev.eldershell.app.apps

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.Log
import dev.eldershell.app.Config
import dev.eldershell.app.policy.logWarning
import dev.eldershell.app.settings.DeviceSettings
import dev.eldershell.app.settings.settingsForCaller
import java.text.Collator
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference

/** An app the caregiver put on the Apps page. [label] is the label at the time it was added. */
data class ManagedApp(val packageName: String, val label: String)

/** A launchable app found on the device. */
data class InstalledApp(val packageName: String, val label: String)

// Pure list logic. The order of the list is the order on the Apps page: new entries go to the end.

private val PACKAGE_NAME = Regex("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)*")

/** Appends [app] unless its package is already in the list; existing entries never move. */
fun List<ManagedApp>.withAdded(app: ManagedApp): List<ManagedApp> =
    if (any { it.packageName == app.packageName }) this else this + app

fun List<ManagedApp>.without(packageName: String): List<ManagedApp> = filterNot { it.packageName == packageName }

/**
 * One entry per line: `package<TAB>label`. Tabs and line breaks in labels are replaced by spaces, so the format
 * cannot be broken by a label. A StringSet would lose the order.
 */
fun serializeManagedApps(apps: List<ManagedApp>): String =
    apps.joinToString("\n") { it.packageName + "\t" + it.label.replace(Regex("[\\t\\r\\n]"), " ") }

/** Never throws: lines that are not `package<TAB>label` with a valid package name are skipped, duplicates dropped. */
fun parseManagedApps(raw: String?): List<ManagedApp> {
    if (raw.isNullOrEmpty()) return emptyList()
    val result = LinkedHashMap<String, ManagedApp>()
    for (line in raw.split('\n')) {
        val pkg = line.substringBefore('\t').trim()
        if (!PACKAGE_NAME.matches(pkg)) continue
        val label = if (line.contains('\t')) line.substringAfter('\t').trim() else ""
        result.putIfAbsent(pkg, ManagedApp(pkg, label.ifEmpty { pkg }))
    }
    return result.values.toList()
}

/** Sorts by label with a German collator; ties by package name so the order is deterministic. */
fun sortedByGermanLabel(apps: List<InstalledApp>): List<InstalledApp> {
    val collator = Collator.getInstance(Locale.GERMAN)
    return apps.sortedWith(compareBy<InstalledApp, String>(collator) { it.label }.thenBy { it.packageName })
}

/** One row of "Manage apps":an installed launchable app, or a stored one that is not installed any more. */
data class ManageEntry(val packageName: String, val label: String, val installed: Boolean)

/**
 * The rows of "Manage apps": apps on the Apps page first, then the others, each group sorted by label with a
 * German collator (ties by package name). Stored apps that are not installed stay listed so that they can be removed.
 */
fun manageEntries(installed: List<InstalledApp>, managed: List<ManagedApp>): List<ManageEntry> {
    val installedPackages = installed.mapTo(HashSet()) { it.packageName }
    val onPage = managed.mapTo(HashSet()) { it.packageName }
    val all = installed.map { ManageEntry(it.packageName, it.label, true) } +
        managed.filter { it.packageName !in installedPackages }.map { ManageEntry(it.packageName, it.label, false) }
    val collator = Collator.getInstance(Locale.GERMAN)
    return all.sortedWith(
        compareBy<ManageEntry> { it.packageName !in onPage }
            .thenBy(collator) { it.label }
            .thenBy { it.packageName },
    )
}

/**
 * Ordered list of managed apps in SharedPreferences. Blocking (disk): call off the main thread when writing. [add] and
 * [remove] return the list as stored afterwards: if the write fails, the list as it was before.
 *
 * [load] serves the list as last committed, never a write in flight or a failed one: Android's SharedPreferences
 * changes its in-memory map before the disk write and keeps that change when the write fails. It does not wait for a
 * running write. Use one instance per file ([from]), since the committed list is kept per instance.
 */
class ManagedAppsStore(private val prefs: SharedPreferences) {
    // The list as last committed; null until the first read.
    private val committed = AtomicReference<List<ManagedApp>?>(null)

    // A failed write whose undo failed too: the in-memory map may hold the failed list. Settled before the next write.
    // Guarded by LOCK.
    private var unsettled = false

    /**
     * Never throws. A file that cannot be read (a value of the wrong type) gives an empty list, which is not kept:
     * the next [load] reads again, and the next [add] replaces the damaged value.
     */
    fun load(): List<ManagedApp> {
        committed.get()?.let { return it }
        // Before the first write no change can be in flight: update() sets the committed list before it writes.
        val read = try {
            parseManagedApps(prefs.getString(KEY, null))
        } catch (t: Throwable) {
            logWarning("managed apps: not readable (${t.javaClass.simpleName})")
            return emptyList()
        }
        return if (committed.compareAndSet(null, read)) read else committed.get() ?: read
    }

    fun add(app: ManagedApp): List<ManagedApp> = update { it.withAdded(app) }

    fun remove(packageName: String): List<ManagedApp> = update { it.without(packageName) }

    private fun update(change: (List<ManagedApp>) -> List<ManagedApp>): List<ManagedApp> = synchronized(LOCK) {
        val before = load()
        if (unsettled) {
            if (!commit(before)) {
                logWarning("managed apps: earlier failed write still not undone, change skipped")
                return@synchronized before
            }
            unsettled = false
        }
        val updated = change(before)
        if (commit(updated)) {
            committed.set(updated)
            updated
        } else {
            // Writing the old list back makes the in-memory map match the file again.
            unsettled = !commit(before)
            logWarning("managed apps: write failed, change ${if (unsettled) "not yet undone" else "undone"}")
            before
        }
    }

    private fun commit(apps: List<ManagedApp>): Boolean = try {
        prefs.edit().putString(KEY, serializeManagedApps(apps)).commit()
    } catch (e: Exception) {
        false
    }

    companion object {
        const val FILE = "managed_apps"
        private const val KEY = "apps"
        private val LOCK = Any()

        @Volatile private var shared: ManagedAppsStore? = null

        /** The process-wide store of the app's managed apps file. */
        fun from(context: Context): ManagedAppsStore = shared ?: synchronized(this) {
            shared ?: ManagedAppsStore(
                (context.applicationContext ?: context).getSharedPreferences(FILE, Context.MODE_PRIVATE),
            ).also { shared = it }
        }
    }
}

/** What the "Manage apps" screen needs, so that tests can inject a fake. All functions block: call off the main thread. */
interface ManagedAppsBackend {
    /**
     * Launchable apps without ElderShell and the home page's app (Signal unless another was chosen; listed while it is
     * on the Apps page too, so it can be turned off), sorted by label.
     */
    fun launchableApps(): List<InstalledApp>
    fun managed(): List<ManagedApp>
    fun add(app: ManagedApp): List<ManagedApp>
    fun remove(packageName: String): List<ManagedApp>

    /** The launcher icon of [packageName] drawn at [sizePx] square; null if the app or its icon is not there. */
    fun icon(packageName: String, sizePx: Int): Bitmap?
}

class SystemManagedAppsBackend(context: Context) : ManagedAppsBackend {
    private val context = context.applicationContext ?: context
    private val store = ManagedAppsStore.from(this.context)

    override fun launchableApps(): List<InstalledApp> {
        val home = settingsForCaller(context)?.homeApp ?: Config.SIGNAL_PACKAGE
        val apps = launchableApps(context)
        if (apps.none { it.packageName == home } || store.load().any { it.packageName == home }) return apps
        return apps.filter { it.packageName != home }
    }

    override fun managed() = store.load()

    override fun add(app: ManagedApp) = store.add(app)

    override fun remove(packageName: String) = store.remove(packageName)

    override fun icon(packageName: String, sizePx: Int): Bitmap? = try {
        val pm = context.packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(packageName)
        pm.queryIntentActivities(launcher, 0).firstOrNull()?.loadIcon(pm)?.let { drawable ->
            // Drawn at the displayed size, so only that many pixels stay in memory.
            Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888).also { bitmap ->
                val own = drawable.mutate()
                own.setBounds(0, 0, sizePx, sizePx)
                own.draw(Canvas(bitmap))
            }
        }
    } catch (e: Exception) {
        Log.w(TAG, "icon($packageName) failed (${e.javaClass.simpleName})")
        null
    }

    private companion object {
        const val TAG = "ElderShellApps"
    }
}

/**
 * Every app with a launcher entry except ElderShell, sorted by label. Blocking (`PackageManager`, the apps' labels):
 * call off the main thread. Throws if the list cannot be read.
 */
fun launchableApps(context: Context): List<InstalledApp> {
    val pm = context.packageManager
    val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    // One app whose label cannot be loaded (broken resources, in the middle of an update) is listed under its
    // package name; the others stay.
    val apps = resolveEach(
        pm.queryIntentActivities(query, 0),
        fallback = { InstalledApp(it.activityInfo.packageName, it.activityInfo.packageName) },
    ) {
        val name = it.activityInfo.packageName
        InstalledApp(name, it.loadLabel(pm).toString().ifBlank { name })
    }
        .distinctBy { it.packageName }
        .filter { it.packageName != context.packageName }
    return sortedByGermanLabel(apps)
}

/** Backend for previews and tests that do not care about managed apps. */
object NoManagedApps : ManagedAppsBackend {
    override fun launchableApps() = emptyList<InstalledApp>()
    override fun managed() = emptyList<ManagedApp>()
    override fun add(app: ManagedApp) = emptyList<ManagedApp>()
    override fun remove(packageName: String) = emptyList<ManagedApp>()
    override fun icon(packageName: String, sizePx: Int): Bitmap? = null
}

/**
 * One button per entry, in list order. An app that is not installed any more, or whose lookup fails, stays as a
 * disabled button with its stored label, so that the buttons below it do not move; an app whose label cannot be
 * loaded keeps its stored label. Blocking (`PackageManager`, the app's resources): call off the main thread.
 */
fun resolveManagedApps(context: Context, apps: List<ManagedApp>): List<ResolvedAppButton> =
    resolveEach(apps, fallback = ::storedButton) { app ->
        val pm = context.packageManager
        val intent = pm.getLaunchIntentForPackage(app.packageName)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        // The launcher activity's label, the same one "Manage apps" lists.
        val label = try {
            intent?.let { pm.resolveActivity(it, 0)?.loadLabel(pm)?.toString() }
        } catch (t: Throwable) {
            appsWarning("label of a managed app not loaded (${t.javaClass.simpleName})")
            null
        }?.takeIf { it.isNotBlank() } ?: app.label
        ResolvedAppButton(AppLabel.Text(label), intent, key = "pkg:${app.packageName}")
    }

/**
 * The home page's app button for [settings]: the fixed default button (Signal) or the chosen app with its own label,
 * which falls back to the name stored when it was chosen (a disabled button if the app is missing, as for a missing
 * Signal). Blocking (`PackageManager`): one lookup, cheap enough for the first frame. Never throws.
 */
fun resolveHomeAppButton(context: Context, settings: DeviceSettings): ResolvedAppButton =
    if (settings.homeAppIsDefault) {
        resolveAppButtons(context, listOf(Config.HOME_APP_BUTTON)).single()
    } else {
        val app = ManagedApp(settings.homeAppPackage, settings.homeAppName.ifEmpty { settings.homeAppPackage })
        resolveManagedApps(context, listOf(app)).single()
    }

/** A disabled button with the label stored when the app was added. */
private fun storedButton(app: ManagedApp) =
    ResolvedAppButton(AppLabel.Text(app.label), null, key = "pkg:${app.packageName}")
