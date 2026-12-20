package dev.eldershell.app.contacts

import android.content.Context
import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** The real SharedPreferences-backed store, in its own file so the app's stored order is not touched. */
@RunWith(AndroidJUnit4::class)
class FavouriteOrderStoreTest {
    private val prefs = InstrumentationRegistry.getInstrumentation().targetContext
        .getSharedPreferences(FILE, Context.MODE_PRIVATE)

    private val anna = Contact(1, "Anna", "1", "0r1-anna")
    private val bernd = Contact(2, "Bernd", "2", "0r2-bernd")
    private val clara = Contact(3, "Clara", "3", "0r3-clara")
    private val everyone = listOf(anna, bernd, clara)

    @Before
    @After
    fun clean() {
        prefs.edit().clear().commit()
    }

    private fun arrange(store: FavouriteOrderStore, vararg favourites: Contact) =
        runBlocking { store.arrange(favourites.toList(), everyone) }

    @Test
    fun firstRunStoresTheInputOrder() {
        assertEquals(listOf(anna, bernd), arrange(FavouriteOrderStore(prefs), anna, bernd))
        assertEquals(listOf(anna.favouriteKey(), bernd.favouriteKey()), FavouriteOrderStore(prefs).load())
    }

    @Test
    fun orderSurvivesANewStoreInstance() {
        assertEquals(listOf(bernd, clara), arrange(FavouriteOrderStore(prefs), bernd, clara))
        assertEquals(listOf(bernd, clara, anna), arrange(FavouriteOrderStore(prefs), anna, bernd, clara))
        // Clara is unstarred: the gap closes and Anna moves up behind Bernd.
        assertEquals(listOf(bernd, anna), arrange(FavouriteOrderStore(prefs), anna, bernd))
        assertEquals(listOf(bernd.favouriteKey(), anna.favouriteKey()), FavouriteOrderStore(prefs).load())
    }

    @Test
    fun valueOfWrongTypeCountsAsEmptyAndIsReplaced() {
        prefs.edit().putInt("order", 42).commit()
        val store = FavouriteOrderStore(prefs)
        assertEquals(emptyList<FavouriteKey>(), store.load())
        assertEquals(listOf(anna, bernd), arrange(store, anna, bernd))
        assertEquals(listOf(anna.favouriteKey(), bernd.favouriteKey()), store.load())
    }

    @Test
    fun corruptContentIsReplacedByTheInputOrder() {
        prefs.edit().putString("order", "\u0000junk\n%%%\tx\n-\t").commit()
        val store = FavouriteOrderStore(prefs)
        assertEquals(listOf(anna, bernd), arrange(store, anna, bernd))
        assertEquals("1\t0r1-anna\n2\t0r2-bernd", prefs.getString("order", null))
    }

    @Test
    fun prefsAreOpenedLazilyOffTheMainThread() {
        var opened = 0
        var openedOnMain = false
        val store = FavouriteOrderStore {
            opened++
            openedOnMain = Looper.myLooper() == Looper.getMainLooper()
            prefs
        }
        assertEquals(0, opened)
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            runBlocking { store.arrange(listOf(anna), everyone) }
        }
        assertEquals(1, opened)
        assertFalse(openedOnMain)
        assertEquals(listOf(anna.favouriteKey()), store.load())
    }

    @Test
    fun callerCancelledDuringTheLoadDoesNotWrite() {
        arrange(FavouriteOrderStore(prefs), anna, bernd)
        lateinit var caller: Job
        // Opening the file happens inside the load; cancelling there is a reload that superseded this one.
        val store = FavouriteOrderStore {
            caller.cancel()
            prefs
        }
        runBlocking {
            caller = launch(start = CoroutineStart.LAZY) { store.arrange(listOf(anna, bernd, clara), everyone) }
            caller.start()
            caller.join()
        }
        assertTrue(caller.isCancelled)
        assertEquals(listOf(anna.favouriteKey(), bernd.favouriteKey()), FavouriteOrderStore(prefs).load())
    }

    private companion object {
        const val FILE = "favourite_order_store_test"
    }
}
