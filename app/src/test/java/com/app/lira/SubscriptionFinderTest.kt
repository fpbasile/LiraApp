package com.app.lira

import com.app.lira.data.*
import com.app.lira.data.model.Recurring
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate

class SubscriptionFinderTest {
    private val today = LocalDate.of(2026, 6, 20)
    private fun p(date: String, amount: Double, name: String, cat: String? = "Bills") = SpendPoint(LocalDate.parse(date), amount, name, cat)
    private fun monthly(name: String, day: Int, vararg amounts: Double, cat: String? = "Bills") =
        amounts.mapIndexed { i, a -> SpendPoint(LocalDate.of(2026, 6, day).minusMonths((amounts.size - 1 - i).toLong()), a, name, cat) }
    private fun report(points: List<SpendPoint>, rec: List<Recurring> = emptyList(), yes: Set<String> = emptySet(), no: Set<String> = emptySet()) =
        SubscriptionFinder.report(points, rec, yes, no, today)

    @Test fun spotsAMonthlyBillAndItsNextDay() {
        val s = report(monthly("Power", 16, 30.0, 30.0, 30.0, 30.0)).active.single()
        assertEquals(LocalDate.of(2026, 7, 16), s.next); assertEquals(30.0, s.monthly, 0.001); assertNull(s.previousAmount)
    }

    @Test fun smallExtrasDontHideIt_andAPriceRiseShows() {
        val pts = monthly("Phone", 12, 9.99, 9.99, 9.99, 9.99, 11.98, 11.98) + p("2026-05-27", 1.99, "Phone")
        val s = report(pts).active.single()
        assertEquals(11.98, s.amount, 0.001); assertEquals(9.99, s.previousAmount!!, 0.001)
        assertEquals(LocalDate.of(2026, 5, 12), s.changedOn)
    }

    @Test fun frequentOrStoppedSpendingIsNotASubscription() {
        val burgers = (0..20).map { SpendPoint(today.minusDays(it * 4L), 9.0, "Burger", "Food") }
        val old = monthly("Gym", 1, 20.0, 20.0, 20.0, 20.0).map { it.copy(date = it.date.minusMonths(6)) }
        val r = report(burgers + old)
        assertTrue(r.active.isEmpty()); assertTrue(r.questions.isEmpty())
    }

    @Test fun savingsAndTransfersStayOut() =
        assertTrue(report(monthly("Livret", 1, 100.0, 100.0, 100.0, cat = "Savings") + monthly("Bob", 1, 10.0, 10.0, 10.0, cat = "Transfers")).active.isEmpty())

    @Test fun irregularBillsAreAskedOnceThenRemembered() {
        val pts = listOf(p("2026-04-28", 5.0, "Hosting"), p("2026-05-26", 16.0, "Hosting"), p("2026-06-02", 44.0, "Hosting"))
        val q = report(pts).questions.single()
        assertEquals(3, q.payments); assertTrue(q.varies)
        assertEquals(1, report(pts, yes = setOf(q.key)).active.size)
        report(pts, no = setOf(q.key)).let { assertTrue(it.active.isEmpty() && it.questions.isEmpty()) }
    }

    @Test fun aRecurringItemIsNotListedTwice() {
        val rec = Recurring(id = 4, user_id = "u", name = "Power", amount = 30.0, start_date = "2026-01-16", interval = "monthly")
        val s = report(monthly("Power", 16, 30.0, 30.0, 30.0, 30.0), listOf(rec)).active.single()
        assertEquals(4, s.recurringId); assertEquals(LocalDate.of(2026, 7, 16), s.next)
    }

    @Test fun endedRecurringIsGone_andYearlyIsSpread() {
        val ended = Recurring(id = 1, user_id = "u", name = "Loan", amount = 10.0, start_date = "2026-01-01", interval = "monthly", occurrences = 3)
        val yearly = Recurring(id = 2, user_id = "u", name = "Domain", amount = 120.0, start_date = "2026-09-01", interval = "yearly")
        val r = report(emptyList(), listOf(ended, yearly))
        assertEquals(10.0, r.monthly, 0.001); assertEquals(1, r.active.size)
    }

    @Test fun aMissedMonthIsFlagged() {
        val s = report(monthly("Rent", 10, 300.0, 300.0, 300.0, 300.0).dropLast(1)).active.single()
        assertEquals(LocalDate.of(2026, 6, 10), s.next); assertTrue(s.late(today))
    }

    @Test fun realExport() {
        val path = System.getenv("LIRA_BANK_CSV"); assumeTrue(path != null)
        val f = BankFileParser.parse(BankFileParser.decode(File(path!!).readBytes()))!!
        val r = SubscriptionFinder.report(f.rows.filter { !it.income }.map { SpendPoint(it.date, it.amount, it.note, it.guess?.fallback) }, emptyList(), emptySet(), emptySet(), LocalDate.of(2027, 1, 1))
        File(System.getenv("LIRA_BANK_OUT")!! + ".subs").writeText("monthly ${r.monthly}\n" + r.active.joinToString("\n") + "\n" + r.questions.joinToString("\n"))
    }
}
