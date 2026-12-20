package dev.eldershell.app.contacts

/**
 * [lookupKey] is `ContactsContract.Contacts.LOOKUP_KEY`; null when unknown. [number] is the number a tap calls;
 * [numbers] are all numbers of the contact that the app shows (empty when only [number] is known).
 */
data class Contact(
    val id: Long,
    val name: String,
    val number: String,
    val lookupKey: String? = null,
    val numbers: List<String> = emptyList(),
)

/** Every known number of the contact, [Contact.number] included. */
fun Contact.allNumbers(): List<String> = if (number in numbers) numbers else listOf(number) + numbers
