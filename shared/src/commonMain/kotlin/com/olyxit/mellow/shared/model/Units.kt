package com.olyxit.mellow.shared.model

/** Facts about a target's unit string that do not depend on what the target is for. */
object Units {

    private val CURRENCY_CODES = setOf("usd", "eur", "gbp", "inr", "rs", "jpy", "cad", "aud", "chf", "cny", "sgd")

    /** "$", "€", "£", "₹" (as the app's editor offers), any other lone symbol, or a currency code. */
    fun isCurrency(unit: String): Boolean {
        val u = unit.trim()
        if (u.isEmpty()) return false
        if (u.length == 1 && !u[0].isLetterOrDigit()) return true
        return u.lowercase().trimEnd('.') in CURRENCY_CODES
    }

    /** "steps" and "step", "Pages" and "page": the same unit, ignoring case and a plural "s". */
    fun same(a: String, b: String): Boolean {
        val x = singular(a.trim().lowercase())
        val y = singular(b.trim().lowercase())
        return x.isNotEmpty() && x == y
    }

    private fun singular(u: String): String = when {
        u.length > 3 && (u.endsWith("ches") || u.endsWith("shes") || u.endsWith("sses") || u.endsWith("xes")) -> u.dropLast(2)
        u.length > 3 && u.endsWith("s") && !u.endsWith("ss") -> u.dropLast(1)
        else -> u
    }
}
