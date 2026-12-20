package dev.eldershell.app.contacts

import dev.eldershell.app.call.normalizeNumber

data class PhoneNumber(val number: String, val isDefault: Boolean, val isMobile: Boolean)

/** Default (super-primary) number, else the first mobile, else the first. Entries without any digit are ignored. */
fun pickNumber(numbers: List<PhoneNumber>): String? {
    val usable = numbers.filter { normalizeNumber(it.number).any { c -> c.isDigit() } }
    val chosen = usable.firstOrNull { it.isDefault }
        ?: usable.firstOrNull { it.isMobile }
        ?: usable.firstOrNull()
    return chosen?.number?.trim()
}
