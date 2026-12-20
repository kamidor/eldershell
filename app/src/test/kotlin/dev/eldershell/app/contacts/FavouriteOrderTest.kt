package dev.eldershell.app.contacts

import org.junit.Assert.assertEquals
import org.junit.Test

class FavouriteOrderTest {
    private val anna = Contact(1, "Anna", "1", "0r1-anna")
    private val bernd = Contact(2, "Bernd", "2", "0r2-bernd")
    private val clara = Contact(3, "Clara", "3", "0r3-clara")
    private val dora = Contact(4, "Dora", "4", "0r4-dora")
    private val everyone = listOf(anna, bernd, clara, dora)

    private fun keys(vararg contacts: Contact) = contacts.map { it.favouriteKey() }

    private fun names(result: ArrangedFavourites) = result.contacts.map { it.name }

    /** The usual case: every contact could be read, [favourites] are the starred ones. */
    private fun arrange(stored: List<FavouriteKey>, vararg favourites: Contact, all: List<Contact> = everyone) =
        arrangeFavourites(stored, favourites.toList(), all)

    @Test
    fun withNothingStoredTheInputOrderIsShownAndStored() {
        val result = arrange(emptyList(), anna, bernd, clara)
        assertEquals(listOf("Anna", "Bernd", "Clara"), names(result))
        assertEquals(keys(anna, bernd, clara), result.order)
    }

    @Test
    fun storedOrderIsKeptAndNewContactIsAppendedAlthoughItSortsFirst() {
        val result = arrange(keys(clara, bernd), anna, bernd, clara)
        assertEquals(listOf("Clara", "Bernd", "Anna"), names(result))
        assertEquals(keys(clara, bernd, anna), result.order)
    }

    @Test
    fun severalNewContactsAreAppendedInInputOrder() {
        // The function does not sort: new favourites keep the order they come in. The repository delivers
        // favourites sorted by name, which is why several new ones end up alphabetical among each other.
        val result = arrange(keys(dora), dora, clara, anna)
        assertEquals(listOf("Dora", "Clara", "Anna"), names(result))
    }

    @Test
    fun unstarredContactIsDroppedAndTheGapCloses() {
        val result = arrange(keys(clara, anna, bernd), bernd, clara)
        assertEquals(listOf("Clara", "Bernd"), names(result))
        assertEquals(keys(clara, bernd), result.order)
    }

    @Test
    fun restarredContactCountsAsNew() {
        val unstarred = arrange(keys(anna, bernd, clara), bernd, clara)
        val restarred = arrange(unstarred.order, anna, bernd, clara)
        assertEquals(listOf("Bernd", "Clara", "Anna"), names(restarred))
    }

    @Test
    fun missingContactKeepsItsSlotAsHiddenPlaceholder() {
        // Anna is in neither list (deleted, or not read during a sync): hidden, but her slot stays.
        val result = arrangeFavourites(keys(anna, bernd, clara), listOf(bernd, clara), listOf(bernd, clara))
        assertEquals(listOf("Bernd", "Clara"), names(result))
        assertEquals(keys(anna, bernd, clara), result.order)
    }

    @Test
    fun placeholderIsTakenAgainWhenTheContactComesBack() {
        val missing = arrangeFavourites(keys(anna, bernd), listOf(bernd), listOf(bernd))
        val newOne = arrange(missing.order, bernd, clara, all = listOf(bernd, clara))
        assertEquals(keys(anna, bernd, clara), newOne.order)
        val back = arrange(newOne.order, anna, bernd, clara)
        assertEquals(listOf("Anna", "Bernd", "Clara"), names(back))
    }

    @Test
    fun emptyReadKeepsTheWholeOrder() {
        val empty = arrangeFavourites(keys(clara, anna, bernd), emptyList(), emptyList())
        assertEquals(emptyList<Contact>(), empty.contacts)
        assertEquals(keys(clara, anna, bernd), empty.order)
        assertEquals(listOf("Clara", "Anna", "Bernd"), names(arrange(empty.order, anna, bernd, clara)))
    }

    @Test
    fun hiddenPlaceholdersAreBoundedAndTheFirstOnesGo() {
        val gone = (100L..104L).map { FavouriteKey(it, "0r$it-x") }
        val result = arrangeFavourites(gone + keys(anna), listOf(anna), listOf(anna), maxHidden = 3)
        assertEquals(gone.drop(2) + keys(anna), result.order)
        assertEquals(listOf("Anna"), names(result))
    }

    @Test
    fun defaultBoundIsFiftyHiddenEntries() {
        val gone = (100L..160L).map { FavouriteKey(it, null) }
        val result = arrangeFavourites(gone, listOf(anna), listOf(anna))
        assertEquals(MAX_HIDDEN_FAVOURITE_ENTRIES + 1, result.order.size)
        assertEquals(gone.takeLast(MAX_HIDDEN_FAVOURITE_ENTRIES) + keys(anna), result.order)
    }

    @Test
    fun renameKeepsThePlaceEvenWhenTheLookupKeyChanges() {
        // Local contacts: the lookup key contains the name, the id and the raw contact stay.
        val renamed = anna.copy(name = "Zora", lookupKey = "0r1-zora")
        val result = arrange(keys(anna, bernd), bernd, renamed, all = listOf(bernd, renamed))
        assertEquals(listOf("Zora", "Bernd"), names(result))
        assertEquals(keys(renamed, bernd), result.order)
    }

    @Test
    fun renameWithSameLookupKeyKeepsThePlace() {
        val renamed = anna.copy(name = "Zora", number = "99")
        val result = arrange(keys(anna, bernd), bernd, renamed, all = listOf(bernd, renamed))
        assertEquals(listOf("Zora", "Bernd"), names(result))
    }

    @Test
    fun newIdWithSameLookupKeyKeepsThePlace() {
        // Re-aggregation or an account sync can give the contact a new id; the lookup key stays.
        val moved = anna.copy(id = 17)
        val result = arrange(keys(anna, bernd), bernd, moved, all = listOf(bernd, moved))
        assertEquals(listOf("Anna", "Bernd"), names(result))
        assertEquals(keys(moved, bernd), result.order)
    }

    @Test
    fun sharedSegmentKeepsThePlaceWhenContactsAreJoined() {
        // Anna's raw contact was joined with another one: new id, compound lookup key.
        val joined = anna.copy(id = 30, lookupKey = "0r9-extra.0r1-anna")
        val result = arrange(keys(bernd, anna), joined, bernd, all = listOf(joined, bernd))
        assertEquals(listOf("Bernd", "Anna"), names(result))
        assertEquals(keys(bernd, joined), result.order)
    }

    @Test
    fun exactMatchWinsOverSegmentMatchAndNoContactTakesTwoSlots() {
        val p = FavouriteKey(1, "0r1-a")
        val q = FavouriteKey(2, "0r1-a.0r2-b")
        val exactForQ = Contact(50, "Q", "50", "0r1-a.0r2-b")
        val segmentForP = Contact(51, "P", "51", "0r1-a.0r3-c")
        // Both contacts share a segment with both entries. Taken in slot order by segment, P would get exactForQ.
        val result = arrangeFavourites(listOf(p, q), listOf(exactForQ, segmentForP), listOf(exactForQ, segmentForP))
        assertEquals(listOf("P", "Q"), names(result))
        assertEquals(keys(segmentForP, exactForQ), result.order)
    }

    @Test
    fun lookupKeyMatchWinsOverIdMatch() {
        // Anna got a new id; another contact without a lookup key now has her old id. Matched by id first, it would
        // take Anna's slot.
        val annaNew = anna.copy(id = 20)
        val other = Contact(1, "Other", "9", null)
        val result = arrange(keys(anna, bernd), other, annaNew, bernd, all = listOf(other, annaNew, bernd))
        assertEquals(listOf("Anna", "Bernd", "Other"), names(result))
    }

    @Test
    fun reusedIdOfAnotherContactDoesNotTakeTheSlot() {
        // Anna was deleted (placeholder); a new contact with another raw contact got her id.
        val stranger = Contact(1, "Emil", "5", "0r7-emil")
        val result = arrange(keys(anna, bernd), bernd, stranger, all = listOf(bernd, stranger))
        assertEquals(listOf("Bernd", "Emil"), names(result))
        assertEquals(keys(anna, bernd, stranger), result.order)
    }

    @Test
    fun idMatchForDisjointAccountKeysIsRefused() {
        val stored = FavouriteKey(5, "1234i-source-a")
        val stranger = Contact(5, "Emil", "5", "1234i-source-b")
        val result = arrangeFavourites(listOf(stored), listOf(stranger), listOf(stranger))
        assertEquals(listOf(stored, stranger.favouriteKey()), result.order)
    }

    @Test
    fun contactWithoutLookupKeyIsMatchedById() {
        val plain = Contact(5, "Emil", "5")
        val result = arrange(listOf(FavouriteKey(5, null), anna.favouriteKey()), anna, plain, all = listOf(anna, plain))
        assertEquals(listOf("Emil", "Anna"), names(result))
        assertEquals(listOf(FavouriteKey(5, null), anna.favouriteKey()), result.order)
    }

    @Test
    fun emptyListsGiveEmptyResult() {
        assertEquals(
            ArrangedFavourites(emptyList(), emptyList()),
            arrangeFavourites(emptyList(), emptyList(), emptyList()),
        )
        // Everyone in the address book, nobody starred: the order is forgotten.
        assertEquals(ArrangedFavourites(emptyList(), emptyList()), arrange(keys(anna, bernd)))
    }

    @Test
    fun duplicatesInTheInputAppearOnce() {
        val result = arrangeFavourites(
            keys(bernd, bernd, anna, bernd),
            listOf(anna, bernd, anna, clara, clara),
            listOf(anna, anna, bernd, clara, dora, dora),
        )
        assertEquals(listOf("Bernd", "Anna", "Clara"), names(result))
        assertEquals(keys(bernd, anna, clara), result.order)
    }

    @Test
    fun serializationRoundTrips() {
        val order = listOf(
            FavouriteKey(1, "0r1-2A44"),
            FavouriteKey(2, null),
            FavouriteKey(3, "odd\tkey\nwith%0A\rbreaks"),
        )
        assertEquals(order, parseFavouriteOrder(serializeFavouriteOrder(order)))
    }

    @Test
    fun unparseableLinesAreSkipped() {
        assertEquals(emptyList<FavouriteKey>(), parseFavouriteOrder(null))
        assertEquals(emptyList<FavouriteKey>(), parseFavouriteOrder(""))
        assertEquals(emptyList<FavouriteKey>(), parseFavouriteOrder("garbage\n\n\tx"))
        assertEquals(
            listOf(FavouriteKey(7, "k"), FavouriteKey(8, null)),
            parseFavouriteOrder("x\t1\n7\tk\n8\n9999999999999999999999\tz"),
        )
    }

    @Test
    fun unparseableContentGivesTheInputOrder() {
        val result = arrange(parseFavouriteOrder("\u0000junk"), anna, bernd)
        assertEquals(keys(anna, bernd), result.order)
    }
}
