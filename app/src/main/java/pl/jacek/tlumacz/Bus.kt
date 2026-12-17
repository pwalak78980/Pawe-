package pl.jacek.tlumacz

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow

data class Line(val original: String, val translated: String, val lang: String, val ms: Long)

/** Prosty kanał między serwisem a ekranem. */
object Bus {
    val running = MutableStateFlow(false)
    val status = MutableStateFlow("Zatrzymany")
    val lines = MutableSharedFlow<Line>(replay = 30, extraBufferCapacity = 64)
}
