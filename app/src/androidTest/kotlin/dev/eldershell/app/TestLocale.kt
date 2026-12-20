package dev.eldershell.app

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.content.res.Resources
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.test.platform.app.InstrumentationRegistry
import java.util.Locale

/** The app's resources in the language [tag], whatever the device language. */
fun localizedContext(tag: String): Context {
    val base = InstrumentationRegistry.getInstrumentation().targetContext
    val config = Configuration(base.resources.configuration).apply { setLocale(Locale.forLanguageTag(tag)) }
    return base.createConfigurationContext(config)
}

/**
 * Runs [content] with the app's texts in the language [tag]: string resources, `R.string.locale_tag` (dates,
 * weekdays) and the locale's 12/24-hour default all follow it. Everything else of the context stays as it is.
 */
@Composable
fun InLocale(tag: String, content: @Composable () -> Unit) {
    val base = LocalContext.current
    val baseConfig = LocalConfiguration.current
    val wrapped = remember(base, baseConfig, tag) {
        val config = Configuration(baseConfig).apply { setLocale(Locale.forLanguageTag(tag)) }
        val resources = base.createConfigurationContext(config).resources
        object : ContextWrapper(base) {
            override fun getResources(): Resources = resources
        }
    }
    CompositionLocalProvider(
        LocalContext provides wrapped,
        LocalConfiguration provides wrapped.resources.configuration,
    ) {
        content()
    }
}
