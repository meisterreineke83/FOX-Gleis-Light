package io.github.lightbahn

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.lifecycle.viewModelScope
import com.thelightphone.sdk.LightViewModel
import com.thelightphone.sdk.SimpleLightScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.ZonedDateTime

enum class Field { FROM, TO, TIME, EMAIL, PASSWORD, SERVER, PORT, FOLDER }

sealed interface Mode {
    data object Home : Mode
    data class EditText(val field: Field, val title: String, val initial: String) : Mode
    data class PickStation(val field: Field, val results: List<Station>) : Mode
    data object Results : Mode
    data class Detail(val journey: Journey) : Mode
    data class Tickets(val highlight: List<Long> = emptyList()) : Mode
    data class TicketView(val entry: TicketEntry, val fileIndex: Int) : Mode
    data object Settings : Mode
    data object PickDay : Mode
    /** Uhrzeit per Drehrädchen; [hour] und [minute] sind die Startwerte. */
    data class PickTime(val day: java.time.LocalDate, val hour: Int, val minute: Int) : Mode
    data class ConfirmDelete(val entry: TicketEntry) : Mode
}

data class BahnUiState(
    val stack: List<Mode> = listOf(Mode.Home),
    val busy: String? = null,
    val message: String? = null,
    val from: Station? = null,
    val to: Station? = null,
    val departure: ZonedDateTime? = null,
    val journeys: List<Journey> = emptyList(),
    val laterRef: String? = null,
    val earlierRef: String? = null,
    val loadingMore: Boolean = false,
    val loadingEarlier: Boolean = false,
    val tickets: List<TicketEntry> = emptyList(),
    val mail: MailSettings = MailSettings(),
    val hasPassword: Boolean = false,
    /** Neuere Version auf GitHub, falls gefunden (ohne "v"). */
    val updateVersion: String? = null,
    val editSession: Int = 0,
) {
    val mode: Mode get() = stack.last()
    val email: String get() = mail.email
}

private object Keys {
    val FROM_ID = stringPreferencesKey("from_id_v2")
    val FROM_NAME = stringPreferencesKey("from_name_v2")
    val TO_ID = stringPreferencesKey("to_id_v2")
    val TO_NAME = stringPreferencesKey("to_name_v2")
    val FROM_COORDS = stringPreferencesKey("from_coords")
    val TO_COORDS = stringPreferencesKey("to_coords")
    val EMAIL = stringPreferencesKey("imap_email")
    val PASSWORD = stringPreferencesKey("imap_password_enc")
    val PROTOCOL = stringPreferencesKey("mail_protocol")
    val UPDATE_CHECKED_AT = stringPreferencesKey("update_checked_at")
    val UPDATE_LATEST = stringPreferencesKey("update_latest")
    val SECURITY = stringPreferencesKey("mail_security")
    val HOST = stringPreferencesKey("mail_host")
    val PORT = stringPreferencesKey("mail_port")
    val FOLDER = stringPreferencesKey("mail_folder")
}

private fun Preferences.mailSettings() = MailSettings(
    email = this[Keys.EMAIL].orEmpty(),
    protocol = MailProtocol.entries.firstOrNull { it.name == this[Keys.PROTOCOL] } ?: MailProtocol.IMAP,
    security = MailSecurity.entries.firstOrNull { it.name == this[Keys.SECURITY] } ?: MailSecurity.TLS,
    host = this[Keys.HOST].orEmpty(),
    port = this[Keys.PORT]?.toIntOrNull(),
    folder = this[Keys.FOLDER].orEmpty(),
)

class BahnViewModel internal constructor(
    private val dataStore: DataStore<Preferences>,
    filesDir: File,
) : LightViewModel<Unit>() {

    private val api = BahnApi()
    private val ticketStore = TicketStore(filesDir)
    private val journeyCache = JourneyCache(filesDir)

    private val _state = MutableStateFlow(BahnUiState())
    val state: StateFlow<BahnUiState> = _state

    /** Wird nur auf dem Ticket-Bildschirm gesetzt (Bitmaps gehören nicht in den Daten-State). */
    internal val rendered = MutableStateFlow<RenderedTicket?>(null)

    private var loaded = false
    private var lastTicketRefresh = 0L

    override fun onScreenShow(screen: SimpleLightScreen<Unit>) {
        super.onScreenShow(screen)
        if (loaded) return
        loaded = true
        viewModelScope.launch {
            val prefs = dataStore.data.first()
            val from = station(prefs[Keys.FROM_ID], prefs[Keys.FROM_NAME], prefs[Keys.FROM_COORDS])
            val to = station(prefs[Keys.TO_ID], prefs[Keys.TO_NAME], prefs[Keys.TO_COORDS])
            val tickets = withContext(Dispatchers.IO) { ticketStore.tickets() }
            _state.update {
                it.copy(
                    from = from,
                    to = to,
                    mail = prefs.mailSettings(),
                    hasPassword = !prefs[Keys.PASSWORD].isNullOrEmpty(),
                    tickets = tickets,
                )
            }
            // Tickets aus älteren Versionen: Datum und Bahnhöfe einmalig aus dem PDF nachlesen.
            val changed = withContext(Dispatchers.Default) { runCatching { ticketStore.fillMissingInfo() }.getOrDefault(false) }
            // Fahrten, die mehr als 14 Tage zurückliegen, automatisch entfernen.
            val removed = withContext(Dispatchers.IO) { runCatching { ticketStore.removeExpired() }.getOrDefault(0) }
            if (changed || removed > 0) {
                val refreshed = withContext(Dispatchers.IO) { ticketStore.tickets() }
                _state.update { it.copy(tickets = refreshed) }
            }
            checkForUpdate()
        }
    }

    /**
     * Höchstens einmal am Tag bei GitHub nach einer neueren Version fragen. Das Ergebnis wird
     * gespeichert, damit der Hinweis bis zum Update sichtbar bleibt – auch ohne Netz.
     */
    private suspend fun checkForUpdate() {
        val prefs = dataStore.data.first()
        var latest = prefs[Keys.UPDATE_LATEST]
        val checkedAt = prefs[Keys.UPDATE_CHECKED_AT]?.toLongOrNull() ?: 0L
        val now = System.currentTimeMillis()
        if (now - checkedAt >= UPDATE_CHECK_INTERVAL_MS || now < checkedAt) {
            val found = withContext(Dispatchers.IO) { UpdateChecker.latestVersion() }
            if (found != null) {
                latest = found
                dataStore.edit {
                    it[Keys.UPDATE_LATEST] = found
                    it[Keys.UPDATE_CHECKED_AT] = now.toString()
                }
            }
        }
        val newer = latest?.takeIf { isNewerVersion(it, APP_VERSION) }
        _state.update { s ->
            s.copy(
                updateVersion = newer,
                // Nur auf der Startseite und nur, wenn gerade nichts anderes gemeldet wird.
                message = if (newer != null && s.mode is Mode.Home && s.message == null) {
                    "Update auf Gleis $newer verfügbar – in Bright Market installieren."
                } else s.message,
            )
        }
    }

    private fun station(id: String?, name: String?, coords: String?): Station? {
        if (id.isNullOrBlank() || name.isNullOrBlank()) return null
        val (lat, lon) = coords?.split(',')?.mapNotNull { it.toDoubleOrNull() }?.takeIf { it.size == 2 }
            ?.let { it[0] to it[1] } ?: (null to null)
        // Ältere Versionen haben teils Gruppen-Kennungen ("…_G") gespeichert, die die Suche nicht kennt.
        return Station("station", stopId(id), name, lat = lat, lon = lon)
    }

    private fun Station.coordsText(): String? = if (lat != null && lon != null) "$lat,$lon" else null

    // ---------- Navigation ----------

    private fun push(mode: Mode) = _state.update { it.copy(stack = it.stack + mode, message = null) }

    private fun pop() = _state.update {
        if (it.stack.size > 1) it.copy(stack = it.stack.dropLast(1), message = null) else it
    }

    override fun onBackPressed(): Boolean {
        val s = _state.value
        if (s.busy != null) return true
        if (s.stack.size <= 1) return false
        if (s.mode is Mode.TicketView) rendered.value = null
        if (s.mode is Mode.EditText && (s.mode as Mode.EditText).field == Field.TIME) pendingDay = null
        pop()
        return true
    }

    fun back() {
        onBackPressed()
    }

    fun clearMessage() = _state.update { it.copy(message = null) }

    private fun fail(e: Throwable) {
        _state.update { it.copy(busy = null, loadingMore = false, loadingEarlier = false, message = e.message ?: "Unbekannter Fehler") }
    }

    // ---------- Eingabe ----------

    /** Tag für die nächste Uhrzeit-Eingabe (gesetzt in der Tagesauswahl). */
    private var pendingDay: java.time.LocalDate? = null

    /** Abfahrt: erst den Tag wählen, dann die Uhrzeit. */
    fun editDeparture() = push(Mode.PickDay)

    /** @param day null = jetzt */
    fun pickDay(day: java.time.LocalDate?) {
        pop()
        if (day == null) {
            _state.update { it.copy(departure = null) }
            return
        }
        // Startwert: die bisher gewählte Uhrzeit, sonst jetzt (auf 5 Minuten aufgerundet).
        val current = _state.value.departure
        val start = current?.toLocalTime() ?: java.time.LocalTime.now(BERLIN).let { now ->
            val rounded = ((now.minute + 4) / 5) * 5
            if (rounded >= 60) now.withMinute(0).plusHours(1) else now.withMinute(rounded)
        }
        push(Mode.PickTime(day, start.hour, (start.minute / 5) * 5))
    }

    /** Uhrzeit aus den Drehrädchen übernehmen. */
    fun pickTime(day: java.time.LocalDate, hour: Int, minute: Int) {
        pop()
        val departure = java.time.ZonedDateTime.of(day, java.time.LocalTime.of(hour, minute), BERLIN)
        _state.update { it.copy(departure = departure) }
    }

    fun edit(field: Field) {
        if (field == Field.TIME && pendingDay == null) {
            editDeparture()
            return
        }
        val s = _state.value
        val (title, initial) = when (field) {
            Field.FROM -> "Von" to ""
            Field.TO -> "Nach" to ""
            Field.TIME -> "Uhrzeit ${dayLabel(pendingDay)} (z. B. 17:30)" to
                (s.departure?.let { "%02d:%02d".format(it.hour, it.minute) } ?: "")
            Field.EMAIL -> "Ticket-Mailadresse" to s.email
            Field.PASSWORD -> "App-Passwort" to ""
            Field.SERVER -> "Server (leer = automatisch)" to s.mail.host
            Field.PORT -> "Port (leer = automatisch)" to (s.mail.port?.toString() ?: "")
            Field.FOLDER -> "Ordner (leer = INBOX)" to s.mail.folder
        }
        _state.update { it.copy(editSession = it.editSession + 1) }
        push(Mode.EditText(field, title, initial))
    }

    /** Zuletzt geöffnete Eingabe – verhindert, dass dieselbe Eingabe zweimal aufgeht. */
    private var openedEditSession = -1

    /** @return true, wenn die Tastatur für diese Eingabe jetzt geöffnet werden soll */
    fun claimEditSession(session: Int): Boolean {
        if (session == openedEditSession) return false
        openedEditSession = session
        return true
    }

    /** Tastatur ohne Eingabe geschlossen (Zurück). */
    fun cancelEdit() {
        if (_state.value.mode is Mode.EditText) onBackPressed()
    }

    fun submitText(text: CharSequence) {
        val mode = _state.value.mode as? Mode.EditText ?: return
        val value = text.toString().trim()
        pop()
        when (mode.field) {
            Field.FROM, Field.TO -> if (value.isNotEmpty()) searchStations(mode.field, value)
            Field.TIME -> {
                val day = pendingDay
                pendingDay = null
                try {
                    val departure = parseTimeOnDay(day, value)
                    _state.update { it.copy(departure = departure) }
                } catch (e: Exception) {
                    fail(e)
                }
            }
            Field.EMAIL -> viewModelScope.launch {
                dataStore.edit { it[Keys.EMAIL] = value }
                _state.update { it.copy(mail = it.mail.copy(email = value)) }
            }
            Field.SERVER -> viewModelScope.launch {
                dataStore.edit { it[Keys.HOST] = value }
                _state.update { it.copy(mail = it.mail.copy(host = value)) }
            }
            Field.PORT -> {
                val port = value.toIntOrNull()
                if (value.isNotEmpty() && (port == null || port !in 1..65535)) {
                    _state.update { it.copy(message = "Ungültiger Port: $value") }
                } else viewModelScope.launch {
                    dataStore.edit { if (port == null) it.remove(Keys.PORT) else it[Keys.PORT] = port.toString() }
                    _state.update { it.copy(mail = it.mail.copy(port = port)) }
                }
            }
            Field.FOLDER -> viewModelScope.launch {
                dataStore.edit { it[Keys.FOLDER] = value }
                _state.update { it.copy(mail = it.mail.copy(folder = value)) }
            }
            Field.PASSWORD -> if (value.isNotEmpty()) viewModelScope.launch {
                val encrypted = withContext(Dispatchers.IO) { CredentialCipher.encrypt(value) }
                dataStore.edit { it[Keys.PASSWORD] = encrypted }
                _state.update { it.copy(hasPassword = true, message = "App-Passwort gespeichert.") }
            }
        }
    }

    private fun searchStations(field: Field, query: String) {
        _state.update { it.copy(busy = "Suche Bahnhöfe …") }
        viewModelScope.launch {
            try {
                val results = withContext(Dispatchers.IO) { api.searchStations(query) }
                _state.update { it.copy(busy = null) }
                when {
                    results.isEmpty() -> fail(IllegalStateException("Kein Bahnhof zu „$query“ gefunden."))
                    else -> push(Mode.PickStation(field, results))
                }
            } catch (e: Exception) {
                fail(e)
            }
        }
    }

    fun pickStation(station: Station) {
        val mode = _state.value.mode as? Mode.PickStation ?: return
        pop()
        _state.update { if (mode.field == Field.FROM) it.copy(from = station) else it.copy(to = station) }
        persistRoute()
        // Sind jetzt Start und Ziel gesetzt, gleich die Verbindungen zeigen.
        val s = _state.value
        if (mode.field == Field.TO && s.from != null && s.to != null) search()
    }

    fun swap() {
        _state.update { it.copy(from = it.to, to = it.from) }
        persistRoute()
    }

    fun resetDeparture() = _state.update { it.copy(departure = null) }

    private fun persistRoute() {
        val s = _state.value
        viewModelScope.launch {
            dataStore.edit { prefs ->
                s.from?.let {
                    prefs[Keys.FROM_ID] = it.id.orEmpty(); prefs[Keys.FROM_NAME] = it.name.orEmpty()
                    it.coordsText()?.let { c -> prefs[Keys.FROM_COORDS] = c } ?: prefs.remove(Keys.FROM_COORDS)
                }
                s.to?.let {
                    prefs[Keys.TO_ID] = it.id.orEmpty(); prefs[Keys.TO_NAME] = it.name.orEmpty()
                    it.coordsText()?.let { c -> prefs[Keys.TO_COORDS] = c } ?: prefs.remove(Keys.TO_COORDS)
                }
            }
        }
    }

    // ---------- Verbindungen ----------

    fun search() {
        val s = _state.value
        val fromStation = s.from
        val toStation = s.to
        val from = fromStation?.id
        val to = toStation?.id
        if (fromStation == null || toStation == null || from == null || to == null) {
            _state.update { it.copy(message = "Bitte Start und Ziel wählen.") }
            return
        }
        _state.update { it.copy(busy = "Suche Verbindungen …") }
        val departure = s.departure?.toOffsetDateTime()
        viewModelScope.launch {
            try {
                val page = withContext(Dispatchers.IO) { api.searchJourneys(fromStation, toStation, departure) }
                _state.update {
                    it.copy(busy = null, journeys = page.journeys, laterRef = page.laterRef, earlierRef = page.earlierRef)
                }
                if (page.journeys.isEmpty()) {
                    _state.update { it.copy(message = "Keine Verbindungen gefunden.") }
                } else {
                    // Für unterwegs ohne Netz merken.
                    withContext(Dispatchers.IO) { runCatching { journeyCache.save(from, to, departure, page.journeys) } }
                    push(Mode.Results)
                }
            } catch (e: Exception) {
                // Kein Netz oder Dienst gestört: gespeicherte Verbindungen dieser Strecke zeigen, falls vorhanden.
                // (Nicht bei Fehlern wie "Bahnhof unbekannt" – die würden gespeicherte Daten nur verdecken.)
                val offline = e !is ApiException || e.status >= 500
                val saved = if (!offline) null else
                    withContext(Dispatchers.IO) { runCatching { journeyCache.find(from, to, departure) }.getOrNull() }
                if (saved == null) {
                    fail(e)
                } else {
                    val when_ = runCatching {
                        java.time.OffsetDateTime.parse(saved.savedAt).atZoneSameInstant(BERLIN)
                            .format(java.time.format.DateTimeFormatter.ofPattern("dd.MM. 'um' HH:mm"))
                    }.getOrDefault("")
                    _state.update { it.copy(busy = null, journeys = saved.journeys, laterRef = null, earlierRef = null) }
                    push(Mode.Results)
                    _state.update {
                        it.copy(message = "Ohne Netz – gespeicherte Verbindungen vom $when_. Verspätungen sind nicht aktuell.")
                    }
                }
            }
        }
    }

    fun loadLater() {
        val s = _state.value
        val ref = s.laterRef ?: return
        val fromStation = s.from ?: return
        val toStation = s.to ?: return
        val from = fromStation.id ?: return
        val to = toStation.id ?: return
        if (s.loadingMore) return
        _state.update { it.copy(loadingMore = true) }
        viewModelScope.launch {
            try {
                val page = withContext(Dispatchers.IO) { api.searchJourneys(fromStation, toStation, null, ref) }
                withContext(Dispatchers.IO) { runCatching { journeyCache.append(from, to, page.journeys) } }
                _state.update {
                    it.copy(loadingMore = false, journeys = it.journeys + page.journeys, laterRef = page.laterRef)
                }
            } catch (e: Exception) {
                fail(e)
            }
        }
    }

    /** Lädt Verbindungen vor der ersten angezeigten und setzt sie oben an die Liste. */
    fun loadEarlier() {
        val s = _state.value
        val ref = s.earlierRef ?: return
        val fromStation = s.from ?: return
        val toStation = s.to ?: return
        val from = fromStation.id ?: return
        val to = toStation.id ?: return
        if (s.loadingEarlier) return
        _state.update { it.copy(loadingEarlier = true) }
        viewModelScope.launch {
            try {
                val page = withContext(Dispatchers.IO) { api.searchJourneys(fromStation, toStation, null, ref) }
                withContext(Dispatchers.IO) { runCatching { journeyCache.append(from, to, page.journeys) } }
                _state.update {
                    it.copy(
                        loadingEarlier = false,
                        journeys = (page.journeys + it.journeys).distinct(),
                        earlierRef = page.earlierRef,
                        message = if (page.journeys.isEmpty()) "Keine früheren Verbindungen." else it.message,
                    )
                }
            } catch (e: Exception) {
                fail(e)
            }
        }
    }

    fun openJourney(journey: Journey) = push(Mode.Detail(journey))

    // ---------- Fahrkarten ----------

    /** Öffnet die Ticket-Liste und schaut dabei nach neuen Mails (höchstens alle 10 Minuten). */
    fun openTickets() {
        push(Mode.Tickets())
        val s = _state.value
        val due = System.currentTimeMillis() - lastTicketRefresh > 10 * 60_000
        if (s.email.isNotBlank() && s.hasPassword && due) refreshTickets(restoreDeleted = false)
    }

    /** Knopf oben rechts: holt neue Mails und bringt auf dem Telefon gelöschte Tickets zurück. */
    fun syncTickets() = refreshTickets(restoreDeleted = true)

    private fun refreshTickets(restoreDeleted: Boolean) {
        viewModelScope.launch {
            val prefs = dataStore.data.first()
            val mail = prefs.mailSettings()
            val password = prefs[Keys.PASSWORD]?.let { CredentialCipher.decrypt(it) }
            if (mail.email.isBlank() || password.isNullOrEmpty()) {
                push(Mode.Settings)
                _state.update { it.copy(message = "Bitte zuerst Ticket-Mailadresse und App-Passwort eintragen.") }
                return@launch
            }
            _state.update { it.copy(busy = "Hole Fahrkarten aus dem Postfach …") }
            lastTicketRefresh = System.currentTimeMillis()
            try {
                val r = withContext(Dispatchers.IO) { ticketStore.refresh(mail, password, restoreDeleted) }
                val tickets = withContext(Dispatchers.IO) { ticketStore.tickets() }
                val message = when {
                    r.added == 1 -> "1 Fahrkarte geladen."
                    r.added > 1 -> "${r.added} Fahrkarten geladen."
                    r.checked == 0 -> "Keine neuen Mails von der Bahn im Postfach " +
                        "(gesucht: ${BAHN_DOMAINS.joinToString(", ")})."
                    r.withoutPdf > 0 -> "${r.withoutPdf} Bahn-Mail(s) gefunden, aber ohne PDF-Anhang – " +
                        "darin steckt keine Fahrkarte als Datei."
                    r.bahnMails == 0 -> "${r.checked} Mail(s) geprüft, keine davon von der Bahn."
                    else -> "Alle Fahrkarten sind aktuell."
                }
                _state.update { it.copy(busy = null, tickets = tickets, message = message) }
            } catch (e: Exception) {
                fail(e)
            }
        }
    }

    fun openTicket(entry: TicketEntry, fileIndex: Int = 0) {
        val name = entry.files.getOrNull(fileIndex) ?: return
        _state.update { it.copy(busy = "Öffne Fahrkarte …\nBeim ersten Mal dauert die Barcode-Suche ein paar Sekunden.") }
        viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.Default) { TicketRenderer.render(ticketStore.file(name)) }
                rendered.value = result
                _state.update { it.copy(busy = null) }
                push(Mode.TicketView(entry, fileIndex))
            } catch (e: Exception) {
                fail(e)
            }
        }
    }

    /** Fragt erst nach, bevor ein Ticket gelöscht wird. */
    fun confirmDelete(entry: TicketEntry) = push(Mode.ConfirmDelete(entry))

    fun deleteTicket(entry: TicketEntry) {
        viewModelScope.launch {
            val tickets = withContext(Dispatchers.IO) {
                ticketStore.delete(entry)
                ticketStore.tickets()
            }
            rendered.value = null
            // Rückfrage und ggf. die geöffnete Ticket-Ansicht schließen → zurück zur Liste.
            _state.update { s ->
                val stack = s.stack.filterNot {
                    it is Mode.ConfirmDelete || (it is Mode.TicketView && it.entry.uid == entry.uid)
                }
                s.copy(tickets = tickets, stack = stack, message = "Ticket gelöscht.")
            }
        }
    }

    // ---------- Einstellungen ----------

    fun openSettings() = push(Mode.Settings)

    /** Wechselt zwischen IMAP und POP3. Ein eingetragener Port wird zurückgesetzt, damit er zum Protokoll passt. */
    fun toggleProtocol() = saveMail { it.copy(protocol = if (it.protocol == MailProtocol.IMAP) MailProtocol.POP3 else MailProtocol.IMAP, port = null) }

    fun toggleSecurity() = saveMail { it.copy(security = if (it.security == MailSecurity.TLS) MailSecurity.STARTTLS else MailSecurity.TLS, port = null) }

    private fun saveMail(change: (MailSettings) -> MailSettings) {
        val updated = change(_state.value.mail)
        _state.update { it.copy(mail = updated) }
        viewModelScope.launch {
            dataStore.edit {
                it[Keys.PROTOCOL] = updated.protocol.name
                it[Keys.SECURITY] = updated.security.name
                if (updated.port == null) it.remove(Keys.PORT) else it[Keys.PORT] = updated.port.toString()
            }
        }
    }

    fun testLogin() {
        viewModelScope.launch {
            val prefs = dataStore.data.first()
            val mail = prefs.mailSettings()
            val password = prefs[Keys.PASSWORD]?.let { CredentialCipher.decrypt(it) }
            if (mail.email.isBlank() || password.isNullOrEmpty()) {
                _state.update { it.copy(message = "Adresse und App-Passwort fehlen noch.") }
                return@launch
            }
            _state.update { it.copy(busy = "Teste Anmeldung bei ${mail.effectiveHost}:${mail.effectivePort} …") }
            try {
                withContext(Dispatchers.IO) { ticketStore.testLogin(mail, password) }
                _state.update { it.copy(busy = null, message = "Anmeldung klappt.") }
            } catch (e: Exception) {
                fail(e)
            }
        }
    }

    fun forgetMailAccess() {
        viewModelScope.launch {
            dataStore.edit {
                listOf(Keys.EMAIL, Keys.PASSWORD, Keys.PROTOCOL, Keys.SECURITY, Keys.HOST, Keys.PORT, Keys.FOLDER)
                    .forEach { key -> it.remove(key) }
            }
            withContext(Dispatchers.IO) { ticketStore.deleteAll() }
            _state.update {
                it.copy(mail = MailSettings(), hasPassword = false, tickets = emptyList(), message = "Zugang und Fahrkarten gelöscht.")
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        api.close()
    }
}
