package com.miniichat

import com.miniichat.util.tr
import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.miniichat.api.ChatMessage
import com.miniichat.api.LlmClient
import com.miniichat.data.AppSettings
import com.miniichat.data.Assistant
import com.miniichat.data.AssistantStore
import com.miniichat.data.Conversation
import com.miniichat.data.ConversationStore
import com.miniichat.data.Message
import com.miniichat.data.ProviderConfig
import com.miniichat.data.ProviderStore
import com.miniichat.data.SettingsRepository
import com.miniichat.util.PromptVars
import com.miniichat.util.newId
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.miniichat.audio.AudioDecoder
import com.miniichat.audio.DictaphoneRecorder
import com.miniichat.audio.FinishedRecording
import com.miniichat.data.Attachment
import com.miniichat.whisper.TranscribeOptions
import com.miniichat.whisper.Transcriber
import com.miniichat.whisper.WhisperModelManager
import java.io.File
import com.miniichat.wiki.WikiIndex
import com.miniichat.wiki.WikiLinker
import com.miniichat.wiki.WikiNote
import com.miniichat.wiki.WikiStore
import com.miniichat.wiki.Frontmatter
import com.miniichat.export.ExportBundle
import com.miniichat.export.ExportConfigStore
import com.miniichat.export.ExportOptions
import com.miniichat.export.ExportPreparer
import com.miniichat.export.ExportProgress
import com.miniichat.export.ExportRegistry
import com.miniichat.export.ExportResult
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.first

/** State of the "AI links" librarian dialog. */
data class AiLinkState(
    val noteId: String,
    val loading: Boolean = true,
    val result: WikiLinker.Result? = null,
    val error: String? = null
)

data class ExportRun(val targetName: String, val done: Int = 0, val total: Int = 0, val current: String = "", val result: ExportResult? = null)

/** UI state of an in-flight local transcription. */
data class TranscriptionUi(
    val attachmentUri: String,
    val label: String,
    val progress: Float = 0f,
    val partial: String = "",
    val phase: String = "transcribing",  // "decoding" | "loading" | "transcribing"
    /** further recordings waiting in the queue */
    val queued: Int = 0
)

class ChatViewModel(app: Application) : AndroidViewModel(app) {

    init { com.miniichat.whisper.WhisperLib.configure(app) }

    private val store = ConversationStore(app)
    val settingsRepo = SettingsRepository(app)
    val providerStore = ProviderStore(app)
    val assistantStore = AssistantStore(app)
    private val client = LlmClient()

    val settings: StateFlow<AppSettings> = settingsRepo.settings
        .stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())

    val providers: StateFlow<List<ProviderConfig>> = providerStore.providersFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val assistants: StateFlow<List<Assistant>> = assistantStore.assistantsFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val conversations: StateFlow<List<Conversation>> = store.conversationsFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    // ── document templates, vocabulary, on-device models ──
    val templateStore = com.miniichat.data.TemplateStore(app)
    /** Resolved template language: "de" or "en". */
    val templateLanguage: StateFlow<String> = settings
        .map { com.miniichat.data.DocTemplates.resolveLanguage(it.templateLanguage, it.language) }
        .stateIn(viewModelScope, SharingStarted.Eagerly,
            com.miniichat.data.DocTemplates.resolveLanguage("auto", "system"))
    val templates: StateFlow<List<com.miniichat.data.DocTemplate>> = templateStore.templatesFlow(templateLanguage)
        .stateIn(viewModelScope, SharingStarted.Eagerly,
            com.miniichat.data.DocTemplates.defaults(templateLanguage.value))

    val vocabStore = com.miniichat.data.VocabStore.get(app)
    val vocabulary: StateFlow<List<com.miniichat.dictation.VocabEntry>> = vocabStore.entries

    init { com.miniichat.llm.LocalLlm.init(app) }
    /** GGUF language models in filesDir/llm. */
    val localModelManager = WhisperModelManager(app, "llm", ".gguf")

    /** Models that can run on this phone: installed files and, once set up, the system's own model. */
    private fun onDeviceModels(): List<String> =
        localModelManager.installed.value.filter { com.miniichat.llm.LlamaLib.cpuSupported } +
            listOf(com.miniichat.llm.SystemModel.ID).filter { com.miniichat.llm.SystemModel.state.value == com.miniichat.llm.SystemModel.State.Ready }

    /** Configured providers plus the virtual "On-device" provider when local models are installed. */
    val allProviders: StateFlow<List<ProviderConfig>> = combine(providers, localModelManager.installed, com.miniichat.llm.SystemModel.state) { list, _, _ ->
        val local = onDeviceModels()
        if (local.isEmpty()) list else list + com.miniichat.llm.LocalLlm.virtualProvider(local)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** What the running request is doing: null, "organizing" (step 1 of 2) or "writing". */
    private val _streamPhase = MutableStateFlow<String?>(null)
    val streamPhase: StateFlow<String?> = _streamPhase.asStateFlow()

    /** In-memory overlay for the message currently being streamed.
     *  Avoids a DataStore write on every token while keeping the UI live. */
    private val _streamingOverlay = MutableStateFlow<Pair<String, String>?>(null)
    /**
     * The answer being written, for the screen. The whole text is formatted again for every update, so
     * they come at most ~12 times a second, less often for long answers; the last one always arrives.
     */
    val streamingOverlay: StateFlow<Pair<String, String>?> = _streamingOverlay
        .transform { v -> emit(v); if (v != null) kotlinx.coroutines.delay(80 + v.second.length / 200L) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val _activeId = MutableStateFlow<String?>(null)
    val activeId: StateFlow<String?> = _activeId.asStateFlow()

    private val _isStreaming = MutableStateFlow(false)
    val isStreaming: StateFlow<Boolean> = _isStreaming.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    private val _toast = MutableStateFlow<String?>(null)
    val toast: StateFlow<String?> = _toast.asStateFlow()

    private val _fetchingModelsFor = MutableStateFlow<String?>(null)
    val fetchingModelsFor: StateFlow<String?> = _fetchingModelsFor.asStateFlow()

    private var streamingJob: Job? = null

    // ---------------- Documents: Word, Excel, PowerPoint, PDF ----------------

    val documentFiles = com.miniichat.documents.DocumentFiles(app)
    private val _openDocument = MutableStateFlow<com.miniichat.ui.OpenDocument?>(null)
    val openDocument: StateFlow<com.miniichat.ui.OpenDocument?> = _openDocument.asStateFlow()
    private var documentJob: Job? = null

    /** A file picked for the chat: a copy goes into the draft, so that it can be read later and offline. */
    fun attachFile(uri: android.net.Uri) {
        val key = draftKey()
        viewModelScope.launch {
            keepFile(uri)?.let { att -> updateDraft(key) { it.copy(attachments = it.attachments + att) } }
        }
    }

    private suspend fun keepFile(uri: android.net.Uri): Attachment? = try {
        withContext(Dispatchers.IO) { documentFiles.keep(uri) }
    } catch (e: kotlinx.coroutines.CancellationException) { throw e
    } catch (e: com.miniichat.util.AttachmentTooLargeException) {
        showToast(getApplication<Application>().getString(R.string.attachment_too_large, (e.limitBytes / 1024 / 1024).toInt())); null
    } catch (e: Exception) {
        com.miniichat.util.AppLog.e("attachFile failed", e)
        showToast(getApplication<Application>().getString(R.string.doc_gone)); null
    }

    /** True for files the reader can show. */
    fun isDocument(uri: android.net.Uri): Boolean = com.miniichat.documents.DocKind.of(displayName(uri).orEmpty(),
        runCatching { getApplication<Application>().contentResolver.getType(uri) }.getOrNull().orEmpty()) != null

    /** Opened or shared from another app, for example an attachment in the mail app. */
    fun openDocumentUri(uri: android.net.Uri) {
        viewModelScope.launch { keepFile(uri)?.let { openAttachment(it, inChat = false) } }
    }

    fun openAttachment(att: Attachment, inChat: Boolean = true) {
        val kind = com.miniichat.documents.DocKind.of(att.name, att.mimeType) ?: return
        readDocument(com.miniichat.ui.OpenDocument(att.name, null, kind, inChat = inChat)) { documentFiles.fileOf(att) }
    }

    /** An attachment of a mail note or another wiki file. */
    fun openDocumentFile(file: File) {
        val kind = com.miniichat.documents.DocKind.of(file.name) ?: return
        readDocument(com.miniichat.ui.OpenDocument(file.name, null, kind)) { file.takeIf { it.exists() } }
    }

    private fun readDocument(start: com.miniichat.ui.OpenDocument, find: () -> File?) {
        documentJob?.cancel()
        _openDocument.value = start
        documentJob = viewModelScope.launch {
            val file = withContext(Dispatchers.IO) { find() }
            if (file == null) { _openDocument.value = start.copy(problem = com.miniichat.ui.OpenDocument.Problem.GONE); return@launch }
            // the pages of a PDF are there at once, its text follows
            showDocument(start.copy(file = file), file)
        }
    }

    private suspend fun showDocument(base: com.miniichat.ui.OpenDocument, readable: File) {
        val pdf = base.kind == com.miniichat.documents.DocKind.PDF
        // show the pages at once: reading the text of a long PDF takes a while
        if (pdf && withContext(Dispatchers.IO) { documentFiles.canDraw(readable) }) _openDocument.value = base.copy(pages = readable)
        try {
            // a PDF whose text can't be read may still have pages that can be drawn, a locked one has none
            val doc = kotlinx.coroutines.runInterruptible(Dispatchers.IO) { com.miniichat.documents.DocumentReader.read(readable) }
            _openDocument.value = base.copy(document = doc, pages = readable.takeIf { pdf })
        } catch (e: com.miniichat.documents.UnreadableDocument) {
            com.miniichat.util.AppLog.e("document not readable", e)
            _openDocument.value = when {
                e.password && pdf -> base.copy(problem = com.miniichat.ui.OpenDocument.Problem.PASSWORD)
                e.password -> base.copy(problem = com.miniichat.ui.OpenDocument.Problem.LOCKED_OFFICE)
                pdf -> base.copy(pages = readable, document = com.miniichat.documents.Document(base.kind, emptyList()))
                else -> base.copy(problem = com.miniichat.ui.OpenDocument.Problem.UNREADABLE)
            }
        }
    }

    fun unlockDocument(password: String) {
        val cur = _openDocument.value ?: return
        val file = cur.file ?: return
        documentJob?.cancel()
        _openDocument.value = cur.copy(problem = null)
        documentJob = viewModelScope.launch {
            val open = withContext(Dispatchers.IO) {
                runCatching { documentFiles.unlock(file, password) }.onFailure { com.miniichat.util.AppLog.e("unlock failed", it) }
            }
            val copy = open.getOrNull()
            when {
                open.isFailure -> _openDocument.value = cur.copy(problem = com.miniichat.ui.OpenDocument.Problem.UNREADABLE)
                copy == null -> _openDocument.value = cur.copy(problem = com.miniichat.ui.OpenDocument.Problem.WRONG_PASSWORD)
                else -> showDocument(cur.copy(problem = null), copy)
            }
        }
    }

    fun closeDocument() {
        documentJob?.cancel()
        _openDocument.value = null
        viewModelScope.launch(Dispatchers.IO) { documentFiles.forgetUnlocked() }
    }

    /** The open document as the attachment of a new chat. An unlocked PDF goes along without its password. */
    fun askAboutDocument(onReady: () -> Unit) {
        val cur = _openDocument.value ?: return
        val file = cur.pages ?: cur.file ?: return
        viewModelScope.launch {
            val att = runCatching { withContext(Dispatchers.IO) { file.inputStream().use { documentFiles.keep(it, cur.name, cur.kind.mimeType) } } }
                .onFailure { com.miniichat.util.AppLog.e("askAboutDocument failed", it); showToast(getApplication<Application>().getString(R.string.doc_unreadable)) }
                .getOrNull() ?: return@launch
            closeDocument()
            val id = newConversation()
            updateDraft(draftKey(id)) { it.copy(attachments = it.attachments + att) }
            onReady()
        }
    }

    /** Files of deleted chats. Skipped when some chats can't be read: then nobody knows what is unused. */
    private fun deleteUnusedFiles() {
        viewModelScope.launch(Dispatchers.IO) {
            documentFiles.forgetUnlocked()
            val chats = store.completeSnapshot() ?: return@launch
            val used = (chats.flatMap { c -> c.messages.flatMap { it.attachments } } +
                com.miniichat.data.DraftRepository.drafts.value.values.flatMap { it.attachments })
                .mapNotNull { android.net.Uri.parse(it.uri).path }.toSet()
            documentFiles.deleteUnused(used)
        }
    }

    // ---------------- Search index over notes, mails, documents and chats ----------------

    val embeddingModels = WhisperModelManager(app, "embed", ".gguf")
    private val searchIndex = com.miniichat.search.SearchIndex(com.miniichat.search.VectorDb(app),
        com.miniichat.search.Embedder { embeddingModels.fileFor(com.miniichat.search.Embedder.FILE) })
    val searchState: StateFlow<com.miniichat.search.IndexState> = searchIndex.state
    private val indexRestart = MutableStateFlow(0)
    /** The user asked to read everything; stays until that is done, also when a change interrupts it. */
    @Volatile private var readAllRequested = false

    /** Follows every change of notes and chats; started once everything is loaded. */
    private fun startIndexing() {
        viewModelScope.launch(Dispatchers.IO) {
            projectStore.load()
            val data = combine(wikiStore.notes, projectStore.projects, projectStore.items) { _, _, _ -> }
            kotlinx.coroutines.flow.combine(data, store.conversationsFlow, embeddingModels.installed,
                settingsRepo.settings.map { it.searchInChat }.distinctUntilChanged(), indexRestart) { _, _, _, on, _ -> on }
                .collectLatest { on ->
                    if (!on) { searchIndex.free(); return@collectLatest }
                    if (!readAllRequested) kotlinx.coroutines.delay(4000)   // a reply being written changes the chat all the time
                    try {
                        val all = readAllRequested
                        // null: some chats can't be read; index the others and throw nothing of the unreadable ones away
                        val complete = store.completeSnapshot()
                        val chats = complete ?: store.snapshot()
                        val empty = searchIndex.read(indexEntries(wikiStore.notes.value, chats), retryEmpty = all,
                            keep = { complete == null && (it.startsWith("chat:") || it.startsWith("file:")) })
                        if (all) { readAllRequested = false; reportReadAll(empty) }
                        searchIndex.computeVectors {
                            _isStreaming.value || transcription.value != null || DictaphoneRecorder.state.value.file != null
                        }
                    } catch (e: kotlinx.coroutines.CancellationException) { throw e
                    } catch (e: Exception) {
                        com.miniichat.util.AppLog.e("search index", e)
                        if (readAllRequested) { readAllRequested = false; showToast(getApplication<Application>().getString(R.string.search_read_all_failed)) }
                    }
                }
        }
    }

    private fun indexEntries(notes: List<WikiNote>, chats: List<Conversation>): List<com.miniichat.search.SearchIndex.Entry> {
        val projects = projectStore.projects.value
        val folders = projects.associate { it.folder to it.id }
        val noteEntries = notes.filter { !isHub(it) }.map { n ->
            val project = n.extra[com.miniichat.projects.ProjectHub.PROJECT_KEY]
                ?: folders.entries.filter { (f, _) -> n.folder == f || n.folder.startsWith("$f/") }.maxByOrNull { it.key.length }?.value
            com.miniichat.search.SearchIndex.Entry(com.miniichat.search.Source("note:${n.id}", n.title, project, "${n.body.length}-${n.body.hashCode()}")) {
                com.miniichat.plan.PlanSources.noteText(n.body)
            }
        }
        val chatEntries = chats.filter { it.messages.isNotEmpty() }.map { c ->
            com.miniichat.search.SearchIndex.Entry(com.miniichat.search.Source("chat:${c.id}", c.title, c.projectId, com.miniichat.search.ChatText.version(c))) {
                com.miniichat.search.ChatText.of(c)
            }
        }
        val fileEntries = chats.flatMap { c -> c.messages.flatMap { it.attachments }.filter { isDocument(it) }.map { fileEntry(it, c.projectId) } }
        // files of notes and downloaded mails, unless their whole text is in the note
        val noteFiles = notes.filter { !isHub(it) }.zip(noteEntries).flatMap { (n, entry) ->
            com.miniichat.search.NoteFiles.of(n.body).mapNotNull { name ->
                val file = wikiStore.assetFile(name).takeIf { it.isFile } ?: return@mapNotNull null
                Attachment(type = "file", uri = android.net.Uri.fromFile(file).toString(), mimeType = "", name = name, sizeBytes = file.length())
                    .takeIf { isDocument(it) }?.let { fileEntry(it, entry.source.projectId) }
            }
        }
        return noteEntries + chatEntries + (fileEntries + noteFiles).distinctBy { it.source.id } +
            com.miniichat.search.ProjectText.entries(projects, projectStore.items.value)
    }

    /** Attachments with text: Office, PDF and plain text files. */
    private fun isDocument(att: Attachment) = att.type == "file" &&
        (com.miniichat.documents.DocKind.of(att.name, att.mimeType) != null || com.miniichat.documents.TextFile.matches(att.name, att.mimeType))

    private fun fileEntry(att: Attachment, projectId: String?) = com.miniichat.search.SearchIndex.Entry(
        com.miniichat.search.Source("file:${att.uri}", att.name, projectId, "1-${att.sizeBytes}")) { documentFiles.fullText(att).orEmpty() }

    /**
     * Passages that fit the message: in a project from that project, otherwise from everything.
     * The chat itself, its documents and the page being updated are part of the request already.
     */
    private suspend fun findPassages(message: Message, conv: Conversation?, project: com.miniichat.projects.Project?, maxChars: Int): List<com.miniichat.search.Passage> = try {
        // "and what does it cost?" needs the question before
        val before = conv?.messages?.lastOrNull { it.role == "user" && it.id != message.id }?.content.orEmpty()
        val query = if (message.content.length < 60) (before.take(300) + "\n" + message.content).trim() else message.content.take(1500)
        val skip = setOf("chat:${conv?.id}", "note:${conv?.updatesNoteId}") +
            (conv?.messages.orEmpty().flatMap { it.attachments } + message.attachments).map { "file:${it.uri}" } +
            project?.let { com.miniichat.search.ProjectText.inPrompt(it, projectStore.items.value) }.orEmpty()
        val all = searchIndex.sources()
        val scope = project?.takeIf { it.id != com.miniichat.projects.INBOX_ID }?.id
        // a slow phone must not hold up the answer
        kotlinx.coroutines.withTimeoutOrNull(8_000) {
            searchIndex.find(query, maxChars) { id -> id !in skip && (scope == null || all[id]?.projectId == scope) }
        }.orEmpty()
    } catch (e: kotlinx.coroutines.CancellationException) { throw e
    } catch (e: Exception) { com.miniichat.util.AppLog.e("search failed", e); emptyList() }

    /** The text of an attached document; of one that is too long its beginning and what fits the question. */
    private suspend fun documentText(att: Attachment, question: String, max: Int): String {
        val text = documentFiles.textOf(att, Int.MAX_VALUE)
        if (text.length <= max) return text
        val start = text.take(max / 4)
        val passages = try {
            searchIndex.ensure(fileEntry(att, conversations.value.firstOrNull { c -> c.messages.any { m -> att in m.attachments } }?.projectId), 10_000)
            searchIndex.find(question, max - start.length, relevantOnly = false) { it == "file:${att.uri}" }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e
        } catch (e: Exception) { com.miniichat.util.AppLog.e("search in ${att.name}", e); emptyList() }
        if (passages.isEmpty()) return text.take(max) + "\n[…]"
        return tr("(long document: its beginning and the passages that fit the question)\n$start\n[…]\n", "(langes Dokument: der Anfang und die Stellen, die zur Frage passen)\n$start\n[…]\n") +
            passages.sortedBy { it.position }.joinToString("\n[…]\n") { it.text } + "\n[…]"
    }

    /** Reads all notes, downloaded mails, documents, chats, tasks and appointments there are into the vector database, also from before it existed. */
    fun readAllIntoSearchIndex() { readAllRequested = true; indexRestart.value++ }

    private fun reportReadAll(empty: Int) {
        val app = getApplication<Application>()
        val s = searchIndex.state.value
        showToast(app.getString(R.string.search_read_all_done, s.sources, s.passages) +
            if (empty > 0) "\n" + app.getString(R.string.search_read_all_empty, empty) else "")
    }

    fun rebuildSearchIndex() { viewModelScope.launch { searchIndex.rebuild(); indexRestart.value++ } }

    private val _openText = MutableStateFlow<Pair<String, String>?>(null)
    /** Name and content of a text file being shown. */
    val openText: StateFlow<Pair<String, String>?> = _openText.asStateFlow()
    fun closeText() { _openText.value = null }

    /** A source below a reply was tapped. Notes and chats are opened by the screen. */
    fun openSourceFile(source: com.miniichat.data.MessageSource) {
        val uri = source.id.removePrefix("file:")
        val att = conversations.value.firstNotNullOfOrNull { c -> c.messages.firstNotNullOfOrNull { m -> m.attachments.firstOrNull { it.uri == uri } } }
            // a file of a note or a downloaded mail
            ?: android.net.Uri.parse(uri).path?.let { File(it) }?.takeIf { it.isFile && it.parentFile == wikiStore.assetsDir }
                ?.let { Attachment(type = "file", uri = uri, mimeType = "", name = it.name) }
        if (att != null && com.miniichat.documents.TextFile.matches(att.name, att.mimeType)) viewModelScope.launch {
            _openText.value = att.name to withContext(Dispatchers.IO) { documentFiles.textOf(att, 100_000) }
        }
        else if (att != null) openAttachment(att) else showToast(getApplication<Application>().getString(R.string.doc_gone))
    }

    // ---------------- Dictaphone + local speech recognition ----------------

    val modelManager = WhisperModelManager(app)

    init {
        // app-wide services (survive this ViewModel; transcription runs as a foreground service)
        com.miniichat.data.DraftRepository.init(app)
        com.miniichat.whisper.TranscriptionManager.init(app)
        deleteUnusedFiles()
        viewModelScope.launch {
            com.miniichat.whisper.TranscriptionManager.events.collect { e ->
                when (e) {
                    is com.miniichat.whisper.TranscriptionManager.Event.Toast -> _toast.value = e.text
                    is com.miniichat.whisper.TranscriptionManager.Event.Error -> _error.value = e.text
                    is com.miniichat.whisper.TranscriptionManager.Event.Transcribed -> onTranscribed(e.draftKey, e.more)
                }
            }
        }
    }

    val transcription: StateFlow<TranscriptionUi?> = com.miniichat.whisper.TranscriptionManager.state

    // ── drafts: unsent text + attachments per chat (DraftRepository, persisted) ──
    init {
        // reopen the chat that was open before the app was killed (standby, low memory, …)
        com.miniichat.data.DraftRepository.lastActiveId?.let { if (_activeId.value == null) _activeId.value = it }
        viewModelScope.launch { _activeId.collect { com.miniichat.data.DraftRepository.setLastActiveId(it) } }
    }

    fun draftKey(id: String? = _activeId.value): String = id ?: com.miniichat.data.DraftStore.NEW_CHAT

    val draft: StateFlow<com.miniichat.data.Draft> =
        kotlinx.coroutines.flow.combine(_activeId, com.miniichat.data.DraftRepository.drafts) { id, m ->
            m[draftKey(id)] ?: com.miniichat.data.Draft()
        }.stateIn(viewModelScope, SharingStarted.Eagerly, com.miniichat.data.DraftRepository.get(draftKey()))

    private fun updateDraft(key: String = draftKey(), transform: (com.miniichat.data.Draft) -> com.miniichat.data.Draft) =
        com.miniichat.data.DraftRepository.update(key, transform)

    fun setDraftText(text: String) = updateDraft { it.copy(text = text) }
    fun setDraftAttachments(list: List<Attachment>) = updateDraft { it.copy(attachments = list) }

    init {
        // a recording that ended by itself (microphone error, app killed): attach what there is
        DictaphoneRecorder.recover(app)
        viewModelScope.launch {
            DictaphoneRecorder.interrupted.collect { if (it != null) attachInterruptedRecording() }
        }
    }

    private suspend fun attachInterruptedRecording() {
        val s = settingsRepo.settings.first()   // at app start [settings] still holds the defaults
        val r = DictaphoneRecorder.claimInterrupted(getApplication()) ?: return
        r.recording?.let { rec ->
            val key = draftKey()
            val att = recordingToAttachment(rec)
            updateDraft(key) { it.copy(attachments = it.attachments + att) }
            com.miniichat.data.DraftRepository.flush()
            if (s.autoTranscribe && com.miniichat.whisper.TranscriptionManager.hasModel(s.whisperModel))
                com.miniichat.whisper.TranscriptionManager.enqueueTranscription(att, key)
        }
        _error.value = when {
            r.recording == null -> r.error ?: tr("Recording failed", "Aufnahme fehlgeschlagen")
            r.error != null -> tr("The recording stopped early: ${r.error}. Everything up to then is attached to this chat.", "Die Aufnahme wurde vorzeitig beendet: ${r.error}. Alles bis dahin hängt an diesem Chat.")
            else -> tr("The app was closed during a recording. Everything up to then is attached to this chat.", "Die App wurde während einer Aufnahme geschlossen. Alles bis dahin hängt an diesem Chat.")
        }
    }

    /** Send the current draft; it is cleared once the message is stored in the chat (not if sending is refused). */
    fun sendDraft() {
        val key = draftKey()
        val d = com.miniichat.data.DraftRepository.get(key)
        if (d.isEmpty) return
        if (_isStreaming.value) return
        sendMessage(d.text, d.attachments, onStored = { com.miniichat.data.DraftRepository.removeSent(key, d) })
    }

    /** Persist immediately (called when the app goes to background). */
    fun flushDrafts() = com.miniichat.data.DraftRepository.flush()

    fun recordingToAttachment(rec: FinishedRecording): Attachment = Attachment(
        type = "audio",
        uri = android.net.Uri.fromFile(rec.file).toString(),
        mimeType = "audio/wav",
        name = rec.file.name,
        sizeBytes = rec.sizeBytes,
        durationMs = rec.durationMs
    )

    fun hasSpeechModel(): Boolean = com.miniichat.whisper.TranscriptionManager.hasModel(settings.value.whisperModel)

    /** Queue an audio attachment for transcription (runs in the background service). */
    fun transcribe(att: Attachment, key: String = draftKey()) {
        if (!hasSpeechModel()) {
            _error.value = tr("No speech model installed. Open Settings → Speech recognition and download a Whisper model.", "Kein Sprachmodell installiert. Öffne Einstellungen → Spracherkennung und lade ein Whisper-Modell herunter.")
            return
        }
        com.miniichat.whisper.TranscriptionManager.enqueueTranscription(att, key)
    }

    fun cancelTranscription() = com.miniichat.whisper.TranscriptionManager.cancelAll()

    /** Called by the UI when the dictaphone stops: attach to the current draft (+ queue transcription). */
    fun onRecordingFinished(rec: FinishedRecording, autoTranscribe: Boolean) {
        val key = draftKey()
        val att = recordingToAttachment(rec)
        updateDraft(key) { it.copy(attachments = it.attachments + att) }
        com.miniichat.data.DraftRepository.flush()
        if (autoTranscribe && settings.value.autoTranscribe) {
            if (hasSpeechModel()) transcribe(att, key)
            else _toast.value = tr("Recording saved. Install a Whisper model to transcribe it.", "Aufnahme gespeichert. Installiere ein Whisper-Modell, um sie in Text umzuwandeln.")
        }
    }

    /** Import an existing audio file: decode to 16 kHz WAV, attach it, optionally transcribe (background). */
    fun importAudio(uri: android.net.Uri) {
        com.miniichat.whisper.TranscriptionManager.enqueueImport(uri, draftKey())
    }

    fun recordingsUsage(): Pair<Int, Long> {
        val files = DictaphoneRecorder.recordingsDir(getApplication()).listFiles()?.toList().orEmpty()
        return files.size to files.sumOf { it.length() }
    }

    /** Deletes recordings not used by any chat, draft or pending transcription. */
    fun deleteUnusedRecordings() {
        viewModelScope.launch(Dispatchers.IO) {
            val chats = store.completeSnapshot()
            if (chats == null) {
                _error.value = tr("Some chats can't be read, so it is not certain which recordings are unused. Nothing was deleted.", "Einige Chats lassen sich nicht lesen, deshalb ist nicht sicher, welche Aufnahmen unbenutzt sind. Es wurde nichts gelöscht.")
                return@launch
            }
            // unsent drafts and the transcription queue need their recordings as well
            val used = (chats.flatMap { c -> c.messages.flatMap { m -> m.attachments } } +
                com.miniichat.data.DraftRepository.drafts.value.values.flatMap { it.attachments })
                .mapNotNull { android.net.Uri.parse(it.uri).path }.toSet() +
                com.miniichat.whisper.TranscriptionManager.filesInUse() +
                listOfNotNull(DictaphoneRecorder.interrupted.value?.recording?.file?.absolutePath)
            var n = 0
            DictaphoneRecorder.recordingsDir(getApplication()).listFiles()?.forEach { f ->
                if (f.absolutePath !in used && DictaphoneRecorder.state.value.file != f) {
                    if (f.delete()) n++
                }
            }
            _toast.value = tr("Deleted $n unused recordings", "$n unbenutzte Aufnahmen gelöscht")
        }
    }

    // ─────────────────────────────── Wiki ───────────────────────────────

    val wikiStore = WikiStore(File(app.filesDir, "wiki"))
    val wikiNotes: StateFlow<List<WikiNote>> = wikiStore.notes
    val wikiFolders: StateFlow<Set<String>> = wikiStore.folders
    val wikiIndex: StateFlow<WikiIndex> = wikiStore.notes.map { WikiIndex(it) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, WikiIndex(emptyList()))

    /** One-shot navigation request (note id) consumed by AppRoot. */
    private val _openNote = MutableStateFlow<String?>(null)
    val openNote: StateFlow<String?> = _openNote.asStateFlow()
    fun consumeOpenNote() { _openNote.value = null }
    fun requestOpenNote(id: String) { _openNote.value = id }

    private val _aiLink = MutableStateFlow<AiLinkState?>(null)
    val aiLink: StateFlow<AiLinkState?> = _aiLink.asStateFlow()
    private var aiLinkJob: Job? = null

    val exportConfig = ExportConfigStore(app)
    private val _exportRun = MutableStateFlow<ExportRun?>(null)
    val exportRun: StateFlow<ExportRun?> = _exportRun.asStateFlow()
    fun clearExportRun() { _exportRun.value = null }

    /** Completes once the wiki notes are loaded (the project hub sync waits for it). */
    private val wikiLoaded = kotlinx.coroutines.CompletableDeferred<Unit>()

    init {
        viewModelScope.launch { wikiStore.load(); wikiLoaded.complete(Unit); startIndexing() }
    }

    // ─────────────────────────────── Projects ───────────────────────────────

    val projectStore = com.miniichat.projects.ProjectStore.get(File(app.filesDir, "wiki"))
    val projects: StateFlow<List<com.miniichat.projects.Project>> = projectStore.projects
    val projectItems: StateFlow<List<com.miniichat.projects.ProjectItem>> = projectStore.items

    /** One-shot navigation request: open this project ("" = the Today view). */
    private val _openProject = MutableStateFlow<String?>(null)
    val openProject: StateFlow<String?> = _openProject.asStateFlow()
    fun requestOpenProject(id: String) { _openProject.value = id }
    fun consumeOpenProject() { _openProject.value = null }

    /**
     * Names the app gave out itself (Inbox, "New project", the Projects folder) follow the app language.
     * Runs when the language is not the one they were last written in; what the user named stays.
     */
    private suspend fun localizeOwnNames(german: Boolean) {
        val prefs = getApplication<Application>().getSharedPreferences("locale_cache", android.content.Context.MODE_PRIVATE)
        if (prefs.getBoolean("names_german", false) == german) return
        com.miniichat.data.Defaults.folderRenames(german).forEach { (from, to) -> wikiStore.renameFolder(from, to) }
        projectStore.projects.value.forEach { p ->
            val title = com.miniichat.data.Defaults.projectTitle(p.id, p.title, german)
            if (title != p.title) applyProjectUpdate(p, p.copy(title = title, updated = System.currentTimeMillis()))
        }
        prefs.edit().putBoolean("names_german", german).apply()
    }

    init {
        viewModelScope.launch {
            val language = settingsRepo.settings.first().language
            // the mirror can be missing (restored backup)
            if (language != com.miniichat.util.AppLocale.language.value) com.miniichat.util.AppLocale.set(getApplication(), language)
            wikiLoaded.await()
            projectStore.load()
            com.miniichat.util.AppLocale.language.collect { localizeOwnNames(com.miniichat.util.AppLocale.isGerman(it)) }
        }
        viewModelScope.launch {
            wikiLoaded.await()
            projectStore.load()
            // keep the generated hub pages in step with items, project notes and the date

            combine(projectStore.projects, projectStore.items, wikiStore.notes) { p, i, n -> Triple(p, i, n) }
                .debounce(400)
                .collect { (p, i, n) -> syncHubs(p, i, n) }
        }
        viewModelScope.launch {
            // the one scheduled alarm follows every change of items or reminder settings

            combine(projectStore.items, projectStore.projects, settings.map { it.remindersEnabled to it.digestTime }) { _, _, s -> s }
                .debounce(800)
                .collect { com.miniichat.projects.Reminders.reschedule(getApplication<Application>()) }
        }
    }

    private fun isHub(n: WikiNote) = n.extra[com.miniichat.projects.ProjectHub.GENERATED_KEY] == "true" &&
        n.extra[com.miniichat.projects.ProjectHub.TYPE_KEY] == com.miniichat.projects.ProjectHub.TYPE_PROJECT

    /** Knowledge notes of a project: tagged with `project: <id>` or inside its folder. */
    fun projectNotes(p: com.miniichat.projects.Project, notes: List<WikiNote> = wikiStore.notes.value): List<WikiNote> =
        notes.filter { n -> n.id != p.id && !isHub(n) &&
            (n.extra[com.miniichat.projects.ProjectHub.PROJECT_KEY] == p.id || n.folder == p.folder || n.folder.startsWith(p.folder + "/")) }

    private suspend fun syncHubs(
        projects: List<com.miniichat.projects.Project>,
        items: List<com.miniichat.projects.ProjectItem>,
        notes: List<WikiNote>
    ) {
        val today = java.time.LocalDate.now()
        val locale = java.util.Locale.getDefault()
        for (p in projects) {
            val body = com.miniichat.projects.ProjectHub.render(
                p, items.filter { it.projectId == p.id }, projectNotes(p, notes).map { it.title }, today, locale)
            val existing = wikiStore.get(p.id)
            val extra = mapOf(
                com.miniichat.projects.ProjectHub.TYPE_KEY to com.miniichat.projects.ProjectHub.TYPE_PROJECT,
                com.miniichat.projects.ProjectHub.GENERATED_KEY to "true",
                com.miniichat.projects.ProjectHub.PROJECT_KEY to p.id
            )
            if (existing != null && existing.body == body && existing.folder == p.folder && existing.extra == extra) continue
            wikiStore.save(WikiNote(
                id = p.id,
                title = existing?.title ?: wikiStore.uniqueTitle(p.title),
                folder = p.folder,
                tags = (existing?.tags.orEmpty().filter { it != "project" && it != "projekt" } + tr("project", "projekt")).distinct(),
                aliases = existing?.aliases.orEmpty(),
                created = existing?.created ?: p.created,
                source = "project:${p.id}",
                extra = extra,
                body = body
            ))
        }
        // hub pages of deleted projects
        val ids = projects.map { it.id }.toSet()
        notes.filter { isHub(it) && it.id !in ids }.forEach { wikiStore.delete(it.id) }
    }

    fun createProject(title: String, startChat: Boolean = false) {
        viewModelScope.launch {
            val p = projectStore.saveProject(com.miniichat.projects.Project(
                id = WikiStore.newId(), title = WikiNote.sanitizeTitle(title.ifBlank { com.miniichat.data.Defaults.newProject })))
            projectStore.appendLog(p.id, listOf(tr("Project created: ${p.title}", "Projekt angelegt: ${p.title}")))
            if (startChat) openProjectHome(p.id) else _openProject.value = p.id
        }
    }

    /** "New project by voice": a placeholder project whose first chat reply names it. */
    fun newProjectByChat() = createProject(com.miniichat.data.Defaults.newProject, startChat = true)

    /** Open a fresh chat bound to the project. */
    fun startProjectChat(projectId: String) {
        val p = projectStore.project(projectId) ?: return
        viewModelScope.launch {
            val id = newId()
            store.upsert(Conversation(id = id, title = "${p.icon} ${p.title}", projectId = p.id, templateId = ""))
            _activeId.value = id
        }
    }

    /**
     * Open a project the way a new chat opens: reuse its empty chat if there is one (its start screen
     * shows the project overview), otherwise create one. Whatever was typed in a fresh chat moves along.
     */
    fun openProjectHome(projectId: String, record: Boolean = false) {
        val p = projectStore.project(projectId) ?: return
        viewModelScope.launch {
            val fromKey = draftKey()
            val carry = com.miniichat.data.DraftRepository.get(fromKey)
            val fromIsFresh = _activeId.value == null || store.snapshot().none { it.id == _activeId.value }
            val existing = store.snapshot().firstOrNull { it.projectId == p.id && it.messages.isEmpty() }
            val id = existing?.id ?: newId().also {
                store.upsert(Conversation(id = it, title = "${p.icon} ${p.title}", projectId = p.id, templateId = ""))
            }
            if (fromIsFresh && !carry.isEmpty && fromKey != draftKey(id)) {
                com.miniichat.data.DraftRepository.remove(fromKey)
                updateDraft(draftKey(id)) { d -> d.copy(text = (d.text + " " + carry.text).trim(), attachments = d.attachments + carry.attachments) }
            }
            _activeId.value = id
            if (record) _recordRequest.value = true
        }
    }

    /** Things said on the Today screen go into this project (created on first use). */
    fun openInbox(record: Boolean = false) {
        viewModelScope.launch {
            ensureInbox()
            openProjectHome(com.miniichat.projects.INBOX_ID, record)
        }
    }

    /** The Inbox project: where chats go that have no other project yet. */
    private suspend fun ensureInbox(): com.miniichat.projects.Project =
        projectStore.project(com.miniichat.projects.INBOX_ID) ?: projectStore.saveProject(
            com.miniichat.projects.Project(id = com.miniichat.projects.INBOX_ID, title = com.miniichat.data.Defaults.inbox, icon = "📥")
        ).also { projectStore.appendLog(com.miniichat.projects.INBOX_ID, listOf(tr("Project created: Inbox", "Projekt angelegt: Eingang"))) }

    /** Every chat belongs to a project: chats from before that rule move into the Inbox. */
    private suspend fun moveLooseChatsToInbox() {
        val loose = store.snapshot().filter { it.projectId == null }
        if (loose.isEmpty()) return
        val inbox = ensureInbox()
        store.updateAll { if (it.projectId == null) it.copy(projectId = inbox.id) else it }
        projectStore.appendLog(inbox.id, listOf(tr("${loose.size} chats without a project moved here", "${loose.size} Chats ohne Projekt hierher verschoben")))
    }

    /** Move a chat to another project; its title prefix follows. */
    fun moveConversation(id: String, projectId: String) {
        viewModelScope.launch {
            val to = projectStore.project(projectId) ?: return@launch
            store.update(id) { c ->
                val from = c.projectId?.let { projectStore.project(it) }
                val oldPrefix = from?.let { "${it.icon} ${it.title}" }
                val rest = if (oldPrefix != null && c.title.startsWith(oldPrefix)) c.title.removePrefix(oldPrefix).trimStart(' ', '·') else c.title
                c.copy(projectId = to.id, title = if (rest.isBlank()) "${to.icon} ${to.title}" else "${to.icon} ${to.title} · $rest")
            }
            showToast(getApplication<Application>().getString(R.string.chat_moved_to, "${to.icon} ${to.title}"))
        }
    }

    // ---- MCP connections: Outline, Kaneo and other servers ----------------------------------
    // Company servers are often only reachable on the company Wi-Fi: syncing is started by hand
    // ("Sync now"); servers can opt in to also sync when the app opens and they answer.

    val connections = com.miniichat.mcp.Connections(app)
    val mcpServers: StateFlow<List<com.miniichat.mcp.McpServerConfig>> = connections.servers
    private val syncLock = kotlinx.coroutines.sync.Mutex()
    private val _syncing = MutableStateFlow(false)
    val syncing: StateFlow<Boolean> = _syncing.asStateFlow()

    /** One-shot: open this URL in the browser (OAuth sign-in). */
    private val _browserRequest = MutableStateFlow<String?>(null)
    val browserRequest: StateFlow<String?> = _browserRequest.asStateFlow()
    fun consumeBrowserRequest() { _browserRequest.value = null }

    init {
        viewModelScope.launch {
            connections.load()
            wikiLoaded.await()
            projectStore.load()
            moveLooseChatsToInbox()
            // Kaneo is never synced by itself: its changes are reviewed first
            val auto = connections.servers.value.filter { it.enabled && it.autoSync && it.syncs && it.signedIn && it.kind != com.miniichat.mcp.McpKind.KANEO }
            if (auto.isNotEmpty()) syncServers(auto.map { it.id }, quiet = true)
        }
    }

    /**
     * The company login (Authentik) must be passed first. Asked as username + password (the app logs in
     * by itself); the web window is the fallback. After the login, [retry] runs.
     */
    data class GatewayLoginRequest(
        val url: String, val retry: () -> Unit,
        val user: String = "", val password: String = "",
        val error: String? = null, val needsCode: Boolean = false, val busy: Boolean = false,
        /** Show the web login window instead. */
        val window: Boolean = false
    )
    private val _gatewayLogin = MutableStateFlow<GatewayLoginRequest?>(null)
    val gatewayLogin: StateFlow<GatewayLoginRequest?> = _gatewayLogin.asStateFlow()

    /** The web window is done (or cancelled), or the dialog was cancelled. */
    fun finishGatewayLogin(ok: Boolean) {
        val r = _gatewayLogin.value ?: return
        _gatewayLogin.value = null
        if (ok) r.retry()
    }

    /** The web window shows [page]: null when the server lets the app through now, otherwise the reason. */
    suspend fun checkGatewayWindow(url: String, page: String): String? =
        runCatching { connections.webLoginDone(url, page) }.getOrElse { it.message ?: it.javaClass.simpleName }
            ?.also { com.miniichat.util.AppLog.e("company login window: $it") }

    fun openGatewayLoginWindow() { _gatewayLogin.value = _gatewayLogin.value?.copy(window = true) }

    /** Log in with what the user typed (and the one-time code, when Authentik asked for one). */
    fun submitGatewayLogin(user: String, password: String, code: String?) {
        val r = _gatewayLogin.value ?: return
        _gatewayLogin.value = r.copy(user = user, password = password, busy = true, error = null)
        viewModelScope.launch {
            runCatching { connections.authentikLogin(r.url, user, password, code) }
                .onSuccess { _gatewayLogin.value = null; r.retry() }
                .onFailure { e -> gatewayLoginFailed(r.copy(user = user, password = password), e) }
        }
    }

    private fun gatewayLoginFailed(r: GatewayLoginRequest, e: Throwable) {
        com.miniichat.util.AppLog.e("company login", e)
        val needsCode = e is com.miniichat.mcp.AuthentikLogin.NeedsCode
        _gatewayLogin.value = r.copy(busy = false, needsCode = needsCode || r.needsCode,
            error = if (needsCode) null else (e.message ?: e.javaClass.simpleName))
    }

    /** Show the error, or log in to the company login when that is what is missing (once, not in a loop). */
    private fun connectionFailed(id: String, e: Throwable, afterLogin: Boolean, retry: () -> Unit) {
        if (e !is com.miniichat.mcp.McpGatewayLogin || afterLogin) {
            showToast(describeMcpError(connections.server(id)?.name, e)); return
        }
        // without asking first: the saved login (the session only ran out), a moved address, a web session
        val (user, password) = connections.savedAuthentik() ?: ("" to "")
        val r = GatewayLoginRequest(e.url, retry, user = user, password = password)
        viewModelScope.launch {
            runCatching { connections.authentikLogin(e.url, user, password) }
                .onSuccess { retry() }
                .onFailure { err -> if (err is com.miniichat.mcp.AuthentikLogin.NeedsLogin) _gatewayLogin.value = r else gatewayLoginFailed(r, err) }
        }
    }

    fun forgetGatewayLogin() = connections.forgetAuthentik()

    fun saveServer(s: com.miniichat.mcp.McpServerConfig) { viewModelScope.launch { connections.save(s) } }
    fun deleteServer(id: String) { viewModelScope.launch { connections.delete(id) } }

    fun testServer(id: String, afterLogin: Boolean = false) {
        viewModelScope.launch {
            val r = connections.test(id)
            val srv = connections.server(id)
            r.onSuccess { t -> showToast(if (srv?.api == true) "✓ ${srv.name}: ${srv.lastStatus}" else tr("✓ ${srv?.name}: ${t.size} tools", "✓ ${srv?.name}: ${t.size} Werkzeuge")) }
                .onFailure { e ->
                    // only the browser sign-in is missing: start it right away
                    if (e is com.miniichat.mcp.McpAuthRequired && e !is com.miniichat.mcp.McpGatewayLogin &&
                        srv != null && !srv.api && srv.auth == com.miniichat.mcp.McpAuthType.OAUTH) signInServer(id, afterLogin)
                    else connectionFailed(id, e, afterLogin) { testServer(id, true) }
                }
        }
    }

    fun signInServer(id: String, afterLogin: Boolean = false) {
        viewModelScope.launch {
            runCatching { connections.beginSignIn(id) }
                .onSuccess { _browserRequest.value = it }
                .onFailure { connectionFailed(id, it, afterLogin) { signInServer(id, true) } }
        }
    }

    /** miniichat://oauth/callback?code=…&state=… */
    fun completeSignIn(uri: android.net.Uri) {
        viewModelScope.launch {
            runCatching { connections.completeSignIn(uri.getQueryParameter("code"), uri.getQueryParameter("state"), uri.getQueryParameter("error")) }
                .onSuccess { s -> showToast("✓ ${s.name}"); connections.test(s.id) }
                .onFailure { showToast(describeMcpError(null, it)) }
        }
    }

    fun loadKaneoWorkspaces(id: String, afterLogin: Boolean = false, onResult: (List<Pair<String, String>>) -> Unit) {
        viewModelScope.launch {
            runCatching { connections.kaneoWorkspaces(id) }
                .onSuccess(onResult)
                .onFailure { connectionFailed(id, it, afterLogin) { loadKaneoWorkspaces(id, true, onResult) } }
        }
    }

    // ---- which project belongs to which Kaneo project / Outline section ----

    data class LinkServer(
        val id: String, val name: String, val kind: com.miniichat.mcp.McpKind,
        /** Outline: where projects without their own place go. */
        val defaultName: String,
        val targets: Map<String, com.miniichat.mcp.sync.ProjectTarget>,
        /** null: not loaded (yet). */
        val sections: List<com.miniichat.mcp.sync.RemoteSection>? = null,
        val loading: Boolean = false,
        val error: String? = null
    )
    private val _links = MutableStateFlow<List<LinkServer>?>(null)
    val links: StateFlow<List<LinkServer>?> = _links.asStateFlow()

    fun openLinks() {
        val servers = connections.servers.value.filter { it.enabled && it.syncs }
        _links.value = servers.map { s ->
            val state = com.miniichat.mcp.sync.FileSyncState(connections.stateFile(s.id))
            LinkServer(s.id, s.name, s.kind, s.outlineCollection.ifBlank { "MiniiChat" },
                projectStore.projects.value.associate { it.id to com.miniichat.mcp.sync.ProjectLinks.get(s.kind, state, it.id) }, loading = true)
        }
        // one after the other: each may need the company login
        viewModelScope.launch { servers.forEach { loadSections(it.id) } }
    }

    fun closeLinks() { _links.value = null }

    private fun updateLinks(id: String, f: (LinkServer) -> LinkServer) {
        _links.value = _links.value?.map { if (it.id == id) f(it) else it }
    }

    private suspend fun loadSections(id: String): Throwable? {
        updateLinks(id) { it.copy(loading = true, error = null) }
        val r = runCatching { connections.sections(id) }
        updateLinks(id) { it.copy(loading = false, sections = r.getOrNull() ?: it.sections, error = r.exceptionOrNull()?.let { e -> describeMcpError(null, e) }) }
        return r.exceptionOrNull()
    }

    /** "Try again": this time with the company login when that is what is missing. */
    fun retryLinks(id: String, afterLogin: Boolean = false) {
        viewModelScope.launch { loadSections(id)?.let { e -> connectionFailed(id, e, afterLogin) { retryLinks(id, true) } } }
    }

    fun loadOutlinePages(id: String, collectionId: String, onResult: (List<com.miniichat.mcp.sync.RemoteSection>) -> Unit) {
        viewModelScope.launch {
            runCatching { connections.outlinePages(id, collectionId) }.onSuccess(onResult)
                .onFailure { showToast(describeMcpError(null, it)); onResult(emptyList()) }
        }
    }

    fun setProjectTarget(serverId: String, projectId: String, target: com.miniichat.mcp.sync.ProjectTarget) {
        val s = connections.server(serverId) ?: return
        if (!syncLock.tryLock()) { showToast(getApplication<Application>().getString(R.string.sync_running)); return }
        try {
            closeKaneoReview()   // it was compared with the old link
            val state = com.miniichat.mcp.sync.FileSyncState(connections.stateFile(serverId))
            com.miniichat.mcp.sync.ProjectLinks.set(s.kind, state, projectId, target)
            state.save()
            updateLinks(serverId) { it.copy(targets = it.targets + (projectId to com.miniichat.mcp.sync.ProjectLinks.get(s.kind, state, projectId))) }
        } finally { syncLock.unlock() }
    }

    /** "Sync now": all sync servers or one. Outline syncs right away; Kaneo opens the review. */
    fun syncNow(serverId: String? = null) {
        val servers = connections.servers.value.filter { it.enabled && it.syncs && (serverId == null || it.id == serverId) }
        if (servers.isEmpty()) { showToast(getApplication<Application>().getString(R.string.sync_no_servers)); return }
        val (kaneo, other) = servers.partition { it.kind == com.miniichat.mcp.McpKind.KANEO }
        if (other.isNotEmpty()) viewModelScope.launch { syncServers(other.map { it.id }, quiet = false) }
        kaneo.firstOrNull()?.let { startKaneoReview(it.id) }
    }

    // ---- Kaneo: compare, review, apply. Kaneo wins; only chosen phone changes are written there ----

    enum class ReviewPhase { LOADING, READY, APPLYING }
    data class KaneoReviewUi(
        val serverId: String,
        val serverName: String,
        val phase: ReviewPhase,
        val review: com.miniichat.mcp.sync.KaneoReview? = null,
        val error: String? = null,
        /** The project the sync was started from: listed first. */
        val focus: String? = null
    )
    private val _kaneoReview = MutableStateFlow<KaneoReviewUi?>(null)
    val kaneoReview: StateFlow<KaneoReviewUi?> = _kaneoReview.asStateFlow()
    /** The engine and its state between "compare" and "apply" (nothing is saved before apply). */
    private var kaneoSession: Pair<com.miniichat.mcp.sync.KaneoSync, com.miniichat.mcp.sync.FileSyncState>? = null
    private var kaneoJob: kotlinx.coroutines.Job? = null

    fun hasKaneo(): Boolean = connections.servers.value.any { it.enabled && it.kind == com.miniichat.mcp.McpKind.KANEO }

    fun startKaneoReview(serverId: String? = null, focus: String? = null) {
        val s = connections.servers.value.firstOrNull { it.enabled && it.kind == com.miniichat.mcp.McpKind.KANEO && (serverId == null || it.id == serverId) }
            ?: run { showToast(getApplication<Application>().getString(R.string.sync_no_servers)); return }
        kaneoJob?.cancel()
        _kaneoReview.value = KaneoReviewUi(s.id, s.name, ReviewPhase.LOADING, focus = focus)
        kaneoJob = viewModelScope.launch {
            try {
                val state = com.miniichat.mcp.sync.FileSyncState(connections.stateFile(s.id))
                val conn = connections.connection(s)
                val engine = com.miniichat.mcp.sync.KaneoSync(conn.caller, state, s.kaneoWorkspaceId)
                val review = engine.compare(projectStore.projects.value, projectStore.items.value)
                kaneoSession = engine to state
                connections.update(s.id) { it.copy(lastReachable = System.currentTimeMillis()) }
                _kaneoReview.value = KaneoReviewUi(s.id, s.name, ReviewPhase.READY, review, focus = focus)
            } catch (e: kotlinx.coroutines.CancellationException) { throw e
            } catch (e: Exception) {
                com.miniichat.util.AppLog.e("startKaneoReview failed", e)
                _kaneoReview.value = KaneoReviewUi(s.id, s.name, ReviewPhase.READY, error = describeMcpError(null, e), focus = focus)
            }
        }
    }

    fun applyKaneoReview(choices: Map<String, com.miniichat.mcp.sync.Choice>) {
        val ui = _kaneoReview.value ?: return
        val review = ui.review ?: return
        val (engine, state) = kaneoSession ?: return
        if (!syncLock.tryLock()) { showToast(getApplication<Application>().getString(R.string.sync_running)); return }
        _kaneoReview.value = ui.copy(phase = ReviewPhase.APPLYING)
        _syncing.value = true
        viewModelScope.launch {
            try {
                val (r, local) = engine.apply(review, choices)
                local.save.forEach { projectStore.saveItem(it, "⇄ Kaneo: ${it.title}") }
                local.delete.forEach { projectStore.deleteItem(it, "⇄ Kaneo ✗ ${it.title}") }
                val now = System.currentTimeMillis()
                val line = "${ui.serverName}: ${r.summary()}" + (r.errors.firstOrNull()?.let { " — $it" } ?: "")
                connections.update(ui.serverId) { it.copy(lastSync = now, lastReachable = now, lastStatus = line) }
                showToast(line)
                _kaneoReview.value = null
                kaneoSession = null
            } catch (e: Exception) {
                com.miniichat.util.AppLog.e("applyKaneoReview failed", e)
                // what was done before the error is remembered (state is saved below); compare again
                showToast(describeMcpError(ui.serverName, e))
                _kaneoReview.value = ui.copy(phase = ReviewPhase.READY, review = null, error = describeMcpError(null, e))
            } finally {
                runCatching { state.save() }
                _syncing.value = false
                syncLock.unlock()
            }
        }
    }

    fun closeKaneoReview() {
        if (_kaneoReview.value?.phase == ReviewPhase.APPLYING) return
        kaneoJob?.cancel(); kaneoSession = null; _kaneoReview.value = null
    }

    private suspend fun syncServers(ids: List<String>, quiet: Boolean) {
        if (!syncLock.tryLock()) return
        _syncing.value = true
        try {
            val lines = ids.mapNotNull { id -> connections.server(id)?.let { runSync(it, quiet) } }.filterNotNull()
            if (lines.isNotEmpty()) showToast(lines.joinToString("\n"))
        } finally { _syncing.value = false; syncLock.unlock() }
    }

    /** One server; returns the status line (null in quiet mode when nothing happened). */
    private suspend fun runSync(s: com.miniichat.mcp.McpServerConfig, quiet: Boolean): String? {
        val state = com.miniichat.mcp.sync.FileSyncState(connections.stateFile(s.id))
        return try {
            val conn = connections.connection(s)
            val caller = conn.caller
            val report = when (s.kind) {
                com.miniichat.mcp.McpKind.KANEO -> return null   // see startKaneoReview
                com.miniichat.mcp.McpKind.OUTLINE -> {
                    val notes = wikiStore.notes.value
                    val docs = projectStore.projects.value.filter { !it.archived }.flatMap { p ->
                        listOfNotNull(notes.firstOrNull { it.id == p.id }?.let {
                            com.miniichat.mcp.sync.OutlineDoc(p.id, p.id, "${p.icon} ${p.title}".trim(), it.body, true)
                        }) + projectNotes(p, notes).map { n -> com.miniichat.mcp.sync.OutlineDoc(n.id, p.id, n.title, n.body, false) }
                    }
                    com.miniichat.mcp.sync.OutlineSync(caller, state, s.outlineCollection.ifBlank { "MiniiChat" }).sync(docs)
                }
                com.miniichat.mcp.McpKind.OTHER -> return null
            }
            val now = System.currentTimeMillis()
            val line = "${s.name}: ${report.summary()}" + (report.errors.firstOrNull()?.let { " — $it" } ?: "")
            connections.update(s.id) { it.copy(lastSync = now, lastReachable = now, lastStatus = line) }
            if (quiet && report.changed == 0 && report.errors.isEmpty()) null else line
        } catch (e: Exception) {
            com.miniichat.util.AppLog.e("runSync failed", e)
            val line = describeMcpError(s.name, e)
            connections.update(s.id) { it.copy(lastStatus = line) }
            if (quiet && e is com.miniichat.mcp.McpUnreachable) null else line
        } finally {
            runCatching { state.save() }
        }
    }

    fun describeMcpError(name: String?, e: Throwable): String {
        com.miniichat.util.AppLog.e("connection ${name ?: ""}", e)
        val app = getApplication<Application>()
        val who = name?.let { "$it: " } ?: ""
        return who + when (e) {
            is com.miniichat.mcp.McpUnreachable -> app.getString(R.string.mcp_unreachable)
            is com.miniichat.mcp.McpGatewayLogin -> app.getString(R.string.gateway_login_needed) + " (" + e.message?.substringBefore('?') + ")"
            is com.miniichat.mcp.McpAuthRequired -> if (e.message.orEmpty().let { m -> listOf("API key", "Access denied", "API-Schlüssel", "Zugriff verweigert").any { m.startsWith(it) } }) e.message!!
                else app.getString(R.string.mcp_sign_in_needed) + " (" + (e.message ?: "") + ")"
            else -> e.message ?: e.javaClass.simpleName
        }
    }

    // ---- tools in chat ----

    /** A tool call waiting for the user's OK (tools that change data). */
    data class ToolApproval(
        val server: String, val tool: String, val args: String, val destructive: Boolean,
        val answer: kotlinx.coroutines.CompletableDeferred<Int>
    )
    private val _toolApproval = MutableStateFlow<ToolApproval?>(null)
    val toolApproval: StateFlow<ToolApproval?> = _toolApproval.asStateFlow()
    /** 0 = no, 1 = once, 2 = always for this tool. */
    fun answerToolApproval(choice: Int) { _toolApproval.value?.answer?.complete(choice); _toolApproval.value = null }

    private fun toolDefinitions(tools: List<com.miniichat.mcp.Connections.ChatTool>) =
        kotlinx.serialization.json.buildJsonArray {
            tools.forEach { t ->
                add(kotlinx.serialization.json.buildJsonObject {
                    put("type", kotlinx.serialization.json.JsonPrimitive("function"))
                    put("function", kotlinx.serialization.json.buildJsonObject {
                        put("name", kotlinx.serialization.json.JsonPrimitive(t.fnName))
                        put("description", kotlinx.serialization.json.JsonPrimitive("[${t.server.name}] " +
                            (t.tool.title?.let { "$it. " } ?: "") + t.tool.description.take(900)))
                        val schema = t.tool.inputSchema.toMutableMap()
                        schema.remove("\$schema")
                        schema["type"] = kotlinx.serialization.json.JsonPrimitive("object")
                        if (!schema.containsKey("properties")) schema["properties"] = kotlinx.serialization.json.JsonObject(emptyMap())
                        put("parameters", kotlinx.serialization.json.JsonObject(schema))
                    })
                })
            }
        }

    private suspend fun runChatTool(t: com.miniichat.mcp.Connections.ChatTool?, call: com.miniichat.api.ToolCall): Pair<String, String> {
        if (t == null) return tr("Unknown tool ${call.name}", "Unbekanntes Werkzeug ${call.name}") to "✗"
        val args = runCatching {
            kotlinx.serialization.json.Json.parseToJsonElement(call.arguments.ifBlank { "{}" }) as kotlinx.serialization.json.JsonObject
        }.getOrElse { return tr("The arguments were not valid JSON: ${it.message}", "Die Argumente waren kein gültiges JSON: ${it.message}") to "✗" }
        val server = connections.server(t.server.id) ?: t.server
        if (!t.tool.readOnly && t.tool.name !in server.trustedTools) {
            val d = kotlinx.coroutines.CompletableDeferred<Int>()
            val pretty = args.entries.joinToString("\n") { (k, v) ->
                "$k: " + ((v as? kotlinx.serialization.json.JsonPrimitive)?.content ?: v.toString()).take(300)
            }
            _toolApproval.value = ToolApproval(server.name, t.tool.title ?: t.tool.name, pretty, t.tool.destructive, d)
            val choice = try { d.await() } finally { if (_toolApproval.value?.answer === d) _toolApproval.value = null }
            if (choice == 0) return tr("The user declined this tool call. Do not try it again unless asked.", "Der Nutzer hat diesen Werkzeugaufruf abgelehnt. Versuche es nicht erneut, außer er bittet darum.") to "⊘"
            if (choice == 2) connections.update(server.id) { it.copy(trustedTools = (it.trustedTools + t.tool.name).distinct()) }
        }
        return try {
            val r = connections.connection(server).client.callTool(t.tool.name, args)
            ((if (r.isError) tr("Error: ", "Fehler: ") else "") + r.text.ifBlank { tr("(no content)", "(kein Inhalt)") }) to (if (r.isError) "✗" else "✓")
        } catch (e: kotlinx.coroutines.CancellationException) { throw e
        } catch (e: Exception) { describeMcpError(server.name, e) to "✗" }
    }

    // ---- Email import ----------------------------------------------------------------------

    /** An email shared or opened from another app, waiting for the user to pick a project. */
    private val _pendingEmail = MutableStateFlow<com.miniichat.email.Email?>(null)
    val pendingEmail: StateFlow<com.miniichat.email.Email?> = _pendingEmail.asStateFlow()
    fun clearPendingEmail() { _pendingEmail.value = null }

    private suspend fun readEmail(uri: android.net.Uri, fallbackSubject: String? = null, fallbackText: String? = null): com.miniichat.email.Email? =
        withContext(Dispatchers.IO) {
            val bytes = runCatching {
                getApplication<Application>().contentResolver.openInputStream(uri)?.use { it.readBytes() }
            }.getOrNull()
            bytes?.let { com.miniichat.email.EmailParser.parse(it) }
                ?: fallbackText?.takeIf { it.isNotBlank() }?.let { com.miniichat.email.EmailParser.fromShared(fallbackSubject, it) }
                ?: bytes?.takeIf { it.isNotEmpty() }?.let { com.miniichat.email.EmailParser.fromShared(fallbackSubject, String(it, Charsets.UTF_8)) }
        }

    /** Shared .eml file (or a mail app's attachment): ask which project it belongs to. */
    fun receiveEmailUri(uri: android.net.Uri, fallbackSubject: String? = null, fallbackText: String? = null) {
        viewModelScope.launch {
            val email = readEmail(uri, fallbackSubject, fallbackText)
            if (email == null) showToast(getApplication<Application>().getString(R.string.email_import_failed))
            else _pendingEmail.value = email
        }
    }

    /** Mail text shared as plain text. */
    fun receiveEmailText(subject: String?, text: String) {
        _pendingEmail.value = com.miniichat.email.EmailParser.fromShared(subject, text)
    }

    /** "Import email" from a project's menu: the project is already known. */
    fun importEmailUri(uri: android.net.Uri, projectId: String) {
        viewModelScope.launch {
            val email = readEmail(uri)
            if (email == null) showToast(getApplication<Application>().getString(R.string.email_import_failed))
            else importEmail(projectId, email)
        }
    }

    /**
     * Save the email as a note in the project's folder, then hand it to the project chat so the model
     * adds its tasks and appointments and updates the project summary.
     */
    fun importEmail(projectId: String, email: com.miniichat.email.Email) {
        _pendingEmail.value = null
        viewModelScope.launch {
            val p = projectStore.project(projectId) ?: return@launch
            val subject = email.subject.ifBlank { tr("Email", "E-Mail") }
            val header = buildString {
                if (email.from.isNotBlank()) append(tr("**From:** ${email.from}  \n", "**Von:** ${email.from}  \n"))
                if (email.to.isNotBlank()) append(tr("**To:** ${email.to}  \n", "**An:** ${email.to}  \n"))
                if (email.date.isNotBlank()) append(tr("**Date:** ${email.date}  \n", "**Datum:** ${email.date}  \n"))
                if (email.attachments.isNotEmpty()) append(tr("**Attachments:** ", "**Anhänge:** ") + email.attachments.joinToString(", ") + "  \n")
            }
            val note = runCatching {
                wikiStore.save(WikiNote(
                    id = WikiStore.newId(),
                    title = wikiStore.uniqueTitle(WikiNote.sanitizeTitle("✉️ $subject")),
                    folder = p.folder,
                    tags = listOf("email"),
                    source = "email",
                    extra = mapOf(com.miniichat.projects.ProjectHub.PROJECT_KEY to p.id, "type" to "email"),
                    body = (header + "\n" + email.body.trim() + "\n" + saveMailFiles(email)).trim()
                ))
            }.getOrNull()
            note?.let { projectStore.appendLog(p.id, listOf(tr("Email imported: [[${it.title}]]", "E-Mail importiert: [[${it.title}]]"))) }

            // a fresh chat in the project, so the import has its own thread
            val id = newId()
            store.upsert(Conversation(id = id, title = "✉️ ${subject.take(60)}", projectId = p.id, templateId = ""))
            _activeId.value = id
            conversations.first { list -> list.any { it.id == id } }
            val app = getApplication<Application>()
            val text = buildString {
                append(app.getString(R.string.email_import_message)).append("\n\n")
                append(email.asText(8000)).append("\n\n")
                note?.let { append("(${app.getString(R.string.email_import_saved_as)} [[${it.title}]])\n\n") }
                append(app.getString(R.string.email_import_instruction))
            }
            sendMessage(text, mailDocuments(email))
        }
    }

    /** "New project from this email": the subject becomes the title. */
    fun importEmailNewProject(email: com.miniichat.email.Email) {
        _pendingEmail.value = null
        viewModelScope.launch {
            val p = projectStore.saveProject(com.miniichat.projects.Project(
                id = WikiStore.newId(), title = WikiNote.sanitizeTitle(cleanSubject(email.subject).ifBlank { com.miniichat.data.Defaults.newProject })))
            projectStore.appendLog(p.id, listOf(tr("Project created: ${p.title}", "Projekt angelegt: ${p.title}")))
            importEmail(p.id, email)
        }
    }

    /** "Normal chat": the email becomes the draft of a new chat. */
    fun emailToNewChat(email: com.miniichat.email.Email) {
        _pendingEmail.value = null
        val id = newConversation()   // in the Inbox
        updateDraft(draftKey(id)) { d -> d.copy(text = (d.text + "\n\n" + email.asText(8000)).trim()) }
        viewModelScope.launch {
            val files = mailDocuments(email)
            if (files.isNotEmpty()) updateDraft(draftKey(id)) { it.copy(attachments = it.attachments + files) }
        }
    }

    private fun cleanSubject(s: String) =
        s.replace(Regex("^((re|aw|fwd?|wg|sv|antw)\\s*:\\s*)+", RegexOption.IGNORE_CASE), "").trim()

    /** One-shot: the chat screen opens the dictaphone right away (mic tapped on the Today screen). */
    private val _recordRequest = MutableStateFlow(false)
    val recordRequest: StateFlow<Boolean> = _recordRequest.asStateFlow()
    fun consumeRecordRequest() { _recordRequest.value = false }

    fun renameProject(projectId: String, newTitle: String) {
        viewModelScope.launch {
            val p = projectStore.project(projectId) ?: return@launch
            val title = WikiNote.sanitizeTitle(newTitle)
            if (title == p.title) return@launch
            applyProjectUpdate(p, p.copy(title = title, updated = System.currentTimeMillis()))
        }
    }

    /** Save a changed project; a new title also renames its hub page (links follow) and folder. */
    private suspend fun applyProjectUpdate(old: com.miniichat.projects.Project, new: com.miniichat.projects.Project) {
        projectStore.saveProject(new)
        if (old.title != new.title) {
            if (wikiStore.get(old.id) != null) wikiStore.rename(old.id, new.title)
            wikiStore.renameFolder(old.folder, new.folder)
            projectStore.appendLog(new.id, listOf(tr("Renamed: ${old.title} → ${new.title}", "Umbenannt: ${old.title} → ${new.title}")))
            store.snapshot().filter { it.projectId == new.id && it.title.startsWith("${old.icon} ${old.title}") }.forEach { c ->
                store.update(c.id) { it.copy(title = it.title.replaceFirst("${old.icon} ${old.title}", "${new.icon} ${new.title}")) }
            }
        }
    }

    fun setProjectArchived(projectId: String, archived: Boolean) {
        viewModelScope.launch {
            val p = projectStore.project(projectId) ?: return@launch
            projectStore.saveProject(p.copy(archived = archived, updated = System.currentTimeMillis()))
        }
    }

    /** Delete project, items and hub page. Knowledge notes stay in the wiki (folder unchanged). */
    fun deleteProject(projectId: String) {
        viewModelScope.launch {
            if (projectId == com.miniichat.projects.INBOX_ID) return@launch   // the Inbox stays
            projectStore.deleteProject(projectId)
            wikiStore.delete(projectId)
            ensureInbox()
            store.snapshot().filter { it.projectId == projectId }.forEach { c ->
                if (c.messages.isEmpty()) store.delete(c.id) else store.update(c.id) { it.copy(projectId = com.miniichat.projects.INBOX_ID) }
            }
        }
    }

    fun toggleItem(item: com.miniichat.projects.ProjectItem) {
        viewModelScope.launch {
            val now = System.currentTimeMillis()
            if (item.isOpen) projectStore.saveItem(com.miniichat.projects.ProjectActions.complete(item, now), "✓ ${item.title}")
            else projectStore.saveItem(item.copy(status = com.miniichat.projects.ItemStatus.OPEN, completedAt = null, updated = now),
                "↺ ${item.title}")
        }
    }

    fun saveItem(item: com.miniichat.projects.ProjectItem) {
        viewModelScope.launch {
            val isNew = projectStore.item(item.id) == null
            projectStore.saveItem(item.copy(updated = System.currentTimeMillis()),
                (if (isNew) "+ " else "✎ ") + com.miniichat.projects.ProjectActions.describe(item))
        }
    }

    fun deleteItem(item: com.miniichat.projects.ProjectItem) {
        viewModelScope.launch { projectStore.deleteItem(item, "✗ " + com.miniichat.projects.ProjectActions.describe(item)) }
    }

    /** Apply the actions block of a finished project-chat reply and record the changes on the message. */
    private suspend fun applyProjectActions(convId: String, messageId: String, content: String, projectId: String) {
        val parsed = com.miniichat.projects.ProjectActions.extract(content)
        if (!parsed.hadBlock) return
        val project = projectStore.project(projectId) ?: return
        val result = com.miniichat.projects.ProjectActions.apply(
            parsed.actions, project, projectStore.itemsOf(projectId),
            now = System.currentTimeMillis(), today = java.time.LocalDate.now(),
            source = "chat:$convId/$messageId")
        val real = result.changes.filter { it.op != "skip" }
        if (real.any { it.op != "project" })
            projectStore.replaceItems(projectId, result.items, real.filter { it.op != "project" }.map { it.summary })
        if (result.project != project) applyProjectUpdate(project, result.project)
        store.update(convId) { c -> c.copy(messages = c.messages.map {
            if (it.id == messageId) it.copy(projectChanges = result.changes, changesUndone = false, actionsError = parsed.error) else it
        }) }
    }

    /** Undo (or redo) the item changes of one reply. */
    fun setChangesUndone(messageId: String, undone: Boolean) {
        viewModelScope.launch {
            val convId = _activeId.value ?: return@launch
            val conv = store.snapshot().firstOrNull { it.id == convId } ?: return@launch
            val msg = conv.messages.firstOrNull { it.id == messageId } ?: return@launch
            if (msg.changesUndone == undone || msg.projectChanges.isEmpty()) return@launch
            revertChanges(conv.projectId ?: return@launch, msg.projectChanges, undo = undone)
            store.update(convId) { c -> c.copy(messages = c.messages.map { if (it.id == messageId) it.copy(changesUndone = undone) else it }) }
        }
    }

    private suspend fun revertChanges(projectId: String, changes: List<com.miniichat.projects.ItemChange>, undo: Boolean) {
        val project = projectStore.project(projectId) ?: return
        val items = projectStore.itemsOf(projectId)
        val (p, list) = if (undo) com.miniichat.projects.ProjectActions.undo(changes, project, items)
        else {
            // redo: put the "after" states back
            var pr = project
            val map = LinkedHashMap<String, com.miniichat.projects.ProjectItem>().apply { items.forEach { put(it.id, it) } }
            for (c in changes) when {
                c.op == "project" -> c.projectAfter?.let { pr = it }
                c.op == "skip" -> {}
                c.after == null && c.before != null -> map.remove(c.before.id)
                c.after != null -> map[c.after.id] = c.after
            }
            pr to map.values.toList()
        }
        projectStore.replaceItems(projectId, list, changes.filter { it.op != "skip" && it.op != "project" }
            .map { (if (undo) "undo " else "redo ") + it.summary })
        if (p != project) applyProjectUpdate(project, p)
    }

    /** Replies that disappear (regenerate, discard, delete) take their item changes with them. */
    private suspend fun undoChangesOfRemoved(conv: Conversation, kept: List<Message>) {
        val pid = conv.projectId ?: return
        val keptIds = kept.map { it.id }.toSet()
        conv.messages.filter { it.id !in keptIds && it.projectChanges.isNotEmpty() && !it.changesUndone }
            .asReversed().forEach { revertChanges(pid, it.projectChanges, undo = true) }
    }

    /** Project chats send the transcript by themselves once all recordings of the draft are transcribed. */
    private fun onTranscribed(draftKey: String, more: Boolean) {
        if (more || !settings.value.projectAutoSend) return
        if (draftKey != _activeId.value) return
        val conv = conversations.value.firstOrNull { it.id == draftKey } ?: return
        if (conv.projectId == null) return
        viewModelScope.launch {
            // wait for a running answer to finish, then send (the user can still edit while waiting)
            isStreaming.first { !it }
            kotlinx.coroutines.delay(300)
            if (_activeId.value == draftKey && com.miniichat.whisper.TranscriptionManager.queuedCount() == 0) sendDraft()
        }
    }

    /** Unwrap a reply that the model put inside a single ```markdown fence. */
    private fun unwrapFence(md: String): String {
        val t = md.trim()
        val m = Regex("^```(?:markdown|md)?\\s*\\n([\\s\\S]*?)\\n```\\s*$").matchEntire(t)
        return m?.groupValues?.get(1) ?: md
    }

    /**
     * Save an assistant reply as a wiki note:
     * frontmatter/H1 → title/folder/tags, photos of the preceding prompt → assets + embeds,
     * optional raw transcript, then local auto-linking. Saving the same message again updates the note.
     */
    /** Copy an attachment into the wiki assets once (re-saving reuses the same file). */
    private suspend fun assetFor(att: Attachment): String? = runCatching {
        val clean = wikiStore.cleanAssetName(att.name)
        val existing = wikiStore.assetFile(clean)
        if (existing.exists() && (att.sizeBytes <= 0 || existing.length() == att.sizeBytes)) return clean
        getApplication<Application>().contentResolver.openInputStream(android.net.Uri.parse(att.uri))!!.use {
            wikiStore.addAsset(it, att.name)
        }
    }.getOrNull()

    /**
     * Save an assistant reply as a wiki note.
     *  - normal chat: frontmatter/H1 → title/folder/tags; re-saving the same reply updates its note
     *  - chat started with "Add to this page" (updatesNoteId): the reply is the full updated page,
     *    merged into that note so no image, recording or source is lost
     * Photos and recordings from all prompts of the chat are copied into the note.
     */
    fun saveMessageToWiki(messageId: String, archive: Boolean = false) {
        viewModelScope.launch {
            val convId = _activeId.value ?: return@launch
            val conv = store.snapshot().firstOrNull { it.id == convId } ?: return@launch
            val idx = conv.messages.indexOfFirst { it.id == messageId }
            if (idx < 0) return@launch
            val msg = conv.messages[idx]
            val prompts = conv.messages.subList(0, idx).filter { it.role == "user" }
            val s = settings.value
            val source = "chat:$convId/$messageId"
            val target = conv.updatesNoteId?.let { wikiStore.get(it) }
            val existing = target ?: wikiStore.findBySource(source)

            val project = conv.projectId?.let { projectStore.project(it) }
            val text = if (project != null) com.miniichat.projects.ProjectActions.stripForDisplay(msg.content) else msg.content
            val parsed = Frontmatter.toNote(unwrapFence(text), existing?.id ?: WikiStore.newId(), conv.title.ifBlank { tr("Note", "Notiz") })
            var body = if (target != null) com.miniichat.wiki.WikiMerge.mergeUpdate(target.body, parsed.body.trim())
                       else parsed.body.trim()

            val atts = prompts.flatMap { it.attachments }.distinctBy { it.uri }
            if (s.wikiSaveImages) {
                val embeds = atts.filter { it.type == "image" }.mapNotNull { assetFor(it) }.map { "![[$it]]" }
                if (embeds.isNotEmpty()) body = com.miniichat.wiki.WikiMerge.addToSection(body, tr("Images", "Bilder"), embeds, listOf("Images", "Bilder", "Fotos", "Photos"))
            }
            if (s.wikiSaveAudio) {
                val embeds = atts.filter { it.type == "audio" }.mapNotNull { assetFor(it) }.map { "![[$it]]" }
                if (embeds.isNotEmpty()) body = com.miniichat.wiki.WikiMerge.addToSection(body, tr("Recordings", "Aufnahmen"), embeds, listOf("Recordings", "Aufnahmen", "Audio"))
            }
            if (s.wikiSaveTranscript) {
                val tr = atts.filter { !it.transcript.isNullOrBlank() && !body.contains(it.transcript!!.take(60)) }
                for (a in tr) {
                    body = body.trimEnd() + "\n\n> [!quote]- " + tr("Transcript", "Transkript") + " ${a.name}\n" +
                        a.transcript!!.lines().joinToString("\n") { "> $it" } + "\n"
                }
            }

            var note = parsed.copy(
                id = existing?.id ?: parsed.id,
                // an updated page keeps its title (stable [[links]]); new pages get a unique one
                title = when {
                    target != null -> target.title
                    existing != null -> wikiStore.uniqueTitle(parsed.title, existing.id)
                    else -> wikiStore.uniqueTitle(parsed.title)
                },
                folder = when {
                    target != null -> target.folder
                    project != null -> project.folder
                    else -> parsed.folder.ifBlank { existing?.folder ?: s.wikiDefaultFolder }
                },
                extra = if (project != null) parsed.extra + (com.miniichat.projects.ProjectHub.PROJECT_KEY to project.id) else parsed.extra,
                tags = ((existing?.tags ?: emptyList()) + parsed.tags).distinct(),
                aliases = ((existing?.aliases ?: emptyList()) + parsed.aliases).distinct(),
                created = existing?.created ?: System.currentTimeMillis(),
                source = existing?.source?.takeIf { target != null } ?: source,
                body = body
            )
            if (s.wikiAutoLinkOnSave) {
                val (linked, _) = WikiIndex(wikiStore.notes.value.filter { it.id != note.id } + note).autoLink(note.body, note.id)
                note = note.copy(body = linked)
            }
            // back-link to every contributing chat (in-app link; stripped on export)
            val date = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault()).format(java.util.Date(conv.createdAt))
            val chatTitle = conv.title.ifBlank { "Chat" }.replace("[", "(").replace("]", ")")
            note = note.copy(body = com.miniichat.wiki.WikiMerge.addSource(note.body, "Chat: [$chatTitle](miniichat://chat/$convId) · $date"))

            val saved = wikiStore.save(note)
            // from now on this chat continues the same page
            if (project != null) {
                // project chats keep going: no page-update mode, never archived
                store.update(convId) { it.copy(wikiNoteId = saved.id) }
                projectStore.appendLog(project.id, listOf(tr("Note saved: [[${saved.title}]]", "Notiz gespeichert: [[${saved.title}]]")))
                _toast.value = tr("Saved to ${project.title}: ${saved.title}", "In ${project.title} gespeichert: ${saved.title}")
                return@launch
            }
            store.update(convId) { it.copy(wikiNoteId = saved.id, updatesNoteId = saved.id, archived = it.archived || archive) }
            if (archive && _activeId.value == convId) _activeId.value = null
            _toast.value = (if (existing != null) tr("Updated wiki note: ", "Wiki-Notiz aktualisiert: ") else tr("Saved to wiki: ", "Im Wiki gespeichert: ")) + saved.title +
                if (archive) tr(" · chat archived", " · Chat archiviert") else ""
            _openNote.value = saved.id
        }
    }

    /** Start a chat that adds recordings/photos/notes to an existing page. */
    fun continueNoteInChat(noteId: String) {
        val note = wikiStore.get(noteId) ?: return
        viewModelScope.launch {
            val id = newId()
            val pid = note.extra[com.miniichat.projects.ProjectHub.PROJECT_KEY]?.takeIf { projectStore.project(it) != null } ?: ensureInbox().id
            store.upsert(Conversation(id = id, title = "↻ ${note.title}", updatesNoteId = note.id, wikiNoteId = note.id, projectId = pid))
            _activeId.value = id
        }
    }

    /** ✓ Accept: save the reply to the wiki, link the chat, archive it and start a fresh chat. */
    fun acceptReply(messageId: String) = saveMessageToWiki(messageId, archive = true)

    /**
     * ✗ Discard: delete this answer (and anything after it). The prompt stays in the chat and is
     * NOT sent again automatically: the user decides with "Send again" or "Edit prompt".
     * With [feedback] (the user typed what to change and confirmed) it is regenerated with it.
     */
    fun rejectReply(messageId: String, feedback: String? = null) {
        if (_isStreaming.value) return
        viewModelScope.launch {
            val convId = _activeId.value ?: return@launch
            val conv = store.snapshot().firstOrNull { it.id == convId } ?: return@launch
            val idx = conv.messages.indexOfFirst { it.id == messageId }
            if (idx < 0) return@launch
            val userIdx = conv.messages.subList(0, idx).indexOfLast { it.role == "user" }
            if (userIdx < 0) return@launch
            val prompt = conv.messages[userIdx]
            if (feedback.isNullOrBlank()) {
                undoChangesOfRemoved(conv, conv.messages.subList(0, idx))
                store.upsert(conv.copy(messages = conv.messages.subList(0, idx), updatedAt = System.currentTimeMillis()))
                _toast.value = tr("Answer discarded", "Antwort verworfen")
            } else {
                if (sendTarget() == null) return@launch   // the old answer stays
                undoChangesOfRemoved(conv, conv.messages.subList(0, userIdx))
                store.upsert(conv.copy(messages = conv.messages.subList(0, userIdx), updatedAt = System.currentTimeMillis()))
                sendMessage(prompt.content, prompt.attachments, feedback, previous = prompt)
            }
        }
    }

    /** The chat ends with a prompt that has no answer (discarded / stopped / failed). */
    private suspend fun trailingPrompt(): Pair<Conversation, Message>? {
        val convId = _activeId.value ?: return null
        val conv = store.snapshot().firstOrNull { it.id == convId } ?: return null
        val msgs = conv.messages.dropLastWhile { it.role == "assistant" && it.content.isBlank() }
        val last = msgs.lastOrNull()?.takeIf { it.role == "user" } ?: return null
        return conv to last
    }

    /** "Send again": explicitly re-send the unanswered prompt. */
    fun resendLastPrompt() {
        if (_isStreaming.value || sendTarget() == null) return
        viewModelScope.launch {
            val (conv, prompt) = trailingPrompt() ?: return@launch
            store.upsert(conv.copy(messages = conv.messages.takeWhile { it.id != prompt.id }, updatedAt = System.currentTimeMillis()))
            sendMessage(prompt.content, prompt.attachments, previous = prompt)
        }
    }

    /** "Edit prompt": move the unanswered prompt back into the input box. */
    fun editLastPrompt() {
        if (_isStreaming.value) return
        viewModelScope.launch {
            val (conv, prompt) = trailingPrompt() ?: return@launch
            store.upsert(conv.copy(messages = conv.messages.takeWhile { it.id != prompt.id }, updatedAt = System.currentTimeMillis()))
            updateDraft { d ->
                d.copy(
                    text = listOf(prompt.content, d.text).filter { it.isNotBlank() }.joinToString("\n\n"),
                    attachments = (prompt.attachments + d.attachments).distinctBy { it.uri }
                )
            }
        }
    }

    fun archiveConversation(id: String, archived: Boolean = true) {
        viewModelScope.launch {
            store.update(id) { it.copy(archived = archived) }
            if (archived && _activeId.value == id) _activeId.value = null
        }
    }

    /** Open a chat (e.g. from a wiki note's source link), even if archived. */
    fun openConversation(id: String) { _activeId.value = id }

    fun saveNote(note: WikiNote, onSaved: (WikiNote) -> Unit = {}) {
        viewModelScope.launch {
            val old = wikiStore.get(note.id)
            if (old != null && isHub(old)) {
                // generated page: only the title (= project title) can change here
                if (note.title != old.title) renameProject(old.id, note.title)
                if (note.body != old.body) _toast.value = tr("This page is generated from the project's items. Change them in the project chat.", "Diese Seite wird aus den Einträgen des Projekts erzeugt. Ändere sie im Projekt-Chat.")
                return@launch
            }
            if (old != null && old.title != note.title) {
                val n = wikiStore.rename(note.id, note.title)
                if (n > 0) _toast.value = tr("Updated links in $n notes", "Links in $n Notizen aktualisiert")
                val renamed = wikiStore.get(note.id) ?: return@launch
                onSaved(wikiStore.save(note.copy(title = renamed.title)))
            } else onSaved(wikiStore.save(note))
        }
    }

    fun createNote(title: String, folder: String, body: String = "", open: Boolean = true) {
        viewModelScope.launch {
            val n = wikiStore.create(title, folder, body.ifBlank { "# ${WikiNote.sanitizeTitle(title)}\n\n" })
            if (open) _openNote.value = n.id
        }
    }

    fun deleteNote(id: String) { viewModelScope.launch { wikiStore.delete(id) } }
    fun moveNote(id: String, folder: String) { viewModelScope.launch { wikiStore.move(id, folder) } }
    fun createFolder(path: String) { viewModelScope.launch { wikiStore.createFolder(path) } }
    fun renameFolder(from: String, to: String) { viewModelScope.launch { wikiStore.renameFolder(from, to) } }
    fun deleteFolder(path: String) { viewModelScope.launch { wikiStore.deleteFolder(path) } }

    fun toggleTask(noteId: String, line: Int, checked: Boolean) {
        viewModelScope.launch {
            val n = wikiStore.get(noteId) ?: return@launch
            if (isHub(n)) {
                val itemId = n.body.split("\n").getOrNull(line)?.let { com.miniichat.projects.ProjectHub.itemIdOfLine(it) }
                val item = itemId?.let { projectStore.item(it) } ?: return@launch
                if (item.isOpen == checked) toggleItem(item)
                return@launch
            }
            val lines = n.body.split("\n").toMutableList()
            if (line !in lines.indices) return@launch
            lines[line] = lines[line].replaceFirst(Regex("\\[[ xX]]"), if (checked) "[x]" else "[ ]")
            wikiStore.save(n.copy(body = lines.joinToString("\n")))
        }
    }

    /** Local deterministic linking for one note. */
    fun autoLinkNote(id: String) {
        viewModelScope.launch {
            val n = wikiStore.get(id) ?: return@launch
            val (body, count) = wikiIndex.value.autoLink(n.body, id)
            if (count > 0) wikiStore.save(n.copy(body = body))
            _toast.value = if (count > 0) tr("Added $count links", "$count Links hinzugefügt") else tr("No unlinked mentions found", "Keine unverlinkten Erwähnungen gefunden")
        }
    }

    fun autoLinkAll() {
        viewModelScope.launch {
            var total = 0
            for (n in wikiStore.notes.value) {
                val (body, c) = WikiIndex(wikiStore.notes.value).autoLink(n.body, n.id)
                if (c > 0) { wikiStore.save(n.copy(body = body), touch = false); total += c }
            }
            _toast.value = tr("Added $total links across the wiki", "$total Links im ganzen Wiki hinzugefügt")
        }
    }

    /** Ask the configured LLM to propose links/tags/folder for a note (index-based). */
    fun requestAiLinks(noteId: String) {
        val note = wikiStore.get(noteId) ?: return
        val target = resolveLlm() ?: return
        aiLinkJob?.cancel()
        _aiLink.value = AiLinkState(noteId)
        aiLinkJob = viewModelScope.launch {
            try {
                val idx = wikiIndex.value
                val reply = client.complete(
                    target.first, settings.value, target.second,
                    listOf(
                        ChatMessage("system", WikiLinker.SYSTEM_PROMPT),
                        ChatMessage("user", WikiLinker.userPrompt(note, idx, wikiFolders.value))
                    ),
                    temperature = com.miniichat.api.ModelCaps.effectiveTemperature(
                        target.second, 0.2f, target.first.noTemperatureModels),
                    onTemperatureRejected = { markNoTemperature(target.first, target.second) }
                )
                val result = WikiLinker.validate(WikiLinker.parse(reply), note, idx)
                _aiLink.value = AiLinkState(noteId, loading = false, result = result)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                com.miniichat.util.AppLog.e("requestAiLinks failed", e)
                _aiLink.value = AiLinkState(noteId, loading = false, error = e.message ?: tr("Request failed", "Anfrage fehlgeschlagen"))
            }
        }
    }

    fun dismissAiLinks() { aiLinkJob?.cancel(); _aiLink.value = null }

    fun applyAiLinks(accepted: Set<String>, tags: Boolean, folder: Boolean, aliases: Boolean, createStubs: Boolean) {
        val st = _aiLink.value ?: return
        val result = st.result ?: return
        viewModelScope.launch {
            val note = wikiStore.get(st.noteId) ?: return@launch
            val (updated, newOnes) = WikiLinker.apply(note, result, accepted, tags, folder, aliases)
            wikiStore.save(updated)
            if (createStubs) for (t in newOnes) {
                if (wikiIndex.value.resolve(t) == null) {
                    wikiStore.create(t, updated.folder, "# $t\n\n> [!todo] " + tr("Stub created from", "Platzhalter, angelegt aus") + " [[${updated.title}]]\n")
                }
            }
            _aiLink.value = null
            _toast.value = tr("Applied ${accepted.size} suggestions", "${accepted.size} Vorschläge übernommen")
        }
    }

    /** Provider + model for background LLM calls (same resolution as the chat). */
    private fun resolveLlm(): Pair<ProviderConfig, String>? {
        val assistant = activeAssistant()
        val provider = assistant?.preferredProviderId?.let { id -> allProviders.value.firstOrNull { it.id == id } }
            ?: activeProvider()
        val model = assistant?.preferredModel?.takeIf { it.isNotBlank() } ?: settings.value.activeModel
        if (provider == null || model.isBlank()) {
            _error.value = tr("No provider/model configured. Open Settings → Providers.", "Kein Anbieter/Modell eingerichtet. Öffne Einstellungen → Anbieter.")
            return null
        }
        return provider to model
    }

    fun buildExportBundle(ids: List<String>, options: ExportOptions): ExportBundle {
        val idx = wikiIndex.value
        val notes = ids.mapNotNull { idx.byId[it] }
        return ExportPreparer.prepare(notes, idx, options) { name -> wikiStore.assetFile(name).takeIf { it.exists() } }
    }

    fun exportToTarget(targetId: String, ids: List<String>, options: ExportOptions) {
        val target = ExportRegistry.byId(targetId) ?: return
        viewModelScope.launch {
            val cfg = exportConfig.get(targetId)
            val missing = target.missingRequired(cfg)
            if (missing.isNotEmpty()) {
                _error.value = tr("${target.name}: please configure ${missing.joinToString { it.label }} (Settings → Export targets)",
                    "${target.name}: bitte ${missing.joinToString { it.label }} einrichten (Einstellungen → Exportziele)")
                return@launch
            }
            _exportRun.value = ExportRun(target.name, 0, ids.size)
            val bundle = withContext(Dispatchers.IO) { buildExportBundle(ids, options) }
            val result = runCatching {
                target.export(bundle, cfg, ExportConfigStore.stateFor(getApplication(), targetId),
                    ExportProgress { d, t, c -> _exportRun.value = ExportRun(target.name, d, t, c) })
            }.getOrElse { ExportResult(false, it.message ?: tr("Export failed", "Export fehlgeschlagen")) }
            _exportRun.value = ExportRun(target.name, ids.size, ids.size, result = result)
        }
    }

    // transcription is owned by TranscriptionManager (foreground service) and must NOT be
    // cancelled when the screen/ViewModel goes away

    fun selectConversation(id: String?) { _activeId.value = id }

    /** A new chat goes into the Inbox (every chat belongs to a project). */
    fun newConversation(templateId: String = ""): String {
        val id = newId()
        _activeId.value = id
        viewModelScope.launch {
            val inbox = ensureInbox()
            if (store.snapshot().none { it.id == id })
                store.upsert(Conversation(id = id, title = "${inbox.icon} ${inbox.title}", projectId = inbox.id, templateId = templateId))
        }
        return id
    }

    fun deleteConversation(id: String) {
        viewModelScope.launch {
            store.delete(id)
            if (_activeId.value == id) _activeId.value = null
        }
    }

    fun renameConversation(id: String, title: String) {
        viewModelScope.launch { store.rename(id, title) }
    }

    /** Stop pressed: cancel the request. What was generated so far stays; nothing is re-sent. */
    fun stopStreaming() {
        streamingJob?.cancel()
    }

    fun clearError() { _error.value = null }
    fun showToast(msg: String) { _toast.value = msg }
    fun clearToast() { _toast.value = null }

    fun activeProvider(): ProviderConfig? =
        allProviders.value.firstOrNull { it.id == settings.value.activeProviderId }

    // ───────────────────────── templates ─────────────────────────

    /** Template of a chat; a chat that doesn't exist yet uses the current selection. */
    fun templateFor(conv: Conversation?): com.miniichat.data.DocTemplate? {
        val id = conv?.templateId ?: settings.value.activeTemplateId
        return templates.value.firstOrNull { it.id == id }
    }

    /** Choose the document template for the current chat (and as default for new chats). */
    fun selectTemplate(id: String) {
        viewModelScope.launch {
            settingsRepo.update { it.copy(activeTemplateId = id) }
            val convId = _activeId.value ?: return@launch
            if (store.snapshot().any { it.id == convId }) store.update(convId) { it.copy(templateId = id) }
        }
    }

    /** Start a new chat that writes into [templateId]. */
    fun newConversationWithTemplate(templateId: String) {
        newConversation(templateId)
        viewModelScope.launch { settingsRepo.update { it.copy(activeTemplateId = templateId) } }
    }

    fun upsertTemplate(t: com.miniichat.data.DocTemplate) { viewModelScope.launch { templateStore.upsert(t) } }
    fun deleteTemplate(id: String) {
        viewModelScope.launch {
            templateStore.delete(id)
            if (settings.value.activeTemplateId == id) settingsRepo.update { it.copy(activeTemplateId = "") }
        }
    }
    fun resetTemplate(id: String) { viewModelScope.launch { templateStore.resetBuiltIn(id, templateLanguage.value) } }

    // ───────────────────────── vocabulary ─────────────────────────

    fun upsertVocab(e: com.miniichat.dictation.VocabEntry) { viewModelScope.launch { vocabStore.upsert(e) } }
    fun deleteVocab(id: String) { viewModelScope.launch { vocabStore.delete(id) } }
    fun updateVocabVariant(entryId: String, v: com.miniichat.dictation.VocabVariant) {
        viewModelScope.launch { vocabStore.updateVariant(entryId, v) }
    }
    fun deleteVocabVariant(entryId: String, variantId: String) {
        viewModelScope.launch { vocabStore.deleteVariant(entryId, variantId) }
    }
    fun importVocab(text: String) {
        viewModelScope.launch { _toast.value = tr("Added ${vocabStore.importLines(text)} terms", "${vocabStore.importLines(text)} Begriffe hinzugefügt") }
    }

    /**
     * A reference recording of a term was made: transcribe it without glossary help and store
     * what Whisper heard as a variant (that is the mis-recognition to repair later).
     */
    fun addRecordedVariant(entryId: String, language: String, wav: File, onDone: (String?) -> Unit = {}) {
        viewModelScope.launch {
            val heard = runCatching {
                com.miniichat.whisper.TranscriptionManager.transcribeClip(wav, language)
            }.getOrElse { e ->
                _error.value = e.message ?: tr("Transcription failed", "Umwandlung in Text fehlgeschlagen")
                ""
            }.trim().trimEnd('.', '!', '?', ',').trim()
            vocabStore.addVariant(entryId, com.miniichat.dictation.VocabVariant(
                id = newId(), language = language, heardAs = heard, audioFile = wav.name))
            onDone(heard.ifBlank { null })
        }
    }

    // ───────────────────────── on-device models ─────────────────────────

    fun unloadLocalModel() { viewModelScope.launch { com.miniichat.llm.LocalLlm.unload() } }

    fun activeAssistant(): Assistant? =
        assistants.value.firstOrNull { it.id == settings.value.activeAssistantId }

    fun selectModel(providerId: String, model: String) {
        viewModelScope.launch {
            settingsRepo.update { it.copy(activeProviderId = providerId, activeModel = model) }
        }
    }

    fun selectAssistant(id: String) {
        viewModelScope.launch {
            settingsRepo.update { it.copy(activeAssistantId = id) }
        }
    }

    fun upsertAssistant(a: Assistant) {
        viewModelScope.launch { assistantStore.upsert(a) }
    }

    fun deleteAssistant(id: String) {
        viewModelScope.launch {
            assistantStore.delete(id)
            if (settings.value.activeAssistantId == id) {
                val remaining = assistantStore.snapshot()
                settingsRepo.update {
                    it.copy(activeAssistantId = remaining.firstOrNull()?.id ?: "default")
                }
            }
        }
    }

    fun upsertProvider(p: ProviderConfig) {
        viewModelScope.launch {
            providerStore.upsert(p)
            val all = providerStore.snapshot()
            if (settings.value.activeProviderId.isBlank() && all.isNotEmpty()) {
                val target = all.firstOrNull { it.id == p.id } ?: all.first()
                val firstModel = target.models.firstOrNull() ?: ""
                settingsRepo.update {
                    it.copy(activeProviderId = target.id, activeModel = firstModel)
                }
            }
        }
    }

    fun deleteProvider(id: String) {
        viewModelScope.launch {
            providerStore.delete(id)
            if (settings.value.activeProviderId == id) {
                val remaining = providerStore.snapshot()
                val nextProvider = remaining.firstOrNull()
                settingsRepo.update {
                    it.copy(
                        activeProviderId = nextProvider?.id ?: "",
                        activeModel = nextProvider?.models?.firstOrNull() ?: ""
                    )
                }
            }
        }
    }

    fun fetchModels(providerId: String) {
        viewModelScope.launch {
            val provider = providerStore.snapshot().firstOrNull { it.id == providerId } ?: return@launch
            _fetchingModelsFor.value = providerId
            try {
                val models = client.listModels(provider)
                if (models.isEmpty()) {
                    _toast.value = tr("No models returned from /models", "Der Anbieter hat unter /models keine Modelle geliefert")
                } else {
                    val updated = provider.copy(models = (provider.models + models).distinct().sorted())
                    providerStore.upsert(updated)
                    _toast.value = tr("Fetched ${models.size} models", "${models.size} Modelle abgerufen")
                }
            } catch (e: Exception) {
                com.miniichat.util.AppLog.e("fetchModels failed", e)
                _error.value = tr("Fetch models failed: ${e.message}", "Modelle konnten nicht abgerufen werden: ${e.message}")
            } finally {
                _fetchingModelsFor.value = null
            }
        }
    }

    fun addManualModel(providerId: String, model: String) {
        viewModelScope.launch {
            val trimmed = model.trim()
            if (trimmed.isEmpty()) return@launch
            val provider = providerStore.snapshot().firstOrNull { it.id == providerId } ?: return@launch
            val updated = provider.copy(models = (provider.models + trimmed).distinct().sorted())
            providerStore.upsert(updated)
        }
    }

    fun removeModel(providerId: String, model: String) {
        viewModelScope.launch {
            val provider = providerStore.snapshot().firstOrNull { it.id == providerId } ?: return@launch
            val updated = provider.copy(models = provider.models - model)
            providerStore.upsert(updated)
            if (settings.value.activeProviderId == providerId && settings.value.activeModel == model) {
                settingsRepo.update {
                    it.copy(activeModel = updated.models.firstOrNull() ?: "")
                }
            }
        }
    }

    /** Remember that [model] of [provider] rejected a temperature: it is never sent again. */
    private fun markNoTemperature(provider: ProviderConfig, model: String) {
        if (com.miniichat.llm.LocalLlm.isLocalProvider(provider)) return
        viewModelScope.launch {
            val p = providerStore.snapshot().firstOrNull { it.id == provider.id } ?: return@launch
            if (model !in p.noTemperatureModels) providerStore.upsert(p.copy(noTemperatureModels = p.noTemperatureModels + model))
        }
    }

    /** Provider + model for the organising step ("local" engine falls back to the chat model). */
    private fun organizeTarget(main: Pair<ProviderConfig, String>): Pair<ProviderConfig, String> {
        val s = settings.value
        if (s.organizeEngine != "local") return main
        val installed = onDeviceModels()
        val file = s.organizeLocalModel.takeIf { it in installed } ?: installed.firstOrNull()
        if (file == null) return main
        return com.miniichat.llm.LocalLlm.virtualProvider(installed) to file
    }

    private fun firstContentLine(text: String): String =
        text.lines().map { it.trim() }.firstOrNull { it.isNotEmpty() && !com.miniichat.dictation.TranscriptPreprocessor.RECORDING_LABEL.matches(it) }
            .orEmpty()

    /** Provider and model for the next message; null (with the reason in [error]) if it can't be sent. */
    private fun sendTarget(): Pair<ProviderConfig, String>? {
        val current = settings.value
        val assistant = activeAssistant()

        // Resolve effective provider and model: assistant override > settings active
        val provider = assistant?.preferredProviderId
            ?.let { id -> allProviders.value.firstOrNull { it.id == id } }
            ?: activeProvider()
        if (provider == null) {
            _error.value = tr("No provider configured.", "Kein Anbieter eingerichtet.")
            return null
        }

        val model = assistant?.preferredModel?.takeIf { it.isNotBlank() }
            ?: current.activeModel
        if (model.isBlank()) {
            _error.value = tr("No model selected.", "Kein Modell ausgewählt.")
            return null
        }
        val isLocal = com.miniichat.llm.LocalLlm.isLocalProvider(provider)

        if (!isLocal && provider.apiKey.isBlank()
            && !provider.baseUrl.contains("localhost")
            && !provider.baseUrl.contains("10.0.2.2")
            && !provider.baseUrl.contains("127.0.0.1")
            && !provider.baseUrl.startsWith("http://192.168.")
        ) {
            _error.value = tr("API key is empty for ${provider.name}.", "Der API-Schlüssel für ${provider.name} ist leer.")
            return null
        }
        return provider to model
    }

    fun sendMessage(
        text: String,
        attachments: List<com.miniichat.data.Attachment> = emptyList(),
        /** Transient instruction for this request only (e.g. reviewer feedback after a rejection). */
        extraInstruction: String? = null,
        /** The message this one re-sends (keeps its cached "organised notes"). */
        previous: Message? = null,
        /** Called when the message is saved in the chat. */
        onStored: () -> Unit = {}
    ) {
        // Reject re-entrant sends while a stream is in flight (debounce double-tap)
        if (_isStreaming.value || streamingJob?.isActive == true) return
        val trimmed = text.trim()
        if (trimmed.isEmpty() && attachments.isEmpty()) return

        val current = settings.value
        val assistant = activeAssistant()
        val (provider, model) = sendTarget() ?: return
        val isLocal = com.miniichat.llm.LocalLlm.isLocalProvider(provider)
        // from here on the message is accepted; set at once, so a double tap can't send it twice
        _isStreaming.value = true

        // Temperature: assistant override, else the global value only if "Send temperature" is on,
        // and never for models that don't accept it.
        val requestedTemp = assistant?.temperature ?: current.temperature.takeIf { current.sendTemperature }
        val temperature = if (isLocal) requestedTemp?.coerceAtMost(0.5f) ?: com.miniichat.llm.LocalLlm.DEFAULT_TEMPERATURE
            else com.miniichat.api.ModelCaps.effectiveTemperature(model, requestedTemp, provider.noTemperatureModels)

        val systemPromptRaw = assistant?.systemPrompt?.takeIf { it.isNotBlank() }
            ?: current.systemPrompt
        val systemPrompt = PromptVars.render(
            template = systemPromptRaw,
            model = model,
            provider = provider.name,
            assistant = assistant?.name ?: ""
        )

        val activeConv = conversations.value.firstOrNull { it.id == _activeId.value }
        val project = activeConv?.projectId?.let { projectStore.project(it) }
        val updatingNote = activeConv?.updatesNoteId?.let { wikiStore.get(it) }
        val template = if (project != null && activeConv?.templateId.isNullOrBlank()) null else templateFor(activeConv)
        val vocab = vocabulary.value
        // Small on-device models: short context and weak at long instructions → no wiki index,
        // compact template rules, at most 40 glossary terms.
        val glossary = com.miniichat.dictation.Vocabulary.llmGlossary(if (isLocal) vocab.take(40) else vocab)
        val systemBase = (if (project != null)
            systemPrompt + com.miniichat.projects.ProjectPrompt.build(
                project, projectStore.itemsOf(project.id), projectNotes(project),
                java.time.LocalDate.now(), java.time.LocalTime.now(), compact = isLocal)
        else if (current.wikiContextInChat && !isLocal)
            systemPrompt + WikiLinker.chatContext(wikiIndex.value, wikiFolders.value)
        else systemPrompt) +
            (template?.let { com.miniichat.data.DocTemplates.prompt(it, compact = isLocal) } ?: "") +
            glossary +
            (updatingNote?.let { com.miniichat.wiki.WikiMerge.updatePrompt(it) } ?: "")

        viewModelScope.launch {
            val activeId = _activeId.value ?: newId().also { _activeId.value = it }
            val existing = store.snapshot().firstOrNull { it.id == activeId }
            val baseTitle = firstContentLine(trimmed).take(30).ifBlank {
                template?.let { "${it.icon} ${it.name}" } ?: tr("Recording", "Aufnahme")
            }

            val userMsg = Message(
                id = newId(),
                role = "user",
                content = trimmed,
                attachments = attachments,
                organized = previous?.organized,
                organizedKey = previous?.organizedKey
            )
            val assistantId = newId()
            val assistantPlaceholder = Message(id = assistantId, role = "assistant", content = "")

            val updated = (existing ?: Conversation(id = activeId, title = baseTitle, messages = emptyList(),
                    templateId = current.activeTemplateId.ifBlank { null },
                    projectId = project?.id ?: ensureInbox().id))
                .let { conv ->
                    conv.copy(
                        title = when {
                            conv.messages.isNotEmpty() || conv.updatesNoteId != null -> conv.title
                            project != null -> "${project.icon} ${project.title} · $baseTitle"
                            else -> baseTitle
                        },
                        messages = conv.messages + userMsg + assistantPlaceholder,
                        updatedAt = System.currentTimeMillis()
                    )
                }
            store.upsert(updated)
            onStored()

            val builder = StringBuilder()
            var finished = false

            streamingJob = launch {
                var lastFlush = 0L
                val flushIntervalMs = 250L
                _streamingOverlay.value = assistantId to ""
                try {
                    // ── dictation: local clean-up, analysis, optional "organise first" pass ──
                    val pre = com.miniichat.dictation.TranscriptPreprocessor
                    val cleanup = current.transcriptCleanup
                    val filter: (String) -> String = { t -> if (cleanup) pre.clean(t, vocab).text else t }
                    val cleaned = if (cleanup) pre.cleanMessage(userMsg.content, vocab)
                                  else com.miniichat.dictation.TranscriptPreprocessor.Result(userMsg.content, com.miniichat.dictation.TranscriptPreprocessor.Stats(
                                      words = if (pre.RECORDING_LABEL.containsMatchIn(userMsg.content)) pre.countWords(userMsg.content) else 0,
                                      recordings = pre.RECORDING_LABEL.findAll(userMsg.content).count()))
                    var stats = cleaned.stats
                    // transcripts of attached recordings that are not in the text box
                    userMsg.attachments.filter { it.type == "audio" && !it.transcript.isNullOrBlank() &&
                            !userMsg.content.contains(it.transcript!!.take(60)) }
                        .forEach { stats += (if (cleanup) pre.clean(it.transcript!!, vocab).stats
                                             else com.miniichat.dictation.TranscriptPreprocessor.Stats(words = pre.countWords(it.transcript!!), recordings = 1)) }
                    val hasDictation = stats.words > 0

                    var lastUserText = cleaned.text
                    if (hasDictation && pre.shouldOrganize(current.organizeMode, stats)) {
                        val key = (cleaned.text + userMsg.attachments.joinToString { it.transcript.orEmpty() } +
                            (template?.id ?: "")).hashCode().toString()
                        val organized = userMsg.organized?.takeIf { userMsg.organizedKey == key } ?: run {
                            _streamPhase.value = "organizing"
                            val target = organizeTarget(provider to model)
                            val input = buildUserMessage(userMsg, false, cleaned.text, filter,
                                documentChars(com.miniichat.llm.LocalLlm.isLocalProvider(target.first), true)).content
                            val notes = client.complete(
                                target.first, current, target.second,
                                listOf(
                                    ChatMessage("system", pre.organizeSystemPrompt(
                                        template?.let { pre.templateSections(it.structure) }.orEmpty(), glossary)),
                                    ChatMessage("user", input)
                                ),
                                temperature = com.miniichat.api.ModelCaps.effectiveTemperature(
                                    target.second, 0.2f, target.first.noTemperatureModels),
                                onTemperatureRejected = { markNoTemperature(target.first, target.second) }
                            ).trim()
                            if (notes.isNotEmpty()) {
                                store.update(activeId) { c -> c.copy(messages = c.messages.map {
                                    if (it.id == userMsg.id) it.copy(organized = notes, organizedKey = key) else it }) }
                            }
                            notes
                        }
                        if (organized.isNotBlank()) {
                            lastUserText = buildString {
                                append(tr("ORGANISED NOTES (prepared from the dictation below — use them as the main source):\n", "GEORDNETE NOTIZEN (aus dem Diktat unten erstellt; nutze sie als Hauptquelle):\n"))
                                append(organized)
                                // small context windows: the notes alone must do
                                if (!isLocal && cleaned.text.length < 16_000) {
                                    append(tr("\n\n---\nORIGINAL INPUT (for checking details only):\n", "\n\n---\nORIGINALEINGABE (nur zum Prüfen von Einzelheiten):\n")).append(cleaned.text)
                                }
                            }
                        }
                    }
                    _streamPhase.value = "writing"

                    val historyForApi = mutableListOf<ChatMessage>()
                    val passages = if (current.searchInChat) {
                        _streamPhase.value = "searching"
                        findPassages(userMsg, updated, project, if (isLocal) current.localContextSize.coerceIn(1024, 32768) / 2 else 10_000)
                    } else emptyList()
                    _streamPhase.value = "writing"
                    if (passages.isNotEmpty()) store.update(activeId) { c -> c.copy(messages = c.messages.map { m ->
                        if (m.id == assistantId) m.copy(sources = passages.map { com.miniichat.data.MessageSource(it.source.id, it.source.title) }.distinct()) else m }) }
                    val system = systemBase + (if (hasDictation) pre.dictationGuidance(stats) else "") +
                        com.miniichat.search.PassagePrompt.build(passages)
                    if (system.isNotBlank()) historyForApi.add(ChatMessage("system", system))
                    updated.messages
                        .filter { !(it.role == "assistant" && it.content.isEmpty()) }
                        .forEach { msg ->
                            val isLast = msg.id == userMsg.id
                            if (msg.role == "user" && (msg.attachments.isNotEmpty() || isLast)) {
                                historyForApi.add(buildUserMessage(msg, current.sendAudioToModel && !isLocal,
                                    if (isLast) lastUserText else null, if (isLast) filter else { t -> t }, documentChars(isLocal, isLast)))
                            } else {
                                historyForApi.add(ChatMessage(msg.role, msg.content))
                            }
                        }
                    if (!extraInstruction.isNullOrBlank()) {
                        val i = historyForApi.indexOfLast { it.role == "user" }
                        if (i >= 0) {
                            val m = historyForApi[i]
                            val note = tr("\n\n[Revision request — the previous answer was rejected] ", "\n\n[Überarbeitung gewünscht, die vorige Antwort wurde abgelehnt] ") + extraInstruction.trim()
                            historyForApi[i] = if (m.isMultipart()) {
                                val parts = m.parts!!.toMutableList()
                                val t = parts.indexOfFirst { it.type == "text" }
                                if (t >= 0) parts[t] = parts[t].copy(text = (parts[t].text ?: "") + note)
                                else parts.add(0, com.miniichat.api.ChatPart(type = "text", text = note.trim()))
                                m.copy(content = m.content + note, parts = parts)
                            } else m.copy(content = m.content + note)
                        }
                    }

                    // tools of connected MCP servers (skipped quietly when none are set up or reachable)
                    val chatTools = if (isLocal) emptyList() else runCatching { connections.chatTools(project != null) }.getOrDefault(emptyList())
                    val toolDefs = toolDefinitions(chatTools).takeIf { chatTools.isNotEmpty() }
                    if (chatTools.isNotEmpty()) {
                        val names = chatTools.map { it.server.name }.distinct().joinToString(", ")
                        historyForApi.add(if (historyForApi.firstOrNull()?.role == "system") 1 else 0, ChatMessage("system",
                            tr("You can use tools of these connected servers: $names. Use them only when the request needs them; " +
                                "the user is asked before anything is changed. After using tools, answer briefly in plain language.",
                                "Du kannst Werkzeuge dieser verbundenen Server benutzen: $names. Nutze sie nur, wenn die Anfrage sie braucht; " +
                                "der Nutzer wird gefragt, bevor etwas geändert wird. Antworte danach kurz in einfachem Deutsch.")))
                    }
                    var round = 0
                    while (true) {
                        val roundStart = builder.length
                        var calls: List<com.miniichat.api.ToolCall> = emptyList()
                        client.chatEvents(provider, current, model, historyForApi, temperature, toolDefs,
                                onTemperatureRejected = { markNoTemperature(provider, model) })
                            .collect { ev ->
                                when (ev) {
                                    is com.miniichat.api.LlmEvent.Text -> {
                                        builder.append(ev.text)
                                        // 1) update in-memory overlay every token (no IO)
                                        _streamingOverlay.value = assistantId to builder.toString()
                                        // 2) throttled DataStore flush
                                        val now = System.currentTimeMillis()
                                        if (now - lastFlush >= flushIntervalMs) {
                                            appendAssistant(activeId, assistantId, builder.toString())
                                            lastFlush = now
                                        }
                                    }
                                    is com.miniichat.api.LlmEvent.ToolCalls -> calls = ev.calls
                                }
                            }
                        if (calls.isEmpty() || chatTools.isEmpty()) break
                        if (round >= 6) { builder.append(tr("\n\n_(stopped after 6 tool rounds)_", "\n\n_(nach 6 Werkzeug-Runden angehalten)_")); break }
                        round++
                        historyForApi.add(ChatMessage("assistant", builder.substring(roundStart), toolCalls = calls))
                        for (c in calls) {
                            val t = chatTools.firstOrNull { it.fnName == c.name }
                            if (builder.isNotEmpty() && !builder.endsWith("\n\n")) builder.append(if (builder.endsWith("\n")) "\n" else "\n\n")
                            builder.append("_🔧 ${t?.server?.name ?: "?"} · ${t?.tool?.title ?: c.name.substringAfter("__")} …_")
                            _streamingOverlay.value = assistantId to builder.toString()
                            val (result, mark) = runChatTool(t, c)
                            builder.setLength(builder.length - 2)   // "…_"
                            builder.append("${mark}_\n\n")
                            _streamingOverlay.value = assistantId to builder.toString()
                            historyForApi.add(ChatMessage("tool", result.take(12_000), toolCallId = c.id))
                        }
                        appendAssistant(activeId, assistantId, builder.toString())
                    }
                    finished = true
                } catch (e: kotlinx.coroutines.CancellationException) {
                    // Stop pressed: keep what was generated, never re-send anything
                    throw e
                } catch (e: Exception) {
                    com.miniichat.util.AppLog.e("sendMessage failed", e)
                    if (kotlinx.coroutines.currentCoroutineContext()[Job]?.isActive != false) {
                        _error.value = e.message ?: tr("Request failed", "Anfrage fehlgeschlagen")
                        if (builder.isEmpty()) builder.append(tr("(error: ${e.message})", "(Fehler: ${e.message})"))
                    }
                } finally {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                        if (builder.isNotEmpty()) appendAssistant(activeId, assistantId, builder.toString())
                        else removeMessage(activeId, assistantId)   // stopped before any output
                        // project chat: a complete answer applies its actions block (a stopped one does not)
                        if (finished && project != null && builder.isNotEmpty()) runCatching {
                            applyProjectActions(activeId, assistantId, builder.toString(), project.id)
                        }.onFailure { com.miniichat.util.AppLog.e("project changes", it); _error.value = "Could not save the project changes: ${it.message}" }
                        // optional: the recording is not needed any more once its content exists
                        if (finished && builder.isNotEmpty() && settings.value.deleteAudioAfterReply)
                            runCatching { deleteTranscribedAudio(activeId, userMsg.id) }
                    }
                    _streamingOverlay.value = null
                    _streamPhase.value = null
                    _isStreaming.value = false
                    streamingJob = null
                }
            }
        }
    }

    /**
     * Delete the transcribed recordings of one prompt. Only files inside the app's own storage are
     * touched, untranscribed recordings stay, and a transcript that is not in the text yet is kept there.
     */
    private suspend fun deleteTranscribedAudio(convId: String, msgId: String) {
        val conv = store.snapshot().firstOrNull { it.id == convId } ?: return
        val msg = conv.messages.firstOrNull { it.id == msgId } ?: return
        val audio = msg.attachments.filter { it.type == "audio" && !it.transcript.isNullOrBlank() }
        if (audio.isEmpty()) return
        val app = getApplication<Application>()
        val roots = listOfNotNull(app.filesDir, app.cacheDir, app.getExternalFilesDir(null)).map { it.canonicalPath }
        withContext(Dispatchers.IO) {
            audio.forEach { a ->
                val f = android.net.Uri.parse(a.uri).path?.let { File(it) } ?: return@forEach
                if (f.exists() && roots.any { f.canonicalPath.startsWith(it) } && DictaphoneRecorder.state.value.file != f) f.delete()
            }
        }
        var content = msg.content
        audio.mapNotNull { it.transcript?.trim() }.filter { it.isNotEmpty() && !content.contains(it.take(60)) }
            .forEach { t -> content = (content.trimEnd() + "\n\n" + t).trim() }
        store.update(convId) { c -> c.copy(messages = c.messages.map {
            if (it.id == msgId) it.copy(attachments = it.attachments - audio.toSet(), content = content) else it
        }) }
    }

    private suspend fun removeMessage(convId: String, msgId: String) {
        store.update(convId) { c -> c.copy(messages = c.messages.filterNot { it.id == msgId }) }
    }

    /** Models on the phone have a small context; documents of earlier messages must leave room for the new one. */
    private fun documentChars(local: Boolean, current: Boolean): Int = when {
        !local -> if (current) 120_000 else 60_000
        else -> (settings.value.localContextSize.coerceIn(1024, 32768) * 3 / 2).let { if (current) it else it / 4 }
    }

    /**
     * Build an API message from a user message with attachments:
     * images → image_url parts, audio → transcript text (+ optional input_audio part),
     * Word, Excel, PowerPoint and PDF files → their text, other files → filename references.
     * @param contentOverride text to send instead of [Message.content] (cleaned / organised)
     * @param transcriptFilter clean-up applied to transcripts of attached recordings
     * @param documentChars how much text of all attached documents together
     */
    private suspend fun buildUserMessage(
        msg: Message,
        sendAudio: Boolean,
        contentOverride: String? = null,
        transcriptFilter: (String) -> String = { it },
        documentChars: Int = documentChars(local = false, current = true)
    ): ChatMessage = withContext(Dispatchers.IO) { // reads and encodes photos and recordings
        val resolver = getApplication<Application>().contentResolver
        val parts = mutableListOf<com.miniichat.api.ChatPart>()
        val notes = mutableListOf<String>()
        val content = contentOverride ?: msg.content
        val documents = msg.attachments.count { isDocument(it) }

        for (att in msg.attachments) {
            when (att.type) {
                "image" -> {
                    val loaded = runCatching {
                        com.miniichat.util.AttachmentLoader.load(
                            resolver, android.net.Uri.parse(att.uri), att.mimeType.ifBlank { "image/jpeg" }
                        )
                    }.getOrNull()
                    if (loaded != null) {
                        parts.add(com.miniichat.api.ChatPart(
                            type = "image_url",
                            imageUrl = com.miniichat.api.ChatPart.ImageUrl(
                                url = "data:${loaded.mimeType};base64,${loaded.base64}"
                            )
                        ))
                    } else notes.add(tr("[image unavailable: ${att.name}]", "[Bild nicht verfügbar: ${att.name}]"))
                }
                "audio" -> {
                    val dur = com.miniichat.util.formatDuration(att.durationMs)
                    // Only add the transcript if the user didn't already paste it into the message.
                    val t = att.transcript?.trim().orEmpty()
                    if (t.isNotEmpty() && !msg.content.contains(t.take(60))) {
                        notes.add(tr("[voice recording ${att.name}, $dur — transcript]:\n${transcriptFilter(t)}", "[Sprachaufnahme ${att.name}, $dur, Transkript]:\n${transcriptFilter(t)}"))
                    } else {
                        notes.add(tr("[voice recording ${att.name}, $dur]", "[Sprachaufnahme ${att.name}, $dur]"))
                    }
                    if (sendAudio) {
                        val loaded = runCatching {
                            com.miniichat.util.AttachmentLoader.load(
                                resolver, android.net.Uri.parse(att.uri), "audio/wav"
                            )
                        }.getOrNull()
                        if (loaded != null) {
                            parts.add(com.miniichat.api.ChatPart(
                                type = "input_audio",
                                inputAudio = com.miniichat.api.ChatPart.InputAudio(data = loaded.base64, format = "wav")
                            ))
                        } else notes.add(tr("(audio too large to upload, transcript only)", "(Audio zu groß zum Hochladen, nur Transkript)"))
                    }
                }
                else -> if (!isDocument(att)) notes.add(tr("[file: ${att.name} (${att.mimeType})]", "[Datei: ${att.name} (${att.mimeType})]"))
                else notes.add(tr("[attached document ${att.name} — content]:\n", "[angehängtes Dokument ${att.name}, Inhalt]:\n") +
                    documentText(att, content, documentChars / documents.coerceAtLeast(1)) + tr("\n[end of ${att.name}]", "\n[Ende von ${att.name}]"))
            }
        }

        val text = listOf(content, notes.joinToString("\n\n"))
            .filter { it.isNotBlank() }
            .joinToString("\n\n")
        if (parts.isEmpty()) return@withContext ChatMessage(msg.role, text)
        val all = mutableListOf<com.miniichat.api.ChatPart>()
        if (text.isNotBlank()) all.add(com.miniichat.api.ChatPart(type = "text", text = text))
        all.addAll(parts)
        ChatMessage(msg.role, text, all)
    }

    private suspend fun appendAssistant(convId: String, msgId: String, content: String) = store.update(convId) { conv ->
        conv.copy(messages = conv.messages.map { if (it.id == msgId) it.copy(content = content) else it },
            updatedAt = System.currentTimeMillis())
    }

    fun regenerate() {
        if (_isStreaming.value || sendTarget() == null) return
        viewModelScope.launch {
            val convId = _activeId.value ?: return@launch
            val conv = store.snapshot().firstOrNull { it.id == convId } ?: return@launch
            val msgs = conv.messages
            val lastUserIdx = msgs.indexOfLast { it.role == "user" }
            if (lastUserIdx < 0) return@launch
            val lastUser = msgs[lastUserIdx]
            // drop the user message too: sendMessage() appends it again (avoids duplicated prompts)
            val trimmed = msgs.subList(0, lastUserIdx)
            undoChangesOfRemoved(conv, trimmed)
            store.upsert(conv.copy(messages = trimmed, updatedAt = System.currentTimeMillis()))
            sendMessage(lastUser.content, lastUser.attachments, previous = lastUser)
        }
    }

    /** Branch from a specific user message — drops everything after it and re-sends. */
    fun regenerateFrom(messageId: String) {
        if (_isStreaming.value || sendTarget() == null) return
        viewModelScope.launch {
            val convId = _activeId.value ?: return@launch
            val conv = store.snapshot().firstOrNull { it.id == convId } ?: return@launch
            val msgs = conv.messages
            val idx = msgs.indexOfFirst { it.id == messageId }
            if (idx < 0) return@launch
            val target = msgs[idx]
            if (target.role != "user") return@launch
            val trimmed = msgs.subList(0, idx)
            undoChangesOfRemoved(conv, trimmed)
            store.upsert(conv.copy(messages = trimmed, updatedAt = System.currentTimeMillis()))
            sendMessage(target.content, target.attachments, previous = target)
        }
    }

    /** Delete a single message in the current conversation. */
    fun deleteMessage(messageId: String) {
        viewModelScope.launch {
            val convId = _activeId.value ?: return@launch
            val conv = store.snapshot().firstOrNull { it.id == convId } ?: return@launch
            val newMsgs = conv.messages.filterNot { it.id == messageId }
            undoChangesOfRemoved(conv, newMsgs)
            store.upsert(conv.copy(messages = newMsgs, updatedAt = System.currentTimeMillis()))
        }
    }

    /** Edit a message's text content (no resend). */
    fun editMessage(messageId: String, newContent: String) {
        viewModelScope.launch {
            val convId = _activeId.value ?: return@launch
            val conv = store.snapshot().firstOrNull { it.id == convId } ?: return@launch
            val newMsgs = conv.messages.map {
                if (it.id == messageId) it.copy(content = newContent) else it
            }
            store.upsert(conv.copy(messages = newMsgs, updatedAt = System.currentTimeMillis()))
        }
    }

    // ---- Mail (IMAP / Exchange EWS) -----------------------------------------------------------
    // "Fetch" lists only sender, subject and date. Mails are assigned to projects by hand; only
    // assigned mails are downloaded (content + attachments) and stored as project notes, which makes
    // them part of the project's AI context.

    val mailbox = com.miniichat.mail.Mailbox(app)
    val mailAccounts: StateFlow<List<com.miniichat.mail.MailAccount>> = mailbox.accounts
    val mailHeaders: StateFlow<List<com.miniichat.mail.MailHeader>> = mailbox.headers
    private val _mailBusy = MutableStateFlow<String?>(null)
    /** What the mail module is doing right now ("fetch", "download"), null when idle. */
    val mailBusy: StateFlow<String?> = _mailBusy.asStateFlow()

    init { viewModelScope.launch { mailbox.load() } }

    // everything shown to the user also goes to error.log (Settings → About → Error log)
    init {
        viewModelScope.launch { _toast.collect { m -> if (m != null) com.miniichat.util.AppLog.i("message: $m") } }
        viewModelScope.launch { _error.collect { m -> if (m != null) com.miniichat.util.AppLog.e("shown error: $m") } }
    }

    fun saveMailAccount(a: com.miniichat.mail.MailAccount) { viewModelScope.launch { mailbox.saveAccount(a) } }
    fun deleteMailAccount(id: String) { viewModelScope.launch { mailbox.deleteAccount(id) } }

    fun testMailAccount(a: com.miniichat.mail.MailAccount) {
        viewModelScope.launch {
            mailbox.test(a).fold(
                { showToast("✓ ${a.label}") },
                { showToast("${a.label}: ${com.miniichat.mail.Mailbox.describe(it)}") })
        }
    }

    fun fetchMail(accountId: String? = null) {
        if (_mailBusy.value != null) return
        if (mailbox.accounts.value.isEmpty()) { showToast(getApplication<Application>().getString(R.string.mail_no_accounts)); return }
        viewModelScope.launch {
            _mailBusy.value = "fetch"
            try {
                val errors = mailbox.fetch(accountId)
                if (errors.isNotEmpty()) showToast(errors.joinToString("\n"))
            } finally { _mailBusy.value = null }
        }
    }

    fun assignMail(keys: Set<String>, projectId: String?, download: Boolean = false) {
        viewModelScope.launch {
            mailbox.assign(keys, projectId)
            if (download && projectId != null) downloadMails(projectId, keys)
        }
    }

    fun clearUnassignedMail() { viewModelScope.launch { mailbox.clearUnassigned() } }

    fun ignoreMail(keys: Set<String>) {
        viewModelScope.launch {
            mailbox.ignore(keys)
            showToast(getApplication<Application>().getString(R.string.mail_ignored, keys.size))
        }
    }

    /** Download the assigned mails of a project that are not downloaded yet (or only [keys]). */
    fun downloadProjectMail(projectId: String, keys: Set<String>? = null) {
        viewModelScope.launch { downloadMails(projectId, keys) }
    }

    private suspend fun downloadMails(projectId: String, keys: Set<String>?) {
        if (_mailBusy.value != null) { showToast(getApplication<Application>().getString(R.string.mail_busy)); return }
        val p = projectStore.project(projectId) ?: return
        val todo = mailbox.headers.value.filter { it.projectId == projectId && !it.downloaded && (keys == null || it.key in keys) }
        if (todo.isEmpty()) return
        _mailBusy.value = "download"
        var ok = 0
        val errors = mutableListOf<String>()
        try {
            for (h in todo) {
                try {
                    val email = mailbox.download(h)
                    val note = saveMailNote(p, h, email)
                    mailbox.markDownloaded(h.key, note.id)
                    projectStore.appendLog(p.id, listOf(tr("Email downloaded: [[${note.title}]]", "E-Mail heruntergeladen: [[${note.title}]]")))
                    ok++
                } catch (e: kotlinx.coroutines.CancellationException) { throw e
                } catch (e: Exception) {
                    com.miniichat.util.AppLog.e("downloadMails failed", e)
                    val msg = com.miniichat.mail.Mailbox.describe(e)
                    mailbox.markDownloaded(h.key, null, msg)
                    errors += "${h.subject.take(40)}: $msg"
                }
            }
        } finally { _mailBusy.value = null }
        val app = getApplication<Application>()
        showToast(app.getString(R.string.mail_downloaded, ok) + (errors.firstOrNull()?.let { "\n$it" } ?: ""))
    }

    /** Stores the attachments as wiki files. Returns the note's section: links and, for the AI and the search, their text. */
    private suspend fun saveMailFiles(email: com.miniichat.email.Email): String {
        if (email.files.isEmpty()) return ""
        val files = email.files.map { f -> f to wikiStore.addAsset(java.io.ByteArrayInputStream(f.bytes), f.name) }
        return withContext(Dispatchers.IO) {
            buildString {
                append("\n## ").append(getApplication<Application>().getString(R.string.mail_attachments)).append("\n\n")
                files.forEach { (_, name) -> append("- ![[").append(name).append("]]\n") }
                files.forEach { (f, name) ->
                    (f.text() ?: documentFiles.textOf(f.name, f.mimeType, f.bytes, 20_000))?.takeIf { it.isNotBlank() }?.let { t ->
                        append("\n### ").append(name).append("\n\n```\n").append(t.replace("```", "ˋˋˋ")).append("\n```\n")
                    }
                }
            }
        }
    }

    /** Documents of an email as attachments of a chat. */
    private suspend fun mailDocuments(email: com.miniichat.email.Email): List<Attachment> = withContext(Dispatchers.IO) {
        email.files.filter { com.miniichat.documents.DocKind.of(it.name, it.mimeType) != null }.mapNotNull { f ->
            runCatching { documentFiles.keep(f.bytes.inputStream(), f.name, f.mimeType) }
                .onFailure { com.miniichat.util.AppLog.e("mail attachment", it) }.getOrNull()
        }
    }

    /** The mail as a project note: header, body, attachments stored as wiki files (text ones also inline). */
    private suspend fun saveMailNote(p: com.miniichat.projects.Project, h: com.miniichat.mail.MailHeader, email: com.miniichat.email.Email): WikiNote {
        val subject = email.subject.ifBlank { h.subject }.ifBlank { tr("Email", "E-Mail") }
        val body = buildString {
            append("**From:** ").append(email.from.ifBlank { h.from }).append("  \n")
            if (email.to.isNotBlank()) append("**To:** ").append(email.to).append("  \n")
            append("**Date:** ").append(email.date.ifBlank {
                java.time.Instant.ofEpochMilli(h.date).atZone(java.time.ZoneId.systemDefault()).toLocalDateTime().toString().take(16)
            }).append("  \n")
            append("\n").append(email.body.trim()).append("\n")
            append(saveMailFiles(email))
        }
        return wikiStore.save(WikiNote(
            id = WikiStore.newId(),
            title = wikiStore.uniqueTitle(WikiNote.sanitizeTitle("✉️ $subject")),
            folder = p.folder,
            tags = listOf("email"),
            source = "email",
            extra = mapOf(com.miniichat.projects.ProjectHub.PROJECT_KEY to p.id, "type" to "email", "mail" to h.key),
            body = body.trim()
        ))
    }

    // ---- Task plan from all project sources ----------------------------------------------------
    // The model proposes tasks, subtasks, dependencies and estimates from everything known about a
    // project and matches them against existing tasks. Nothing is applied or pushed until the user
    // has reviewed each task and pressed "Add to project" / "Push to Kaneo".

    private val planStore = com.miniichat.plan.PlanStore(File(app.filesDir, "plans"))
    private val _plan = MutableStateFlow<com.miniichat.plan.Plan?>(null)
    val plan: StateFlow<com.miniichat.plan.Plan?> = _plan.asStateFlow()

    data class PlanRun(val projectId: String, val phase: String, val sources: List<String> = emptyList(), val error: String? = null)
    private val _planRun = MutableStateFlow<PlanRun?>(null)
    val planRun: StateFlow<PlanRun?> = _planRun.asStateFlow()
    private var planJob: kotlinx.coroutines.Job? = null

    /** Show the stored plan of a project (null when there is none yet). */
    fun loadPlan(projectId: String) {
        val cur = _plan.value
        if (cur?.projectId == projectId) return
        _plan.value = planStore.load(projectId)
        if (_planRun.value?.projectId != projectId) _planRun.value = null
    }

    fun hasPlan(projectId: String): Boolean =
        _plan.value?.projectId == projectId || File(getApplication<Application>().filesDir, "plans/$projectId.json").exists()

    fun cancelPlan() { planJob?.cancel(); _planRun.value = null }

    fun discardPlan(projectId: String) {
        planStore.delete(projectId)
        if (_plan.value?.projectId == projectId) _plan.value = null
    }

    private fun updatePlan(f: (com.miniichat.plan.Plan) -> com.miniichat.plan.Plan) {
        val p = _plan.value ?: return
        val n = f(p)
        _plan.value = n
        planStore.save(n)
    }

    fun setPlanReview(key: String, review: com.miniichat.plan.Review) =
        updatePlan { p -> p.copy(tasks = p.tasks.map { if (it.key == key) it.copy(review = review) else it }) }

    /** Accept or reject a task together with its subtasks. */
    fun setPlanReviewTree(key: String, review: com.miniichat.plan.Review) = updatePlan { p ->
        val keys = mutableSetOf(key)
        var grew = true
        while (grew) { grew = false; p.tasks.forEach { if (it.parent in keys && keys.add(it.key)) grew = true } }
        p.copy(tasks = p.tasks.map { if (it.key in keys && it.itemId == null && it.kaneoTaskId == null) it.copy(review = review) else it })
    }

    fun updatePlanTask(task: com.miniichat.plan.PlanTask) =
        updatePlan { p -> p.copy(tasks = p.tasks.map { if (it.key == task.key) task else it }) }

    fun setPlanSchedule(startDate: String?, hoursPerDay: Double) =
        updatePlan { it.copy(startDate = startDate, hoursPerDay = hoursPerDay.coerceIn(0.5, 24.0)) }

    /** Kaneo servers that can take a plan (signed in, workspace chosen). */
    fun kaneoTargets() = connections.servers.value.filter {
        it.enabled && it.kind == com.miniichat.mcp.McpKind.KANEO && it.kaneoWorkspaceId.isNotBlank()
    }

    fun generatePlan(projectId: String) {
        val p = projectStore.project(projectId) ?: return
        val target = resolveLlm() ?: return
        planJob?.cancel()
        planJob = viewModelScope.launch {
            val app = getApplication<Application>()
            val used = mutableListOf<String>()
            _planRun.value = PlanRun(projectId, "gathering")
            try {
                // 1. existing tasks in the app (and which are linked to Kaneo)
                val items = projectStore.items.value.filter { it.projectId == p.id }
                val kaneoServers = kaneoTargets()
                val states = kaneoServers.associate { it.id to com.miniichat.mcp.sync.FileSyncState(connections.stateFile(it.id)) }
                val existing = items.map { i ->
                    val linked = states.values.any { it.get("i:${i.id}") != null }
                    com.miniichat.plan.ExistingTask("L:${i.id}", i.title + (i.list.takeIf { it.isNotBlank() }?.let { " (☑ $it)" } ?: ""),
                        i.notes.take(500), !i.isOpen, if (linked) "app+Kaneo" else "app")
                }.toMutableList()

                // 2. notes: downloaded mails first, then the other notes of the project
                val notes = projectNotes(p)
                val (mails, other) = notes.partition { it.extra["type"] == "email" }
                val sources = mutableListOf<com.miniichat.plan.PlanSource>()
                mails.sortedByDescending { it.updated }.forEach {
                    sources += com.miniichat.plan.PlanSource("Mail: " + it.title.removePrefix("✉️").trim(), com.miniichat.plan.PlanSources.noteText(it.body))
                }
                other.sortedByDescending { it.updated }.forEach {
                    sources += com.miniichat.plan.PlanSource(tr("Note: ${it.title}", "Notiz: ${it.title}"), com.miniichat.plan.PlanSources.noteText(it.body))
                }
                if (mails.isNotEmpty()) used += "${mails.size} ✉️"
                if (other.isNotEmpty()) used += "${other.size} 📝"

                // 3. project chats (newest first, last messages)
                val chats = conversations.value.filter { it.projectId == p.id && it.messages.isNotEmpty() }.sortedByDescending { it.updatedAt }.take(8)
                chats.forEach { c ->
                    val text = c.messages.takeLast(12).joinToString("\n\n") { m -> (if (m.role == "user") tr("User: ", "Nutzer: ") else tr("Assistant: ", "Assistent: ")) + m.content.take(3000) }
                    sources += com.miniichat.plan.PlanSource("Chat: ${c.title}", text.takeLast(6000))
                }
                if (chats.isNotEmpty()) used += "${chats.size} 💬"
                _planRun.value = PlanRun(projectId, "gathering", used.toList())

                // 4. Kaneo (live, if reachable)
                for (s in kaneoServers) {
                    val st = states[s.id]!!
                    val kp = st.get("p:${p.id}") ?: continue
                    val r = kotlinx.coroutines.withTimeoutOrNull(20_000) {
                        runCatching {
                            val conn = connections.connection(s)
                            val caller = conn.caller
                            com.miniichat.mcp.sync.KaneoSync(caller, st, s.kaneoWorkspaceId).listTasks(kp)
                        }
                    }
                    if (r?.isSuccess == true) {
                        val tasks = r.getOrThrow()
                        existing += com.miniichat.plan.PlanSources.kaneoExisting(tasks) { st.get("t:$it") != null }
                        used += "${s.name} ✓ ${tasks.size}"
                    } else used += "${s.name} ✗"
                }
                // 5. Outline search (if reachable), without the app's own synced pages
                for (s in connections.servers.value.filter { it.enabled && it.kind == com.miniichat.mcp.McpKind.OUTLINE }) {
                    val st = com.miniichat.mcp.sync.FileSyncState(connections.stateFile(s.id))
                    val own = st.keys("d:").mapNotNull { st.get(it) }.toSet()
                    val r = kotlinx.coroutines.withTimeoutOrNull(25_000) {
                        runCatching {
                            val conn = connections.connection(s)
                            val caller = conn.caller
                            com.miniichat.plan.PlanSources.outline(caller, p.title, own)
                        }
                    }
                    if (r?.isSuccess == true) { sources += r.getOrThrow(); used += "${s.name} ✓ ${r.getOrThrow().size}" }
                    else used += "${s.name} ✗"
                }
                _planRun.value = PlanRun(projectId, "thinking", used.toList())

                // 6. ask the model
                val local = com.miniichat.llm.LocalLlm.isLocalProvider(target.first)
                val prompt = com.miniichat.plan.PlanPrompt.build(p.title, p.description, java.time.LocalDate.now(), sources, existing,
                    budget = if (local) 12_000 else 60_000)
                val reply = client.complete(
                    target.first, settings.value, target.second,
                    listOf(ChatMessage("system", com.miniichat.plan.PlanPrompt.SYSTEM), ChatMessage("user", prompt)),
                    temperature = com.miniichat.api.ModelCaps.effectiveTemperature(target.second, 0.2f, target.first.noTemperatureModels),
                    onTemperatureRejected = { markNoTemperature(target.first, target.second) }
                )
                val plan = com.miniichat.plan.PlanParser.parse(reply, p.id, existing, System.currentTimeMillis())
                    ?: throw IllegalStateException(app.getString(R.string.plan_parse_failed))
                val withMeta = plan.copy(sourcesUsed = used.toList(),
                    startDate = java.time.LocalDate.now().plusDays(1).toString().takeIf { plan.tasks.any { it.estimateHours != null } })
                planStore.save(withMeta)
                _plan.value = withMeta
                _planRun.value = null
            } catch (e: kotlinx.coroutines.CancellationException) { throw e
            } catch (e: Exception) {
                com.miniichat.util.AppLog.e("generatePlan failed", e)
                _planRun.value = PlanRun(projectId, "error", used.toList(), e.message ?: e.javaClass.simpleName)
            }
        }
    }

    /** Create / enhance the accepted tasks in the project (local). Returns the updated plan. */
    private suspend fun applyPlanLocally(): com.miniichat.plan.Plan? {
        val plan = _plan.value ?: return null
        val slots = com.miniichat.plan.CriticalPath.compute(plan.tasks.filter { it.review != com.miniichat.plan.Review.REJECTED })
        val items = projectStore.items.value.filter { it.projectId == plan.projectId }.associateBy { it.id }
        val (save, applied) = com.miniichat.plan.PlanApply.apply(plan, items,
            { k -> com.miniichat.projects.ProjectItem.newId(k) }, slots, System.currentTimeMillis())
        save.forEach { projectStore.saveItem(it, (if (items.containsKey(it.id)) "✎ " else "+ ") + "📋 " + it.title) }
        if (save.isNotEmpty()) projectStore.appendLog(plan.projectId, listOf(tr("Task plan: ${save.size} tasks added or extended", "Aufgabenplan: ${save.size} Aufgaben hinzugefügt oder ergänzt")))
        planStore.save(applied)
        _plan.value = applied
        return applied
    }

    fun applyPlan() {
        viewModelScope.launch {
            val before = _plan.value?.tasks?.count { it.itemId != null } ?: 0
            val p = applyPlanLocally() ?: return@launch
            showToast(getApplication<Application>().getString(R.string.plan_applied, p.tasks.count { it.itemId != null } - before))
        }
    }

    /** Push the accepted tasks to Kaneo (after adding them to the project). Only on the user's command. */
    fun pushPlanToKaneo(serverId: String) {
        viewModelScope.launch {
            val s = connections.server(serverId) ?: return@launch
            if (!syncLock.tryLock()) { showToast(getApplication<Application>().getString(R.string.sync_running)); return@launch }
            _syncing.value = true
            val state = com.miniichat.mcp.sync.FileSyncState(connections.stateFile(s.id))
            try {
                val plan = applyPlanLocally() ?: return@launch
                val project = projectStore.project(plan.projectId) ?: return@launch
                val accepted = plan.accepted
                val slots = com.miniichat.plan.CriticalPath.compute(plan.tasks.filter { it.review != com.miniichat.plan.Review.REJECTED })
                val items = projectStore.items.value.associateBy { it.id }
                val push = accepted.map { t ->
                    com.miniichat.mcp.sync.KaneoSync.PlanPush(t, t.itemId?.let { items[it] },
                        com.miniichat.plan.Schedule.start(t, slots[t.key], plan))
                }
                val conn = connections.connection(s)
                val caller = conn.caller
                val r = com.miniichat.mcp.sync.KaneoSync(caller, state, s.kaneoWorkspaceId).pushPlan(project, push)
                updatePlan { p -> p.copy(tasks = p.tasks.map { t -> r.taskIds[t.key]?.let { t.copy(kaneoTaskId = it) } ?: t }) }
                val line = "${s.name}: ${r.summary()}" + (r.errors.firstOrNull()?.let { " — $it" } ?: "")
                projectStore.appendLog(project.id, listOf(tr("Task plan → Kaneo: ${r.summary()}", "Aufgabenplan → Kaneo: ${r.summary()}")))
                showToast(line)
            } catch (e: Exception) {
                com.miniichat.util.AppLog.e("pushPlanToKaneo failed", e)
                showToast(describeMcpError(s.name, e))
            } finally {
                runCatching { state.save() }
                _syncing.value = false
                syncLock.unlock()
            }
        }
    }

    // ---- Outline export (TextBundle zip / .textpack) → wiki or project notes ----------------------

    private val _pendingBundle = MutableStateFlow<android.net.Uri?>(null)
    /** A zip / textpack shared or opened from another app, waiting for "into which project?". */
    val pendingBundle: StateFlow<android.net.Uri?> = _pendingBundle.asStateFlow()
    fun receiveBundleUri(uri: android.net.Uri) { _pendingBundle.value = uri }
    fun dismissBundle() { _pendingBundle.value = null }

    fun displayName(uri: android.net.Uri): String? = runCatching {
        getApplication<Application>().contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/')

    /** True for files that look like an Outline export (zip, textpack, textbundle). */
    fun isBundleUri(uri: android.net.Uri): Boolean {
        if (isDocument(uri)) return false   // docx & co. are zips as well, some apps say so
        val type = getApplication<Application>().contentResolver.getType(uri).orEmpty()
        val name = displayName(uri).orEmpty().lowercase()
        return type.contains("zip") || name.endsWith(".zip") || name.endsWith(".textpack") || name.endsWith(".textbundle")
    }

    /**
     * Import an Outline export: every document becomes a wiki note (in the project's folder when
     * [projectId] is set, so it is part of the project's AI context), attachments become wiki files,
     * links between the documents become wiki links. Importing the same export again updates the notes.
     */
    fun importOutline(uri: android.net.Uri, projectId: String?) {
        _pendingBundle.value = null
        viewModelScope.launch {
            val app = getApplication<Application>()
            try {
                wikiLoaded.await()
                val fileName = displayName(uri) ?: "Outline"
                val entries = withContext(Dispatchers.IO) {
                    app.contentResolver.openInputStream(uri)?.use { com.miniichat.importer.TextBundleImport.entries(it) }
                } ?: throw java.io.IOException(tr("Cannot read the file", "Die Datei lässt sich nicht lesen"))
                val docs = com.miniichat.importer.TextBundleImport.documents(entries, fileName.substringBeforeLast('.'))
                if (docs.isEmpty()) { showToast(app.getString(R.string.outline_import_none)); return@launch }
                val p = projectId?.let { projectStore.project(it) }
                val base = p?.folder ?: "Outline"
                val bySource = wikiStore.notes.value.mapNotNull { n -> n.extra["outline"]?.let { it to n } }.toMap()

                // titles first, so links between the documents can be written
                val reserved = mutableSetOf<String>()
                val planned = docs.map { d ->
                    val key = d.sourceUrl ?: ("bundle:" + d.bundlePath)
                    val old = bySource[key]
                    var title = old?.title ?: wikiStore.uniqueTitle(d.title)
                    var i = 2
                    while (old == null && com.miniichat.wiki.WikiIndex.key(title) in reserved) title = wikiStore.uniqueTitle("${d.title} ${i++}")
                    reserved += com.miniichat.wiki.WikiIndex.key(title)
                    Triple(d, old, title) to key
                }
                val titles = planned.associate { (t, _) -> t.first.bundlePath to t.third }
                var created = 0; var updated = 0; var files = 0
                for ((t, key) in planned) {
                    val (d, old, title) = t
                    val names = d.assets.mapValues { (k, v) ->
                        files++
                        wikiStore.addAsset(java.io.ByteArrayInputStream(v), k.substringAfterLast('/'))
                    }
                    val body = com.miniichat.importer.TextBundleImport.convert(d, names) { titles[it] }
                    val folder = listOf(base, d.folder).filter { it.isNotBlank() }.joinToString("/")
                    val extra = buildMap {
                        put("outline", key)
                        p?.let { put(com.miniichat.projects.ProjectHub.PROJECT_KEY, it.id) }
                    }
                    if (old != null) {
                        wikiStore.save(old.copy(body = body, folder = folder, extra = old.extra + extra, updated = System.currentTimeMillis()))
                        updated++
                    } else {
                        wikiStore.save(WikiNote(id = WikiStore.newId(), title = title, folder = folder, tags = listOf("outline"),
                            source = "outline", extra = extra, body = body))
                        created++
                    }
                }
                p?.let { projectStore.appendLog(it.id, listOf(tr("Outline import: $created new, $updated updated pages", "Outline-Import: $created neue, $updated aktualisierte Seiten"))) }
                showToast(app.getString(R.string.outline_import_done, created, updated, files))
            } catch (e: kotlinx.coroutines.CancellationException) { throw e
            } catch (e: com.miniichat.importer.TextBundleImport.TooLarge) {
                com.miniichat.util.AppLog.e("importOutline failed", e)
                showToast(app.getString(R.string.outline_import_too_large))
            } catch (e: Exception) {
                com.miniichat.util.AppLog.e("importOutline failed", e)
                showToast(app.getString(R.string.outline_import_failed) + ": " + (e.message ?: e.javaClass.simpleName))
            }
        }
    }

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        viewModelScope.launch {
            // the language is switched before the new settings are published: everything that reacts to them speaks it already
            settingsRepo.update { old -> transform(old).also { if (it.language != old.language) com.miniichat.util.AppLocale.set(getApplication(), it.language) } }
        }
    }
}
