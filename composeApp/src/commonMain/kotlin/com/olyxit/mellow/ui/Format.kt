package com.olyxit.mellow.ui

import kotlin.math.abs
import kotlin.math.round
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.daysUntil
import kotlinx.datetime.plus

/** 6420.0 → "6,420", 42.5 → "42.5", 7.25 → "7.25". */
fun Double.pretty(): String {
    val rounded = round(this * 100.0) / 100.0
    val sign = if (rounded < 0) "-" else ""
    val whole = abs(rounded).toLong()
    val cents = round((abs(rounded) - whole) * 100.0).toInt()
    val grouped = whole.toString().reversed().chunked(3).joinToString(",").reversed()
    return when {
        cents == 0 -> sign + grouped
        cents % 10 == 0 -> "$sign$grouped.${cents / 10}"
        else -> "$sign$grouped.${cents.toString().padStart(2, '0')}"
    }
}

private fun isCurrency(unit: String) = unit == "$" || unit == "€" || unit == "£" || unit == "₹"

/** Money keeps two decimals unless it is a whole amount: "$212.50", "$64". */
private fun money(value: Double, unit: String): String {
    val text = value.pretty()
    val dot = text.indexOf('.')
    val padded = if (dot >= 0 && text.length - dot - 1 == 1) text + "0" else text
    return if (padded.startsWith("-")) "-" + unit + padded.drop(1) else unit + padded
}

/** A value with its unit: "3 sets", "$212.50", "7.5 hrs". */
fun amount(value: Double, unit: String): String = when {
    unit.isBlank() -> value.pretty()
    isCurrency(unit) -> money(value, unit)
    else -> "${value.pretty()} ${if (value == 1.0) singular(unit) else unit}"
}

/**
 * "doses" → "dose" for an amount of exactly one. Units are typed by the user, so this only
 * handles the plain English plurals and leaves anything else as written.
 */
fun singular(unit: String): String {
    val u = unit.lowercase()
    return when {
        u.length < 4 -> unit // "hrs", "lbs", "kms" and short abbreviations read fine either way
        u.endsWith("sses") || u.endsWith("shes") || u.endsWith("ches") || u.endsWith("xes") -> unit.dropLast(2)
        u.endsWith("ss") || u.endsWith("us") || u.endsWith("is") -> unit
        u.endsWith("s") -> unit.dropLast(1)
        else -> unit
    }
}

/** "3 of 8 glasses", "$212.50 of $500". */
fun progressText(current: Double?, target: Double?, unit: String): String = when {
    target == null -> amount(current ?: 0.0, unit)
    isCurrency(unit) -> "${amount(current ?: 0.0, unit)} of ${amount(target, unit)}"
    else -> "${(current ?: 0.0).pretty()} of ${amount(target, unit)}"
}

/** "14:00" → "2:00 pm". Returns the input when it is not HH:mm. */
fun clockLabel(hhmm: String): String {
    val parts = hhmm.split(":")
    val h = parts.getOrNull(0)?.toIntOrNull() ?: return hhmm
    val m = parts.getOrNull(1)?.toIntOrNull() ?: return hhmm
    val h12 = if (h % 12 == 0) 12 else h % 12
    return "$h12:${m.toString().padStart(2, '0')} ${if (h < 12) "am" else "pm"}"
}

private fun String.titleCase(): String = lowercase().replaceFirstChar { it.uppercase() }

fun weekdayName(date: LocalDate): String = date.dayOfWeek.name.titleCase()
fun monthShort(date: LocalDate): String = date.month.name.take(3).titleCase()

enum class DayPart(val label: String) { MORNING("morning"), AFTERNOON("afternoon"), EVENING("evening"), NIGHT("night") }

fun dayPartOf(hour: Int): DayPart = when (hour) {
    in 5..11 -> DayPart.MORNING
    in 12..16 -> DayPart.AFTERNOON
    in 17..20 -> DayPart.EVENING
    else -> DayPart.NIGHT
}

/** "Sunday morning", for the pill on Home. */
fun dayPartLabel(now: LocalDateTime): String = "${weekdayName(now.date)} ${dayPartOf(now.hour).label}"

/** "Today", "Yesterday", "Tomorrow", "Friday" within a week, otherwise "12 Nov". */
fun relativeDay(date: LocalDate, today: LocalDate): String {
    val delta = today.daysUntil(date)
    return when {
        delta == 0 -> "Today"
        delta == -1 -> "Yesterday"
        delta == 1 -> "Tomorrow"
        delta in -6..6 -> weekdayName(date)
        date.year == today.year -> "${date.day} ${monthShort(date)}"
        else -> "${date.day} ${monthShort(date)} ${date.year}"
    }
}

fun LocalDate.plusDays(days: Int): LocalDate = plus(days, DateTimeUnit.DAY)

private val COUNT_WORDS = listOf(
    "Nothing", "One", "Two", "Three", "Four", "Five", "Six", "Seven", "Eight", "Nine", "Ten",
    "Eleven", "Twelve", "Thirteen", "Fourteen", "Fifteen", "Sixteen", "Seventeen", "Eighteen", "Nineteen", "Twenty"
)

/** 11 → "Eleven", for headlines like "Eleven left today". Above twenty it is the number. */
fun countWord(n: Int): String = COUNT_WORDS.getOrNull(n) ?: n.toString()
