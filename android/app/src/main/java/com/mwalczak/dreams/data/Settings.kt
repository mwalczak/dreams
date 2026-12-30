package com.mwalczak.dreams.data

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

enum class Look(val label: String) { System("Jak w telefonie"), Light("Jasny"), Dark("Ciemny") }

/** Choices of this phone. */
class Settings(context: Context) {
    private val store = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val _look = MutableStateFlow(Look.entries.find { it.name == store.getString("look", null) } ?: Look.System)
    val look: StateFlow<Look> = _look

    fun choose(look: Look) {
        store.edit { putString("look", look.name) }
        _look.value = look
    }
}
