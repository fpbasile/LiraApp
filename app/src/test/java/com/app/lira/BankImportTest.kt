package com.app.lira

import com.app.lira.data.BankFileParser
import com.app.lira.data.BankGuess
import com.app.lira.data.BankLabels
import com.app.lira.data.BankMatcher
import com.app.lira.data.LoggedEntry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate

/** All operations here are made up. */
class BankImportTest {
    private val day = LocalDate.of(2026, 3, 10)
    private fun read(label: String, booked: LocalDate = day, income: Boolean = false) = BankLabels.read(label, booked, 10.0, income)

    private val sample = """
        Date;Date de valeur;Débit;Crédit;Libellé;Solde
        02/01/2026;02/01/2026;-15,60;;BURGER KING LYON 30/12 CARTE X999;1 084,40
        05/01/2026;05/01/2026;;1 500,00;VIR ACME SARL REF12345678;2 584,40
        06/01/2026;06/01/2026;-1,20;;CARREFOUR CITY LYON 05/01 CARTE X999;2 583,20
    """.trimIndent().replace("\n", "\r\n") + "\r\n"

    @Test fun readsWindowsEncodedStatement() {
        val f = BankFileParser.parse(BankFileParser.decode(sample.toByteArray(charset("windows-1252"))))!!
        assertEquals(3, f.rows.size)
        assertEquals(0, f.unreadable)
        assertEquals(2583.20, f.lastBalance!!, 0.001)
        assertEquals(LocalDate.of(2026, 1, 6), f.to)
        val (food, pay, shop) = f.rows
        assertEquals("Burger King", food.name); assertEquals(15.60, food.amount, 0.001); assertFalse(food.income)
        assertEquals(LocalDate.of(2025, 12, 30), food.date)   // bought the year before it was booked
        assertEquals("Acme Sarl", pay.name); assertTrue(pay.income); assertEquals(1500.0, pay.amount, 0.001)
        assertEquals(BankGuess.Groceries, shop.guess)
    }

    @Test fun utf8AndNewestFirstAndSingleAmountColumn() {
        val f = BankFileParser.parse(BankFileParser.decode("Date,Libellé,Montant,Solde\n2026-02-02,KFC,\"-8,50\",\"91,50\"\n2026-02-01,VIR X,\"100,00\",\"100,00\"\n".toByteArray()))!!
        assertEquals(91.50, f.lastBalance!!, 0.001)
        assertEquals(listOf(false, true), f.rows.map { it.income })
    }

    @Test fun liraExportIsNotABankFile() =
        assertNull(BankFileParser.parse("date,type,amount,currency,category,note,from\n2026-01-01T10:00:00Z,expense,5,EUR,Food,Lunch,\n"))

    @Test fun amounts() {
        mapOf("-1 234,56" to -1234.56, "1.234,56" to 1234.56, "1,234.56" to 1234.56, "12" to 12.0, "0,90" to 0.9, "1\u00a0045,25" to 1045.25)
            .forEach { (s, v) -> assertEquals(s, v, BankFileParser.parseAmount(s)!!, 0.0001) }
        assertNull(BankFileParser.parseAmount("abc"))
    }

    @Test fun cleansLabels() {
        mapOf(
            "LE PETIT ZINC MONTPELLIER 29/02 CARTE X013" to "Le Petit Zinc",
            "PAYPAL *STEAM GA LUXEMBOURG 01/03 CARTE X013" to "Steam",
            "PAYPAL *PAIEMENT LUXEMBOURG 01/03 CARTE X013" to "PayPal",
            "UBER *EATS HELP UBER COM 01/03 CARTE X013" to "Uber Eats",
            "UBER *ONE HELP UBER COM 01/03 CARTE X013" to "Uber One",
            "SHOP OVERSEAS 12 66 CAD 01/03 CARTE X013" to "Shop Overseas",
            "VIR INST M JEAN DUPONT VIR DE M JEAN DUPONT" to "Jean Dupont",
            "VIR INST WERO MME ANNE MARTIN VH52943G4Q6LWJ01" to "Anne Martin",
            "VIR SEPA JEAN DUPONT SENT FROM REVOLUT" to "Jean Dupont",
            "PRLV SEPA EDF CLIENTS PARTICULI Z126653084013 11408" to "EDF",
            "PRLV SEPA SALLE DE SPORT NO205013565-0110" to "Salle De Sport",
            "REVOLUT**1234* DUBLIN 01/03 CARTE X013" to "Revolut",
            "RETRAIT DAB 0903 LYON CASH SERVICES CARTE 7038 HIR0126" to "Cash withdrawal"
        ).forEach { (raw, want) -> assertEquals(raw, want.lowercase(), read(raw).name.lowercase()) }
    }

    @Test fun mergedPaymentsKeepTheirCountAndDay() {
        val r = read("3 PAIEMENTS 0903 PUGET-SUR-ARG CHEZ PAUL CARTE 7038 HIL1425")
        assertEquals("Chez Paul", r.name); assertEquals(3, r.count); assertEquals("Chez Paul ×3", r.note)
        assertEquals(LocalDate.of(2026, 3, 9), r.date)
    }

    @Test fun transfersAndRevolutCount() {
        assertEquals(BankGuess.Savings, read("VIR LIVRET BLEU").guess)
        assertEquals(BankGuess.Transfers, read("VIR INST JEAN DUPONT").guess)
        assertEquals("Revolut", read("REVOLUT**1234* PARIS 01/03 CARTE X013").name)
        val f = BankFileParser.parse("Date;Débit;Crédit;Libellé;Solde\n01/03/2026;-50,00;;VIR LIVRET BLEU;50,00\n02/03/2026;-20,00;;REVOLUT**1* DUBLIN 01/03 CARTE X1;30,00\n")!!
        assertEquals(2, f.rows.size)
    }

    @Test fun guessesFindTheUsersOwnCategories() {
        assertEquals(1, BankGuess.Food.match(listOf("Groceries", "Eating out")))
        assertEquals(0, BankGuess.Transport.match(listOf("Cars & bus", "Care")))
        assertNull(BankGuess.Transfers.match(listOf("Food", "Fun")))
    }

    @Test fun vendingMachinesAndLaundry() {
        listOf("NYX*CAFESBIBALVE SAINTAUNES 01/03 CARTE X013", "NYA*CAFES BIBAL PARIS 01/03 CARTE X013", "NYA CAFES BIBAL").forEach {
            assertEquals("Café Bibal", read(it).name); assertEquals(BankGuess.Coffee, read(it).guess)
        }
        assertEquals(BankGuess.Laundry, read("SAVARY").guess)
        assertEquals(BankGuess.Campus, read("IZLY SMONEY PARIS 01/03 CARTE X013").guess)
        assertEquals(BankGuess.Bills, read("CU EXEMPLE NET 34 MONTPELLIE 01/03 CARTE X013").guess)
        // The user's own "Food" and "Bills" are used rather than creating look-alikes.
        assertEquals(1, BankGuess.Food.match(listOf("Fun", "Food"))); assertEquals(0, BankGuess.Bills.match(listOf("Bills")))
    }

    private fun logged(date: LocalDate, amount: Double, note: String = "", bank: Boolean = false, income: Boolean = false, recurring: Boolean = false) =
        LoggedEntry(date, BankMatcher.cents(amount), income, note, bank, recurring)

    private fun coffee(date: LocalDate) = BankLabels.read("BLUE CUP", date, 0.9, false)

    @Test fun sameFileTwiceAddsNothing() {
        val rows = listOf(coffee(day), coffee(day), coffee(day.plusDays(1)))
        val entries = rows.map { logged(it.date, it.amount, it.note, bank = true) }
        assertEquals(setOf(0, 1, 2), BankMatcher.alreadyLogged(rows, entries))
    }

    @Test fun twoIdenticalCoffeesStayTwo() =
        assertEquals(setOf(0), BankMatcher.alreadyLogged(listOf(coffee(day), coffee(day)), listOf(logged(day, 0.9, "coffee"))))

    @Test fun yesterdaysImportedCoffeeDoesNotHideTodays() =
        assertEquals(emptySet<Int>(), BankMatcher.alreadyLogged(listOf(coffee(day)), listOf(logged(day.minusDays(1), 0.9, "Blue Cup", bank = true))))

    @Test fun handTypedEntryMatchesAcrossBankDelay() {
        assertEquals(setOf(0), BankMatcher.alreadyLogged(listOf(coffee(day)), listOf(logged(day.minusDays(3), 0.9))))
        assertEquals(emptySet<Int>(), BankMatcher.alreadyLogged(listOf(coffee(day)), listOf(logged(day.minusDays(9), 0.9))))
        assertEquals(emptySet<Int>(), BankMatcher.alreadyLogged(listOf(coffee(day)), listOf(logged(day, 0.9, income = true))))
    }

    @Test fun autoPostedSalaryIsNotCountedTwice() {
        val pay = BankLabels.read("VIR ACME SARL", day, 1612.40, true)
        assertEquals(setOf(0), BankMatcher.alreadyLogged(listOf(pay), listOf(logged(day.minusDays(2), 1600.0, "Salary", income = true, recurring = true))))
        assertEquals(emptySet<Int>(), BankMatcher.alreadyLogged(listOf(pay), listOf(logged(day.minusDays(2), 1200.0, "Salary", income = true, recurring = true))))
    }

    /** Runs only when LIRA_BANK_CSV points to a real export on this machine. Prints totals and names, stores nothing. */
    @Test fun realExport() {
        val path = System.getenv("LIRA_BANK_CSV"); assumeTrue(path != null)
        val f = BankFileParser.parse(BankFileParser.decode(File(path!!).readBytes()))!!
        val out = StringBuilder("rows ${f.rows.size} unreadable ${f.unreadable} ${f.from}..${f.to} balance ${f.lastBalance}\n")
        out.append("in ${f.rows.filter { it.income }.sumOf { it.amount }} out ${f.rows.filter { !it.income }.sumOf { it.amount }}\n")
        f.rows.groupBy { it.key }.entries.sortedByDescending { it.value.size }.forEach { (k, v) ->
            out.append("${v.size}\t${v.sumOf { it.amount }.toInt()}\t$k\t${v.first().name}\t${v.first().guess}\n")
        }
        File(System.getenv("LIRA_BANK_OUT")!!).writeText(out.toString())
        val entries = f.rows.map { logged(it.date, it.amount, it.note, bank = true, income = it.income) }
        assertEquals(f.rows.size, BankMatcher.alreadyLogged(f.rows, entries).size)
    }
}
