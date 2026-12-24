package de.kontoklar.app

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Everything the screens show from [LocalData]. Each property registers itself, so [reload] cannot miss one. */
internal class AppState(store: LocalData) {
    private val reloads = mutableListOf<() -> Unit>()

    var invoices by stored(store::invoices)
    var invoicePayments by stored(store::invoicePayments)
    var expenses by stored(store::expenses)
    var expensePayments by stored(store::expensePayments)
    var bankTransactions by stored(store::bankTransactions)
    var bankAccounts by stored(store::bankAccounts)
    var bankSecurities by stored(store::bankSecurities)
    var customers by stored(store::customers)
    var offers by stored(store::offers)
    var products by stored(store::products)
    var projects by stored(store::projects)
    var timeEntries by stored(store::timeEntries)
    var taxDeadlines by stored(store::taxDeadlines)
    var recurringPlans by stored(store::recurringInvoicePlans)
    var recurringExpensePlans by stored(store::recurringExpensePlans)
    var profile by stored(store::businessProfile)

    fun reload() = reloads.forEach { it() }

    private fun <T> stored(read: () -> T): MutableState<T> =
        mutableStateOf(read()).also { state -> reloads += { state.value = read() } }
}
