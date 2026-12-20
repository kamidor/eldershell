package dev.eldershell.app.ui

import androidx.compose.runtime.saveable.Saver

sealed interface Screen {
    val key: String

    /**
     * Behind the PIN, the PIN screen itself included: reported to the activity as the admin area, left when the app
     * goes to the background, and never restored after process death or a recreation. Every screen states it, so a
     * new one does not compile without the decision.
     */
    val isAdminArea: Boolean

    data object Home : Screen {
        override val key = "home"
        override val isAdminArea = false
    }

    data object AllContacts : Screen {
        override val key = "all"
        override val isAdminArea = false
    }

    data object Apps : Screen {
        override val key = "apps"
        override val isAdminArea = false
    }

    data object DialPad : Screen {
        override val key = "dial"
        override val isAdminArea = false
    }

    data object Pin : Screen {
        override val key = "pin"
        override val isAdminArea = true
    }

    data object Admin : Screen {
        override val key = "admin"
        override val isAdminArea = true
    }

    data object ManageApps : Screen {
        override val key = "manage_apps"
        override val isAdminArea = true
    }

    companion object {
        // The screens outside the admin area; the admin area must never come back after process death or a
        // recreation. ScreenSaverTest checks that this is exactly the screens with isAdminArea false.
        private val restorable = listOf(Home, AllContacts, Apps, DialPad)
        val Saver = Saver<Screen, String>(
            save = { it.key },
            restore = { key -> restorable.firstOrNull { it.key == key && !it.isAdminArea } ?: Home },
        )
    }
}
