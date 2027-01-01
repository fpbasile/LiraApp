package com.app.lira.data

import com.app.lira.data.local.DataMode
import com.app.lira.data.local.LocalDb
import com.app.lira.data.local.LocalTxn
import com.app.lira.data.remote.SupabaseClient
import com.app.lira.data.repository.CategoryRepository
import com.app.lira.data.repository.CategoryRow
import com.app.lira.data.repository.TransactionRepository
import com.app.lira.widget.WidgetRefresher
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.query.Columns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId

/** Where a merchant's entries go. */
sealed interface BankChoice {
    data class Existing(val id: Int) : BankChoice
    /** A category that will be created with the import. */
    data class New(val name: String) : BankChoice
    data object None : BankChoice
    /** The user doesn't want these in Lira. Never picked automatically. */
    data object Skip : BankChoice
}

/** What's on the preview screen: the file, minus what Lira already has. */
data class BankPlan(
    val file: BankFile,
    val fresh: List<BankRow>,
    val alreadyLogged: List<BankRow>,
    val categories: List<CategoryRow>,
    /** Merchant key → choice, from the user's earlier picks or the label. */
    val suggested: Map<String, BankChoice>
)

data class BankImportResult(
    val added: Int,
    val ids: List<Int>,
    val balanceSet: Boolean,
    val previousBalance: BalanceAnchor?
)

@Serializable
private data class NewBankTxn(
    @SerialName("user_id") val userId: String,
    @SerialName("category_id") val categoryId: Int?,
    val amount: Double,
    val type: String,
    val source: String?,
    val description: String?,
    val date: String,
    val currency: String?
)

@Serializable
private data class InsertedId(val id: Int)

object BankImporter {
    /** Bank lines only know their day. They're stored 7 s after midnight, which also marks them as coming from a bank file. */
    private const val MARK_SECONDS = 7L
    private const val BANK_CURRENCY = "EUR"

    /** The file waiting on the preview screen. */
    var pending: BankFile? = null

    suspend fun plan(file: BankFile): Result<BankPlan> = withContext(Dispatchers.IO) {
        runCatching {
            val zone = ZoneId.systemDefault()
            val home = CurrencyPreference.code
            val entries = TransactionRepository.getAllTransactions(1_000_000).getOrThrow().mapNotNull { t ->
                if (!(t.currency ?: home).equals(BANK_CURRENCY, true)) return@mapNotNull null
                val at = instant(t.date)?.atZone(zone) ?: return@mapNotNull null
                val income = t.type == TransactionRepository.TYPE_RECEIVED
                LoggedEntry(
                    date = at.toLocalDate(),
                    cents = BankMatcher.cents(t.amount),
                    income = income,
                    note = (if (income) t.source ?: t.description else t.description ?: t.source).orEmpty(),
                    fromBank = at.toLocalTime().toSecondOfDay().toLong() == MARK_SECONDS,
                    recurring = t.recurring_id != null
                )
            }
            val known = BankMatcher.alreadyLogged(file.rows, entries)
            val (old, fresh) = file.rows.withIndex().partition { it.index in known }.let { (a, b) -> a.map { it.value } to b.map { it.value } }
            val categories = CategoryRepository.getCategories().getOrThrow()
            val rules = DataMode.userKey()?.let { AppPrefs.bankRules(it) }.orEmpty()
            BankPlan(file, fresh, old, categories, suggest(fresh, categories, rules))
        }.recoverCatching { throw Exception(it.message ?: "Couldn't read your entries.") }
    }

    internal fun suggest(rows: List<BankRow>, categories: List<CategoryRow>, rules: Map<String, String>): Map<String, BankChoice> {
        val names = categories.map { it.name }
        val byGuess = BankGuess.entries.associateWith { g ->
            g.match(names)?.let { BankChoice.Existing(categories[it].id) } ?: BankChoice.New(g.fallback)
        }
        return rows.distinctBy { it.key }.associate { r ->
            r.key to (rules[r.key]?.let { decode(it, categories) } ?: r.guess?.let { byGuess.getValue(it) } ?: BankChoice.None)
        }
    }

    /**
     * Saves [rows]. All or nothing: if the connection drops half-way, what was already sent is taken back.
     * [picked] are the choices the user made by hand; they're remembered for the next file.
     */
    suspend fun import(
        plan: BankPlan,
        rows: List<BankRow>,
        choices: Map<String, BankChoice>,
        picked: Map<String, BankChoice>,
        setBalance: Boolean
    ): Result<BankImportResult> = withContext(Dispatchers.IO + NonCancellable) {
        val sent = ArrayList<Int>()
        runCatching {
            val home = CurrencyPreference.code
            val currency = BANK_CURRENCY.takeIf { !it.equals(home, true) }
            val keep = rows.filter { choices[it.key] != BankChoice.Skip }

            val createdIds = HashMap<String, Int>()
            keep.mapNotNull { (choices[it.key] as? BankChoice.New)?.name }.distinct().forEach { name ->
                createdIds[name] = plan.categories.firstOrNull { it.name.equals(name, true) }?.id ?: CategoryRepository.addCategory(name).getOrThrow().id
            }
            fun idOf(c: BankChoice?): Int? = when (c) {
                is BankChoice.Existing -> c.id
                is BankChoice.New -> createdIds[c.name]
                else -> null
            }

            if (DataMode.isLocal) {
                sent += LocalDb.insertAll(keep.map { r ->
                    LocalTxn(0, r.amount, type(r), stamp(r.date), if (r.income) null else idOf(choices[r.key]),
                        if (r.income) r.note else null, if (r.income) null else r.note, currency)
                })
            } else {
                val client = SupabaseClient.client
                val userId = client.auth.currentUserOrNull()?.id ?: error("You're not signed in.")
                keep.chunked(500).forEach { chunk ->
                    sent += client.postgrest["transactions"].insert(chunk.map { r ->
                        NewBankTxn(userId, if (r.income) null else idOf(choices[r.key]), r.amount, type(r),
                            if (r.income) r.note else null, if (r.income) null else r.note, stamp(r.date), currency)
                    }) { select(Columns.list("id")) }.decodeList<InsertedId>().map { it.id }
                }
            }

            DataMode.userKey()?.let { u -> AppPrefs.saveBankRules(u, picked.mapNotNull { (k, c) -> encode(c, ::idOf)?.let { k to it } }.toMap()) }

            val before = BalanceRepository.cached()
            val balance = plan.file.lastBalance
            if (setBalance && balance != null) BalanceRepository.set(balance, balanceAt(plan.file.to))
            WidgetRefresher.refresh()
            BankImportResult(keep.size, sent.toList(), setBalance && balance != null, before)
        }.recoverCatching { e ->
            if (sent.isNotEmpty()) runCatching { delete(sent) }
            throw Exception(if (e is java.io.IOException) "Can't reach the server. Nothing was imported." else e.message?.take(160) ?: "Couldn't import that file.")
        }
    }

    suspend fun undo(result: BankImportResult): Result<Unit> = withContext(Dispatchers.IO + NonCancellable) {
        runCatching {
            delete(result.ids)
            if (result.balanceSet) {
                val b = result.previousBalance
                if (b != null) BalanceRepository.set(b.amount, b.at) else BalanceRepository.clear()
            }
            WidgetRefresher.refresh()
        }.recoverCatching { throw Exception("Couldn't undo. Check your connection and try again.") }
    }

    private suspend fun delete(ids: List<Int>) {
        if (DataMode.isLocal) { LocalDb.deleteTransactions(ids.toSet()); return }
        val client = SupabaseClient.client
        val userId = client.auth.currentUserOrNull()?.id ?: error("You're not signed in.")
        ids.chunked(200).forEach { part ->
            client.postgrest["transactions"].delete { filter { eq("user_id", userId); isIn("id", part) } }
        }
    }

    /** The statement's balance is the one at the end of its last day (or right now, when that's today). */
    fun balanceAt(last: LocalDate): Long =
        minOf(System.currentTimeMillis(), last.plusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli() - 1)

    private fun type(r: BankRow) = if (r.income) TransactionRepository.TYPE_RECEIVED else TransactionRepository.TYPE_PAYED

    private fun stamp(d: LocalDate) = d.atStartOfDay(ZoneId.systemDefault()).plusSeconds(MARK_SECONDS).toOffsetDateTime().toString()

    private fun instant(iso: String): Instant? = runCatching { OffsetDateTime.parse(iso).toInstant() }.getOrNull()

    private fun encode(c: BankChoice, idOf: (BankChoice?) -> Int?): String? = when (c) {
        BankChoice.Skip -> "skip"
        BankChoice.None -> "none"
        else -> idOf(c)?.toString()
    }

    private fun decode(s: String, categories: List<CategoryRow>): BankChoice? = when (s) {
        "skip" -> BankChoice.Skip
        "none" -> BankChoice.None
        else -> s.toIntOrNull()?.takeIf { id -> categories.any { it.id == id } }?.let { BankChoice.Existing(it) }
    }
}
