package com.app.lira.data

import com.app.lira.data.model.Recurring
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import kotlin.math.abs

/** An expense as the subscription finder sees it. */
data class SpendPoint(val date: LocalDate, val amount: Double, val name: String, val category: String?)

/** Something paid every month (or week, year), either set up by the user or spotted in past entries. */
data class Subscription(
    val key: String,
    val name: String,
    val category: String?,
    /** Latest price, per payment. */
    val amount: Double,
    /** Price per month, whatever the rhythm. */
    val monthly: Double,
    val next: LocalDate,
    val lastPaid: LocalDate?,
    /** Set when the price moved recently: what it used to be, and when the new one started. */
    val previousAmount: Double? = null,
    val changedOn: LocalDate? = null,
    /** The recurring item behind it, when the user set one up. */
    val recurringId: Int? = null,
    val recurringCategoryId: Int? = null
) {
    /** The usual day has gone by and nothing came out. */
    fun late(today: LocalDate) = recurringId == null && next.isBefore(today)
}

/** Might be a subscription, might not: the user decides once. */
data class SubscriptionQuestion(val key: String, val name: String, val category: String?, val amount: Double, val varies: Boolean, val payments: Int, val lastPaid: LocalDate)

data class SubscriptionReport(val active: List<Subscription>, val questions: List<SubscriptionQuestion>) {
    val monthly: Double get() = active.sumOf { it.monthly }
    val changed: List<Subscription> get() = active.filter { it.previousAmount != null }
    fun isFixed(name: String): Boolean = SubscriptionFinder.keyOf(name) in keys
    private val keys: Set<String> by lazy { active.map { it.key }.toSet() }
}

/**
 * Finds what goes out every month in plain entries, without creating anything: bank files already bring
 * the payments in, so posting them a second time would double them. Pure code.
 */
object SubscriptionFinder {
    private const val STILL_ACTIVE_DAYS = 62L

    fun keyOf(name: String): String = BankLabels.normalize(name.substringBeforeLast(" ×"))

    fun report(
        points: List<SpendPoint>,
        recurring: List<Recurring>,
        confirmed: Set<String>,
        rejected: Set<String>,
        today: LocalDate
    ): SubscriptionReport {
        val planned = recurring.filter { it.type != "received" }.mapNotNull { fromRecurring(it, today) }
        val plannedKeys = planned.map { it.key }.toSet()
        val active = planned.toMutableList()
        val questions = mutableListOf<SubscriptionQuestion>()

        points.filter { it.name.isNotBlank() && it.date <= today }.groupBy { keyOf(it.name) }.forEach { (key, all) ->
            if (key.isBlank() || key in plannedKeys || key in rejected) return@forEach
            val list = all.sortedBy { it.date }
            val last = list.last()
            if (ChronoUnit.DAYS.between(last.date, today) > STILL_ACTIVE_DAYS) return@forEach
            // Money put aside or sent to people isn't a bill, however regular.
            val movesMoney = last.category?.let { c -> listOf(BankGuess.Savings, BankGuess.Transfers).any { it.match(listOf(c)) != null } } == true
            if (movesMoney && key !in confirmed) return@forEach
            val main = mainPayments(list)
            val bill = last.category?.let { BankGuess.Bills.match(listOf(it)) != null } == true
            when {
                key in confirmed || isMonthly(main) -> active += spotted(key, main, today)
                bill && list.size >= 2 -> questions += SubscriptionQuestion(
                    key, last.name.substringBeforeLast(" ×"), last.category, last.amount,
                    varies = list.takeLast(4).any { !close(it.amount, last.amount) }, payments = list.size, lastPaid = last.date
                )
            }
        }
        return SubscriptionReport(active.sortedBy { it.next }, questions.sortedByDescending { it.amount })
    }

    /** Drops the small extras (a €2 option next to a €12 plan) that would break the monthly rhythm. */
    private fun mainPayments(list: List<SpendPoint>): List<SpendPoint> {
        val typical = median(list.takeLast(6).map { it.amount })
        return list.filter { it.amount >= typical * 0.4 }
    }

    private fun isMonthly(list: List<SpendPoint>): Boolean {
        val recent = list.takeLast(10)
        if (recent.size < 3) return false
        val gaps = recent.zipWithNext { a, b -> ChronoUnit.DAYS.between(a.date, b.date) }
        if (median(gaps.map { it.toDouble() }) !in 25.0..37.0) return false
        if (gaps.count { it in 15..50 } < gaps.size * 0.7) return false
        val steady = recent.zipWithNext().count { (a, b) -> close(a.amount, b.amount) }
        val typical = median(recent.map { it.amount })
        val around = recent.count { abs(it.amount - typical) <= typical * 0.25 }
        // Either the price holds from month to month, or it hovers around the same figure.
        return steady >= gaps.size * 0.5 || around >= recent.size * 0.8
    }

    private fun spotted(key: String, list: List<SpendPoint>, today: LocalDate): Subscription {
        val last = list.last()
        val day = median(list.takeLast(6).map { it.date.dayOfMonth.toDouble() }).toInt()
        // The usual day of the month after the last payment, unless that payment was itself a little early or late.
        val next = listOf(0L, 1L, 2L).map { onDay(YearMonth.from(last.date).plusMonths(it), day) }
            .first { ChronoUnit.DAYS.between(last.date, it) >= 16 }

        val run = list.takeLastWhile { close(it.amount, last.amount) }
        val before = list.dropLast(run.size).takeLast(6)
        val old = if (before.size >= 2) median(before.map { it.amount }) else null
        val moved = old != null && !close(old, last.amount) && ChronoUnit.DAYS.between(run.first().date, today) <= 95
        return Subscription(
            key, last.name.substringBeforeLast(" ×"), last.category, last.amount, last.amount, next, last.date,
            previousAmount = old.takeIf { moved }, changedOn = run.first().date.takeIf { moved }
        )
    }

    private fun fromRecurring(r: Recurring, today: LocalDate): Subscription? {
        val start = runCatching { LocalDate.parse(r.start_date.take(10)) }.getOrNull() ?: return null
        val perMonth = when (r.interval) { "daily" -> 365.0 / 12; "weekly" -> 52.0 / 12; "yearly" -> 1.0 / 12; else -> 1.0 }
        var i = 0
        var next = start
        while (next.isBefore(today)) {
            i++
            if (r.occurrences != null && i >= r.occurrences) return null
            next = RecurrenceMath.nth(start, r.interval, i.toLong())
        }
        return Subscription(
            keyOf(r.name), r.name, null, r.amount, r.amount * perMonth, next, null,
            recurringId = r.id, recurringCategoryId = r.category_id
        )
    }

    private fun onDay(m: YearMonth, day: Int) = m.atDay(day.coerceIn(1, m.lengthOfMonth()))

    private fun close(a: Double, b: Double) = abs(a - b) <= maxOf(a, b) * 0.05

    private fun median(v: List<Double>): Double = v.sorted().let { s -> if (s.isEmpty()) 0.0 else if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2 }
}
