package com.app.lira.data

import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.text.Normalizer
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.abs
import kotlin.math.roundToLong

/** One line of a bank statement, cleaned up. */
data class BankRow(
    /** Day of the purchase when the bank gives it ("29/12 CARTE"), else the day it was booked. */
    val date: LocalDate,
    val amount: Double,
    val income: Boolean,
    /** Readable merchant or person ("Burger King"). */
    val name: String,
    /** Several card payments the bank merged into one line ("3 PAIEMENTS"). */
    val count: Int,
    /** Best guess from the label, or null when there's nothing to go on. */
    val guess: BankGuess?
) {
    /** Same merchant, same direction: these rows are sorted together and remembered together. */
    val key: String get() = (if (income) "+" else "-") + BankLabels.normalize(name)
    val note: String get() = if (count > 1) "$name ×$count" else name
}

data class BankFile(val rows: List<BankRow>, val unreadable: Int, val lastBalance: Double?, val from: LocalDate, val to: LocalDate)

/** What a label is about. [words] find the user's own category; [fallback] is created when none fits. */
enum class BankGuess(val fallback: String, val words: List<String>) {
    Groceries("Groceries", listOf("grocer", "supermarket", "courses", "market")),
    Food("Restaurants", listOf("restaurant", "resto", "eating", "food", "lunch", "dinner")),
    Campus("Campus", listOf("campus", "crous", "student", "canteen")),
    Coffee("Coffee", listOf("coffee", "café", "cafe")),
    Transport("Transport", listOf("transport", "train", "metro", "taxi", "car", "travel")),
    Shopping("Shopping", listOf("shop", "cloth")),
    Laundry("Laundry", listOf("laundry", "laverie")),
    Savings("Savings", listOf("saving", "epargne", "épargne")),
    Bills("Fixed", listOf("fixed", "fixe", "bill", "home", "rent", "house", "utilit", "subscription")),
    Fun("Fun", listOf("fun", "entertain", "leisure", "game", "sortie")),
    Health("Health", listOf("health", "pharma", "doctor", "medic", "sant")),
    Transfers("Transfers", listOf("transfer", "virement"));

    /** Index of the matching name in [names], trying the most specific word first. */
    fun match(names: List<String>): Int? {
        names.indexOfFirst { it.trim().equals(fallback, ignoreCase = true) }.takeIf { it >= 0 }?.let { return it }
        words.forEach { w ->
            val i = names.indexOfFirst { n -> n.lowercase().split(Regex("[^\\p{L}]+")).any { it.startsWith(w) } }
            if (i >= 0) return i
        }
        return null
    }
}

/**
 * Reads the CSV a bank hands out ("Date;Date de valeur;Débit;Crédit;Libellé;Solde" and close cousins):
 * any of ; , or tab, accents or not, one signed amount column or separate debit/credit ones.
 * Pure code — nothing here touches storage.
 */
object BankFileParser {

    /** Bank files are often Windows-1252; Lira's own exports are UTF-8. */
    fun decode(bytes: ByteArray): String = runCatching {
        Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes)).toString()
    }.getOrElse { String(bytes, Charset.forName("windows-1252")) }.removePrefix("\uFEFF")

    /** The statement, or null when this isn't a bank file (Lira's own export, for instance). */
    fun parse(text: String): BankFile? {
        val firstLine = text.lineSequence().firstOrNull { it.isNotBlank() } ?: return null
        val delimiter = listOf(';', '\t', ',').maxByOrNull { d -> firstLine.count { it == d } } ?: ';'
        val table = CsvImport.parseCsv(text, delimiter).filter { r -> r.any { it.isNotBlank() } }
        val header = table.firstOrNull()?.map { BankLabels.normalize(it) } ?: return null
        fun col(vararg names: String) = names.firstNotNullOfOrNull { n -> header.indexOf(n).takeIf { it >= 0 } }

        val iDate = col("date", "date operation", "date d operation", "date comptable", "date de comptabilisation") ?: return null
        val iLabel = col("libelle", "libelle operation", "libelle simplifie", "operation", "label", "details") ?: return null
        val iDebit = col("debit", "debit euros")
        val iCredit = col("credit", "credit euros")
        val iAmount = col("montant", "montant euros", "amount")
        if (iAmount == null && (iDebit == null || iCredit == null)) return null
        val iBalance = col("solde", "balance")

        var unreadable = 0
        var firstBooked: LocalDate? = null
        var lastBooked: LocalDate? = null
        var firstBalance: Double? = null
        var lastBalance: Double? = null
        val rows = table.drop(1).mapNotNull { r ->
            fun at(i: Int?) = i?.let { r.getOrNull(it) }?.trim()?.takeIf { it.isNotEmpty() }
            val booked = at(iDate)?.let(::parseDate)
            val signed = if (iAmount != null) at(iAmount)?.let(::parseAmount)
            else {
                val debit = at(iDebit)?.let(::parseAmount)?.takeIf { it != 0.0 }
                val credit = at(iCredit)?.let(::parseAmount)?.takeIf { it != 0.0 }
                debit?.let { -abs(it) } ?: credit
            }
            val label = at(iLabel)
            if (booked == null || signed == null || label == null) { unreadable++; return@mapNotNull null }
            val balance = at(iBalance)?.let(::parseAmount)
            if (firstBooked == null) { firstBooked = booked; firstBalance = balance }
            lastBooked = booked; lastBalance = balance
            if (signed == 0.0) return@mapNotNull null
            BankLabels.read(label, booked, abs(signed), signed > 0)
        }
        if (rows.isEmpty()) return null
        // Some banks list the newest line first.
        val newestFirst = firstBooked!! > lastBooked!!
        return BankFile(
            rows = rows,
            unreadable = unreadable,
            lastBalance = if (newestFirst) firstBalance else lastBalance,
            from = rows.minOf { it.date },
            to = maxOf(firstBooked!!, lastBooked!!)
        )
    }

    internal fun parseDate(s: String): LocalDate? {
        val p = s.trim().take(10).split('/', '-', '.')
        if (p.size != 3) return null
        val n = p.map { it.trim().toIntOrNull() ?: return null }
        return runCatching {
            if (p[0].length == 4) LocalDate.of(n[0], n[1], n[2])
            else LocalDate.of(if (n[2] < 100) 2000 + n[2] else n[2], n[1], n[0])
        }.getOrNull()
    }

    /** "-1 234,56", "1.234,56", "1,234.56", "12" → number. The last separator is the decimal one. */
    internal fun parseAmount(s: String): Double? {
        val t = s.filter { it.isDigit() || it == '.' || it == ',' || it == '-' }
        val dec = maxOf(t.lastIndexOf(','), t.lastIndexOf('.'))
        if (dec < 0) return t.toDoubleOrNull()
        return (t.substring(0, dec).replace(",", "").replace(".", "") + "." + t.substring(dec + 1)).toDoubleOrNull()
    }
}

/** Turns "BURGER KING ST CLEMENT DE 29/12 CARTE X013" into "Burger King", with a guess at what it's for. */
object BankLabels {

    fun normalize(s: String): String =
        Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
            .replace(Regex("[^a-z0-9]+"), " ").trim()

    private class Brand(val find: String, val name: String, val guess: BankGuess?)

    private fun brands(guess: BankGuess?, vararg pairs: Pair<String, String>) = pairs.map { Brand(it.first, it.second, guess) }

    /** First match wins, so the specific ones come before the general ones. Matched on whole words (prefix with a trailing *). */
    private val known: List<Brand> =
        brands(BankGuess.Food,
            "uber eats" to "Uber Eats", "deliveroo" to "Deliveroo", "deliver*" to "Deliveroo", "just eat" to "Just Eat",
            "burger king" to "Burger King", "mcdonald*" to "McDonald's", "mac donald*" to "McDonald's", "macdonald*" to "McDonald's",
            "mc donald*" to "McDonald's", "kfc" to "KFC", "subway" to "Subway", "five guys" to "Five Guys", "quick" to "Quick",
            "o tacos" to "O'Tacos", "domino*" to "Domino's", "pizza hut" to "Pizza Hut", "pokawa" to "Pokawa", "chipotle" to "Chipotle") +
        brands(BankGuess.Campus, "izly" to "Izly", "crous" to "Crous") +
        brands(BankGuess.Laundry, "savary" to "Savary", "laverie" to "Laverie", "lavomatic" to "Lavomatic") +
        brands(BankGuess.Coffee, "starbucks" to "Starbucks", "columbus cafe" to "Columbus Café",
            // Vending machines
            "cafesbib*" to "Café Bibal", "cafes bibal" to "Café Bibal", "selecta" to "Selecta", "ivs france" to "IVS") +
        brands(BankGuess.Groceries,
            "intermarche" to "Intermarché", "interm*" to "Intermarché", "carrefour" to "Carrefour", "auchan" to "Auchan",
            "leclerc" to "E.Leclerc", "lidl" to "Lidl", "aldi" to "Aldi", "monoprix" to "Monoprix", "monop" to "Monop'",
            "franprix" to "Franprix", "casino" to "Casino", "picard" to "Picard", "super u" to "Super U", "hyper u" to "Hyper U", "u express" to "U Express") +
        brands(BankGuess.Bills, "uber one" to "Uber One") +
        brands(BankGuess.Transport,
            "uber" to "Uber", "bolt" to "Bolt", "blablacar" to "BlaBlaCar", "sncf" to "SNCF", "ouigo" to "Ouigo", "ratp" to "RATP",
            "navigo" to "Navigo", "tam" to "TaM", "cofiroute" to "Cofiroute", "asf" to "ASF", "cevm" to "Viaduc de Millau",
            "rhonexpress" to "Rhônexpress", "indigo*" to "Indigo", "total" to "Total", "totalenergies" to "TotalEnergies", "esso*" to "Esso", "shell" to "Shell",
            "air france" to "Air France", "turkishairlines" to "Turkish Airlines", "thy*" to "Turkish Airlines", "pegasus" to "Pegasus",
            "easyjet" to "easyJet", "ryanair" to "Ryanair", "transavia" to "Transavia", "drivalia" to "Drivalia") +
        brands(BankGuess.Shopping,
            "amazon" to "Amazon", "temu" to "Temu", "alipay" to "Alipay", "fnac" to "Fnac", "ikea" to "IKEA", "decathlo*" to "Decathlon",
            "uniqlo" to "Uniqlo", "primark" to "Primark", "zara" to "Zara", "action" to "Action", "noz" to "Noz", "castorama" to "Castorama",
            "leroy merlin" to "Leroy Merlin", "lego" to "LEGO", "normal" to "Normal", "vinted" to "Vinted", "shein" to "Shein") +
        brands(BankGuess.Bills,
            "sfr" to "SFR", "red by sf*" to "RED by SFR", "orange" to "Orange", "bouygues" to "Bouygues", "free mobile" to "Free Mobile", "free telecom" to "Free",
            "edf" to "EDF", "electricite de france" to "EDF", "electricite de" to "EDF", "engie" to "Engie", "ovh" to "OVH",
            "netflix" to "Netflix", "spotify" to "Spotify", "anthropic*" to "Anthropic", "openai" to "OpenAI", "google one" to "Google One", "mullvad" to "Mullvad",
            "habitation" to "Home insurance", "assurance" to "Insurance", "cotis" to "Bank fees", "cotisation" to "Bank fees", "compte jeune" to "Bank fees", "frais" to "Bank fees") +
        brands(BankGuess.Fun,
            "steam" to "Steam", "epic gam*" to "Epic Games", "cdkeys" to "CDKeys", "loaded" to "Loaded", "g2a" to "G2A", "supercel*" to "Supercell",
            "playstation" to "PlayStation", "nintendo" to "Nintendo", "pathe" to "Pathé", "gaumont" to "Gaumont", "ugc" to "UGC", "fdj" to "FDJ", "bandcamp" to "Bandcamp") +
        brands(BankGuess.Health, "doctolib" to "Doctolib", "basic fit" to "Basic-Fit") +
        // Money put on a Revolut card is spent from there: it counts, and the user picks what it is once.
        brands(null, "paypal" to "PayPal", "la poste" to "La Poste", "laposte" to "La Poste", "revolut*" to "Revolut")

    /** Everyday words that say what a place is, when it isn't a known name. */
    private val hints: List<Pair<BankGuess, List<String>>> = listOf(
        // "CU": cité universitaire
        BankGuess.Bills to listOf("loyer", "cu", "residence", "syndic"),
        BankGuess.Health to listOf("pharma*", "ph de*", "medecin", "docteur", "dr", "dentiste", "labo*", "opticien", "barber*", "coiff*"),
        BankGuess.Coffee to listOf("cafe", "cafes", "coffee", "caffe"),
        BankGuess.Food to listOf("tacos", "burger*", "pizz*", "sushi", "kebab", "grill", "resto", "restau*", "restaurant", "boulanger*", "patiss*", "snack", "wok", "brasserie", "bistro", "trattoria", "smash", "delices", "glacier", "kitchen", "buffets", "brewpub", "pub", "bar", "traiteur", "cafet*"),
        BankGuess.Groceries to listOf("epicerie", "supermarche", "marche", "market", "primeur", "boucherie"),
        BankGuess.Transport to listOf("parking", "peage", "station", "taxi", "metro", "aeroport", "autoroute", "velo*"),
        BankGuess.Fun to listOf("bowling", "cinema", "museu*", "musee", "theatre", "billetter*", "games")
    )

    /** City names banks glue to the merchant. Anything missing here simply stays in the name. */
    private val cities = setOf(
        "paris", "lyon", "marseille", "toulouse", "nice", "nantes", "montpellier", "strasbourg", "bordeaux", "lille", "rennes", "reims",
        "toulon", "grenoble", "dijon", "angers", "nimes", "le mans", "brest", "tours", "amiens", "limoges", "metz", "besancon", "perpignan",
        "orleans", "rouen", "caen", "nancy", "avignon", "poitiers", "versailles", "nanterre", "creteil", "pau", "la rochelle", "calais",
        "cannes", "antibes", "beziers", "sete", "valence", "annecy", "chambery", "saint etienne", "clermont ferrand", "aix en provence",
        "castelnau le lez", "st clement de riviere", "saint aunes", "st aunes", "saintaunes", "perols", "lattes", "mauguio", "palavas les flots",
        "vendargues", "jacou", "frontignan", "balaruc les bains", "puget sur argens", "roissy cdg ce", "roissy", "orly", "cedex",
        "luxembourg", "dublin", "amsterdam", "london", "londres", "bruxelles", "barcelona", "madrid", "berlin", "frankfurt", "geneve", "milano", "roma"
    )

    private val cutCities: Set<String> = cities.flatMap { c -> if (c.length >= 10) (10..c.length).map { c.take(it).trim() } else listOf(c) }.toSet()

    private val cardTail = Regex("\\s+CARTE\\s+[X*]*\\d+.*$")
    private val dayMonth = Regex("\\s(\\d{2})/(\\d{2})$")
    private val bundle = Regex("^(\\d+)\\s+PAIEMENTS?\\s+(\\d{2})(\\d{2})\\s+(.+)$")
    private val single = Regex("^PAIEMENT\\s+(?:CB|PSC|CARTE)\\s+(\\d{2})(\\d{2})\\s+(.+)$")
    private val withdrawal = Regex("^RETRAIT\\s+DAB(?:\\s+(\\d{2})(\\d{2}))?.*$")
    private val foreign = Regex("\\s\\d[\\d ]*\\s\\d{2}\\s[A-Z]{3}$")
    private val reference = Regex("^(?=.*\\d)[A-Z0-9*#/.:+-]{5,}$")
    private val titles = setOf("M", "MR", "MME", "MLE", "MLLE", "MONSIEUR", "MADAME", "DE", "VERS", "INST", "SEPA", "WERO", "RECU", "EMIS", "FAVEUR", "VRT")

    fun read(label: String, booked: LocalDate, amount: Double, income: Boolean): BankRow {
        val raw = label.trim().uppercase().replace(Regex("\\s+"), " ")
        val hasCard = cardTail.containsMatchIn(raw)
        var s = raw.replace(cardTail, "")
        var date = booked
        var count = 1

        fun row(name: String, guess: BankGuess?) = BankRow(date, amount, income, name, count, if (income) null else guess)
        fun purchased(day: String, month: String) { date = purchaseDate(day.toInt(), month.toInt(), booked) }

        withdrawal.matchEntire(raw)?.let { m ->
            if (m.groupValues[1].isNotEmpty()) purchased(m.groupValues[1], m.groupValues[2])
            return row("Cash withdrawal", null)
        }
        if (s.startsWith("VRST ")) return row("Cash deposit", null)
        if (s.startsWith("REJ ")) return row("Returned payment", null)
        if (s.startsWith("VIR ") || s.startsWith("VIREMENT ")) return transferName(s).let { n -> row(n, if (isSavings(n)) BankGuess.Savings else BankGuess.Transfers) }

        val merged = bundle.matchEntire(s)
        val one = if (merged == null) single.matchEntire(s) else null
        if (merged != null) {
            count = merged.groupValues[1].toIntOrNull() ?: 1
            purchased(merged.groupValues[2], merged.groupValues[3])
            s = dropLeadingCity(merged.groupValues[4])
        } else if (one != null) {
            purchased(one.groupValues[1], one.groupValues[2])
            s = dropLeadingCity(one.groupValues[3])
        } else if (hasCard) {
            dayMonth.find(s)?.let { m -> purchased(m.groupValues[1], m.groupValues[2]); s = s.removeRange(m.range) }
        }

        if (s.startsWith("PRLV ")) s = s.removePrefix("PRLV ").removePrefix("SEPA ").split(' ').takeWhile { !reference.matches(it) }.take(4).joinToString(" ").ifBlank { s }
        // Payment processors put the real shop after a star: "PAYPAL *STEAM GA", "SUMUP *PRISME", "SQ *ALACREMA".
        Regex("^(PAYPAL|SUMUP|SQ|SNP|MP|FWP|ZTL)\\s?\\*\\s*(.+)$").matchEntire(s)?.let { m ->
            val shop = m.groupValues[2]
            s = if (m.groupValues[1] == "PAYPAL" && shop.startsWith("PAIEMENT")) "PAYPAL" else shop
        }

        val words = " ${normalize(s)} "
        known.firstOrNull { matches(words, it.find) }?.let { return row(it.name, it.guess) }
        val name = merchantName(s)
        val guess = hints.firstOrNull { (_, list) -> list.any { matches(" ${normalize(name)} ", it) } }?.first
        return row(name, guess)
    }

    private fun matches(padded: String, find: String) =
        if (find.endsWith("*")) padded.contains(" " + find.dropLast(1)) else padded.contains(" $find ")

    /** The label only has day and month: take the year that puts it on or just before the booking day. */
    private fun purchaseDate(day: Int, month: Int, booked: LocalDate): LocalDate {
        val d = listOf(booked.year, booked.year - 1).firstNotNullOfOrNull { y ->
            runCatching { LocalDate.of(y, month, day) }.getOrNull()?.takeIf { !it.isAfter(booked) }
        } ?: return booked
        // A date months away is a misread label, not a purchase.
        return if (ChronoUnit.DAYS.between(d, booked) <= 60) d else booked
    }

    private fun isSavings(name: String): Boolean {
        val n = " ${normalize(name)} "
        return listOf("livret*", "epargne", "ldds", "pel", "cel", "bourse direct", "assurance vie", "savings").any { matches(n, it) }
    }

    private fun transferName(s: String): String {
        val body = s.substringAfter(' ').substringBefore(" SENT FROM ").substringBefore(" VIR DE ")
        val words = body.split(' ').dropWhile { it in titles }.takeWhile { !reference.matches(it) }
        if (words.firstOrNull() == "DDFIP") return if (" BOURSE" in s) "Student grant" else "Public finances"
        return title(words.take(4).joinToString(" ")).ifBlank { "Transfer" }
    }

    /** In merged lines the city comes first, in a 13-character box: "SAINTAUNES NYX*CAFES", "PUGET-SUR-ARG SAVARY". */
    private fun dropLeadingCity(s: String): String {
        val words = s.split(' ')
        for (n in minOf(4, words.size - 1) downTo 1) if (isCity(words.take(n).joinToString(" "))) return words.drop(n).joinToString(" ")
        if (s.length > 14 && s[13] == ' ') return s.substring(14)
        return if (words.size > 1) words.drop(1).joinToString(" ") else s
    }

    private fun isCity(s: String): Boolean = normalize(s).replace(Regex("^\\d{1,5} "), "").replace(Regex(" \\d{1,2}$"), "") in cutCities

    private fun merchantName(s: String): String {
        var words = s.replace(foreign, "").replace('*', ' ').split(' ').filter { it.isNotBlank() && !it.endsWith("/") && !reference.matches(it) }
        if (words.size > 2 && words.takeLast(2).joinToString(" ").let { it == "UBER COM" || it == "PAYPAL COM" }) words = words.dropLast(2)
        var cut = false
        for (n in minOf(4, words.size - 1) downTo 1) {
            if (isCity(words.takeLast(n).joinToString(" "))) { words = words.dropLast(n); cut = true; break }
        }
        var name = words.joinToString(" ")
        // No known city: the shop's own box is 16 characters, what follows is the town.
        if (!cut && name.length > 17 && name[16] == ' ') name = name.take(16)
        name = name.trim(' ', '-', '.', '#').ifBlank { s.trim() }
        return title(name)
    }

    private fun title(s: String): String = s.lowercase().split(' ').filter { it.isNotBlank() }.joinToString(" ") { w ->
        w.split('-').joinToString("-") { p -> p.replaceFirstChar { it.uppercase() } }
    }
}

/** Something already in Lira that a bank line may be a repeat of. */
data class LoggedEntry(val date: LocalDate, val cents: Long, val income: Boolean, val note: String, val fromBank: Boolean, val recurring: Boolean)

/**
 * Finds the bank lines Lira already has. Each entry can only account for one line, so two identical
 * coffees on the same day stay two coffees.
 */
object BankMatcher {
    fun cents(amount: Double): Long = (amount * 100).roundToLong()

    /** Indexes of [rows] already logged. */
    fun alreadyLogged(rows: List<BankRow>, entries: List<LoggedEntry>): Set<Int> {
        val found = HashSet<Int>()
        val used = BooleanArray(entries.size)
        val byAmount = entries.indices.groupBy { entries[it].income to entries[it].cents }

        fun pass(accept: (BankRow, LoggedEntry) -> Boolean, pool: (BankRow) -> List<Int> = { byAmount[it.income to cents(it.amount)].orEmpty() }) {
            rows.forEachIndexed { i, r ->
                if (i in found) return@forEachIndexed
                val e = pool(r).filter { !used[it] && accept(r, entries[it]) }.minByOrNull { abs(days(r, entries[it])) } ?: return@forEachIndexed
                used[e] = true; found += i
            }
        }
        // 1. The same file (or an overlapping one) imported before.
        pass({ r, e -> e.fromBank && e.date == r.date && e.note.equals(r.note, ignoreCase = true) })
        // An imported line whose note was edited since.
        pass({ r, e -> e.fromBank && e.date == r.date })
        // 2. Typed by hand: same amount, same day first, then up to a few days of bank delay either way.
        pass({ r, e -> !e.fromBank && e.date == r.date })
        pass({ r, e -> !e.fromBank && days(r, e) in -4L..2L })
        // 3. A salary or bill Lira posted by itself: the real amount can be slightly off the planned one.
        val recurring = entries.indices.filter { entries[it].recurring }
        if (recurring.isNotEmpty()) pass(
            { r, e -> r.income == e.income && days(r, e) in -5L..5L && abs(cents(r.amount) - e.cents) <= cents(r.amount) * 3 / 100 },
            { recurring }
        )
        return found
    }

    /** Entry date minus bank date. */
    private fun days(r: BankRow, e: LoggedEntry) = ChronoUnit.DAYS.between(r.date, e.date)
}
