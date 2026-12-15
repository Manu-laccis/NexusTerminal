package com.nexus.terminal

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

data class Notice(
    val id: Long,
    val title: String,
    val message: String,
    val time: String,
    val read: Boolean = false
)

/** Centro notifiche dell'app: le schermate e i moduli pubblicano qui gli eventi reali. */
object NoticeCenter {
    private const val MAX_ITEMS = 50

    private val nextId = AtomicLong(1)

    private fun now(): String =
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())

    private val _items = MutableStateFlow(
        listOf(Notice(0, "Sistema avviato", "NEXUS è operativo.", now()))
    )
    val items: StateFlow<List<Notice>> = _items.asStateFlow()

    fun post(title: String, message: String) {
        val notice = Notice(nextId.getAndIncrement(), title, message.take(300), now())
        _items.update { (listOf(notice) + it).take(MAX_ITEMS) }
    }

    fun markAllRead() {
        _items.update { list -> list.map { it.copy(read = true) } }
    }
}
