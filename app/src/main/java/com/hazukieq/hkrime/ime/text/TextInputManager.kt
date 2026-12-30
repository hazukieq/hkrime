package com.hazukieq.hkrime.ime.text

import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import com.hazukieq.hkrime.core.Hkrime
import com.hazukieq.hkrime.core.multikey.CandidateSelection
import com.hazukieq.hkrime.core.multikey.CompositionInput
import com.hazukieq.hkrime.core.multikey.CompositionSession
import com.hazukieq.hkrime.core.multikey.PreeditPresentation
import com.hazukieq.hkrime.core.panel.CandidateBarBinder
import com.hazukieq.hkrime.core.panel.CandidateItem
import com.hazukieq.hkrime.core.panel.Fallback
import com.hazukieq.hkrime.core.panel.CandidatePanelController
import com.hazukieq.hkrime.core.panel.KeyboardSyllableSidebarController
import com.hazukieq.hkrime.core.panel.DirectPanelSnapshotBuilder
import com.hazukieq.hkrime.core.panel.EngineLocalState
import com.hazukieq.hkrime.core.multikey.MultiKeyController
import com.hazukieq.hkrime.core.multikey.MultiKeyProfile
import com.hazukieq.hkrime.core.multikey.MultiKeySnapshotBuilder
import com.hazukieq.hkrime.core.multikey.MultiKeyTokenBindings
import com.hazukieq.hkrime.core.panel.PanelSnapshot
import com.hazukieq.hkrime.core.panel.PanelTuning
import com.hazukieq.hkrime.data.AppPrefs
import com.hazukieq.hkrime.util.DiagLog
import com.hazukieq.hkrime.data.Config
import com.hazukieq.hkrime.databinding.InputRootBinding
import com.hazukieq.hkrime.ime.broadcast.IntentReceiver
import com.hazukieq.hkrime.ime.core.EditorInstance
import com.hazukieq.hkrime.ime.core.HkrimeService
import com.hazukieq.hkrime.ime.enums.Keycode
import com.hazukieq.hkrime.ime.keyboard.Event
import com.hazukieq.hkrime.ime.keyboard.Keyboard.Companion.printModifierKeyState
import com.hazukieq.hkrime.ime.keyboard.KeyboardSwitcher
import com.hazukieq.hkrime.ime.keyboard.KeyboardView
import android.content.ClipboardManager
import android.content.Context
import com.hazukieq.hkrime.ime.clipboard.ClipboardPanelController
import com.hazukieq.hkrime.ime.clipboard.ClipboardStore
import com.hazukieq.hkrime.ime.edit.EditPanelController
import com.hazukieq.hkrime.ime.symbol.SymbolPanelController
import com.hazukieq.hkrime.util.ShortcutUtils
import com.hazukieq.hkrime.util.startsWithAsciiChar
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import timber.log.Timber
import java.util.Locale

/**
 * TextInputManager is responsible for managing everything which is related to text input. All of
 * the following count as text input: character, numeric (+advanced), phone and symbol layouts.
 *
 * All of the UI for the different keyboard layouts are kept under the same container element and
 * are separated from media-related UI. The core [HkrimeService] will pass any event defined in
 * [HkrimeService.EventListener] through to this class.
 *
 * TextInputManager is also the hub in the communication between the system, the active editor
 * instance and the CandidateView.
 */
class TextInputManager private constructor() :
    CoroutineScope by MainScope(),
    HkrimeService.EventListener,
    KeyboardView.OnKeyboardActionListener,
    Candidate.EventListener {
    private val service get() = HkrimeService.getService()
    private val prefs get() = AppPrefs.defaultInstance()
    private val activeEditorInstance: EditorInstance
        get() = service.activeEditorInstance
    private val keyboardSwitcher: KeyboardSwitcher
        get() = service.ensureKeyboardSwitcher()
    private val imeManager: InputMethodManager
        get() = service.imeManager
    private var intentReceiver: IntentReceiver? = null

    private var mainKeyboardView: KeyboardView? = null
    private var inputArea: android.widget.FrameLayout? = null
    private var candidatePanelRoot: android.view.View? = null

    /** 12 鍵/9 鍵統一多鍵快照控制器：一次按鍵 = 一個不可變快照，候選條與面板都只讀它。 */
    private var multiKeyController: MultiKeyController? = null
    /** 本輪分段拼詞開始前的整串首候選，供多段拼完上屏時閉環回報整串糾錯。 */
    private var initialFullSpanTop1: String? = null

    private val syncTokenBindings: (Map<Char, List<String>>) -> Unit = { _ -> }

    private fun activePipelineLogTag(): String {
        val active = MultiKeyProfile.active
        return when {
            active.id == "schema:12key" -> "hakka12"
            active == MultiKeyProfile.Mandarin9Key || active.id == "schema:9key" -> "p9key"
            else -> "multikey"
        }
    }
    private var stubCandidatePanel: android.view.ViewStub? = null
    private var stubSymbolPanel: android.view.ViewStub? = null
    private var stubEditPanel: android.view.ViewStub? = null
    private var stubClipboardPanel: android.view.ViewStub? = null
    private var stubQuickSheetPanel: android.view.ViewStub? = null
    private var candidatePanelController: CandidatePanelController? = null
    private var symbolPanelController: SymbolPanelController? = null
    private var editPanelController: EditPanelController? = null
    private var clipboardStore: ClipboardStore? = null
    private var clipboardPanelController: ClipboardPanelController? = null
    private var quickSheetPanelController: com.hazukieq.hkrime.ime.panel.QuickSheetPanelController? = null
    private var handwritingPanelController: com.hazukieq.hkrime.ime.handwriting.HandwritingPanelController? = null
    private var clipChangeListener: ClipboardManager.OnPrimaryClipChangedListener? = null
    private var directExpandJob: kotlinx.coroutines.Job? = null
    private var lastDirectContextKey: String = ""
    private var candidateBarBinder: CandidateBarBinder? = null
    private var directBarItems: List<com.hazukieq.hkrime.core.panel.CandidateItem> = emptyList()
    private var keyboardSyllableSidebarController: KeyboardSyllableSidebarController? = null


    var candidateRoot: android.view.View? = null
    var candidateView: Candidate? = null

    var needSendUpEngineKey: Boolean = false
    var shouldUpdateEngineOption: Boolean = true
    var performEnterAsLineBreak: Boolean = false
    var isComposable: Boolean = false
    var shouldResetAsciiMode: Boolean = false

    companion object {
        // 歷史兩段式（60→600）會導致形碼/拆字方案左列二次閃爍重排，改為後台單次完整快照。
        /** Delimiter regex for key property group, their format like `{property_1: value_1, property_2: value_2}` */
        private val DELIMITER_PROPERTY_GROUP = """^(\{[^{}]+\}).*$""".toRegex()
        /** Delimiter regex for property key tag, its format like `Escape: ` following a property group like above */
        private val DELIMITER_PROPERTY_KEY = """^((\{Escape\})?[^{}]+).*$""".toRegex()
        /** 逐字組詞接續時間窗（毫秒）：超過即視為新詞。 */
        /** 接續組詞的最大字數，避免整句被併成一條詞。 */
        private const val MAX_RUN_LENGTH = 8

        private var instance: TextInputManager? = null

        internal fun unshiftedDirectCommitChar(keyEventCode: Int): Char? = when (keyEventCode) {
            in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> '0' + (keyEventCode - KeyEvent.KEYCODE_0)
            in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> '0' + (keyEventCode - KeyEvent.KEYCODE_NUMPAD_0)
            KeyEvent.KEYCODE_PERIOD, KeyEvent.KEYCODE_NUMPAD_DOT -> '.'
            KeyEvent.KEYCODE_COMMA, KeyEvent.KEYCODE_NUMPAD_COMMA -> ','
            KeyEvent.KEYCODE_PLUS, KeyEvent.KEYCODE_NUMPAD_ADD -> '+'
            KeyEvent.KEYCODE_MINUS, KeyEvent.KEYCODE_NUMPAD_SUBTRACT -> '-'
            KeyEvent.KEYCODE_STAR, KeyEvent.KEYCODE_NUMPAD_MULTIPLY -> '*'
            KeyEvent.KEYCODE_SLASH, KeyEvent.KEYCODE_NUMPAD_DIVIDE -> '/'
            KeyEvent.KEYCODE_EQUALS, KeyEvent.KEYCODE_NUMPAD_EQUALS -> '='
            KeyEvent.KEYCODE_NUMPAD_LEFT_PAREN -> '('
            KeyEvent.KEYCODE_NUMPAD_RIGHT_PAREN -> ')'
            KeyEvent.KEYCODE_POUND -> '#'
            KeyEvent.KEYCODE_AT -> '@'
            KeyEvent.KEYCODE_SEMICOLON -> ';'
            KeyEvent.KEYCODE_APOSTROPHE -> '\''
            KeyEvent.KEYCODE_GRAVE -> '`'
            KeyEvent.KEYCODE_LEFT_BRACKET -> '['
            KeyEvent.KEYCODE_RIGHT_BRACKET -> ']'
            KeyEvent.KEYCODE_BACKSLASH -> '\\'
            else -> null
        }

        @Synchronized
        fun getInstance(): TextInputManager {
            if (instance == null) {
                instance = TextInputManager()
            }
            return instance!!
        }
    }

    init {
        service.addEventListener(this)
    }

    /**
     * Non-UI-related setup + preloading of all required computed layouts (asynchronous in the
     * background).
     */
    override fun onCreate() {
        super.onCreate()

        intentReceiver = IntentReceiver().also {
            it.registerReceiver(service)
        }

        // preload all required parameters
        service.loadConfig()
    }

    override fun onInitializeInputUi(uiBinding: InputRootBinding) {
        super.onInitializeInputUi(uiBinding)
        // 排查「引擎為什麼給不出某個詞」：/sdcard/hkrime/dbg_candidates.txt 裡寫一行碼串，
        // 下次輸入法起來就把引擎候選寫到 dbg_candidates.log 並把請求文件改名 .done。
        // 為什麼用文件而不是廣播：設置界面崩潰排查時 IME 進程還沒起來、動態廣播收不到。
        // Initialize main keyboard view
        mainKeyboardView = uiBinding.main.mainKeyboardView.also {
            it.setOnKeyboardActionListener(this)
            it.setShowHint(!Hkrime.getOption("_hide_key_hint"))
            it.setShowSymbol(!Hkrime.getOption("_hide_key_symbol"))
            it.reset(service)
        }
        // Initialize candidate bar
        // 固定候選欄現在是普通容器：不滾動、不左右滑（避免左滑誤開展開面板）。
        candidateRoot = uiBinding.main.candidateView.candidateRoot.also {
            it.visibility = if (Hkrime.getOption("_hide_candidate")) View.GONE else View.VISIBLE
        }

        candidateView = uiBinding.main.candidateView.candidates.also {
            it.setCandidateListener(this)
            // 固定候選條關閉讀音提示，讀音僅用於面板分組。
            it.setShowComment(false)
            it.reset(service)
        }

        // 5 個次級面板均改為 ViewStub 懶加載：首幀 onCreateInputView 僅保留 stub 引用，
        // 首次點開對應面板時再按需 inflate 與綁定 Controller，冷啟動零膨脹。
        inputArea = uiBinding.main.inputArea
        stubCandidatePanel = uiBinding.main.stubCandidatePanel
        stubSymbolPanel = uiBinding.main.stubSymbolPanel
        stubEditPanel = uiBinding.main.stubEditPanel
        stubClipboardPanel = uiBinding.main.stubClipboardPanel
        stubQuickSheetPanel = uiBinding.main.stubQuickSheetPanel
        candidatePanelRoot = null
        candidatePanelController = null
        symbolPanelController = null
        editPanelController = null
        clipboardPanelController = null
        quickSheetPanelController?.destroy()
        quickSheetPanelController = null
        handwritingPanelController?.destroy()
        handwritingPanelController = null
        keyboardSyllableSidebarController = KeyboardSyllableSidebarController(
            context = service,
            keyboardView = mainKeyboardView,
            sidebarView = uiBinding.main.keyboardSyllableSidebar,
        ).also { sidebar ->
            sidebar.onConfirmPhonetic = { reading, initialOnly, key -> confirmMultiKeyPhonetic(reading, initialOnly, key) }
            sidebar.onInitialLetter = { letter -> onInitialLetter(letter) }
            sidebar.onPressFeedback = { onPress(0) }
            sidebar.onCommitPunctuation = { punct ->
                activeEditorInstance.commitText(punct, false)
            }
        }
        candidateBarBinder = CandidateBarBinder(candidateView)
        multiKeyController = MultiKeyController(
            scope = this,
            onSnapshot = { snapshot -> onMultiKeySnapshot(snapshot) },
            onTokenBindingsSynced = syncTokenBindings,
        )
    }

    private fun ensureCandidatePanelController(): CandidatePanelController? {
        candidatePanelController?.let { return it }
        val stub = stubCandidatePanel ?: return null
        val inflated = stub.inflate()
        stubCandidatePanel = null
        val b = com.hazukieq.hkrime.databinding.CandidatePanelBinding.bind(inflated)
        candidatePanelRoot = b.candidatePanelRoot
        return CandidatePanelController(
            context = service,
            keyboardView = mainKeyboardView,
            inputArea = inputArea,
            panelRoot = b.candidatePanelRoot,
            groupListView = b.candidateGroupList,
            grid = b.candidatePanel,
            backspaceView = b.panelBackspace,
            singleCharToggleView = b.panelSingleCharToggle,
            topDivider = b.panelTopDivider,
            railDivider = b.panelRailDivider,
        ).also { controller ->
            controller.onPickCandidate = { item -> onPickPanelCandidate(item) }
            controller.onConfirmPhonetic = { reading, initialOnly, key -> confirmMultiKeyPhonetic(reading, initialOnly, key) }
            controller.onInitialLetter = { letter -> onInitialLetter(letter) }
            controller.onDirectRailFilter = { filter, reading -> applyDirectRailFilter(filter, reading) }
            controller.onLoadAll = { loadAllPanelCandidates() }
            controller.onHideKeyboard = { service.requestHideSelf(0) }
            controller.onBackspace = { onKey(KeyEvent.KEYCODE_DEL, 0) }
            candidatePanelController = controller
        }
    }

    private fun ensureSymbolPanelController(): SymbolPanelController? {
        symbolPanelController?.let { return it }
        val stub = stubSymbolPanel ?: return null
        val kv = mainKeyboardView ?: return null
        val area = inputArea ?: return null
        val inflated = stub.inflate()
        stubSymbolPanel = null
        val symBinding = com.hazukieq.hkrime.databinding.SymbolPanelBinding.bind(inflated)
        return SymbolPanelController(
            context = service,
            keyboardView = kv,
            inputArea = area,
            panelRoot = symBinding.symbolPanelRoot,
            gridView = symBinding.symbolGrid,
            tabsView = symBinding.symbolTabs,
            btnBack = symBinding.symbolBtnBack,
            btnUp = symBinding.symbolBtnUp,
            btnDown = symBinding.symbolBtnDown,
            btnLock = symBinding.symbolBtnLock,
            actionColumn = symBinding.symbolActionCol,
            dividerHorizontal = symBinding.symbolDividerH,
        ).also { controller ->
            controller.onCommitSymbol = { symbol ->
                activeEditorInstance.commitText(symbol, false)
            }
            controller.onDismissed = {
                HkrimeService.getServiceOrNull()?.syncHandwritingLayoutState()
            }
            symbolPanelController = controller
        }
    }

    private fun ensureEditPanelController(): EditPanelController? {
        editPanelController?.let { return it }
        val stub = stubEditPanel ?: return null
        val kv = mainKeyboardView ?: return null
        val area = inputArea ?: return null
        val inflated = stub.inflate()
        stubEditPanel = null
        val editBinding = com.hazukieq.hkrime.databinding.EditPanelBinding.bind(inflated)
        return EditPanelController(
            context = service,
            keyboardView = kv,
            inputArea = area,
            panelRoot = editBinding.editPanelRoot,
            btnBack = editBinding.editBtnBack,
            iconBack = editBinding.editIconBack,
            titleBack = editBinding.editTitleBack,
            dpadWheel = editBinding.editDpadWheel,
            btnUp = editBinding.editBtnUp,
            btnDown = editBinding.editBtnDown,
            btnLeft = editBinding.editBtnLeft,
            btnRight = editBinding.editBtnRight,
            btnSelect = editBinding.editBtnSelect,
            btnHome = editBinding.editBtnHome,
            btnEnd = editBinding.editBtnEnd,
            btnSelectAll = editBinding.editBtnSelectAll,
            btnDelete = editBinding.editBtnDelete,
            btnCopy = editBinding.editBtnCopy,
            btnCut = editBinding.editBtnCut,
            btnPaste = editBinding.editBtnPaste,
            btnUndo = editBinding.editBtnUndo,
        ).also { controller ->
            controller.onAction = { action, selecting -> handleEditPanelAction(action, selecting) }
            controller.onSelectModeChanged = { resetEditSelectionAnchor() }
            controller.onDismissed = {
                HkrimeService.getServiceOrNull()?.syncHandwritingLayoutState()
            }
            editPanelController = controller
        }
    }

    private fun ensureClipboardPanelController(): ClipboardPanelController? {
        clipboardPanelController?.let { return it }
        val stub = stubClipboardPanel ?: return null
        val kv = mainKeyboardView ?: return null
        val area = inputArea ?: return null
        val inflated = stub.inflate()
        stubClipboardPanel = null
        val store = clipboardStore ?: ClipboardStore.create(service).also { s ->
            clipboardStore = s
            s.syncFromSystem(service)
            val cm = service.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            val listener = ClipboardManager.OnPrimaryClipChangedListener {
                s.syncFromSystem(service)
                if (clipboardPanelController?.isShown == true) {
                    clipboardPanelController?.refresh()
                }
            }
            clipChangeListener = listener
            runCatching { cm?.addPrimaryClipChangedListener(listener) }
        }
        val clipBinding = com.hazukieq.hkrime.databinding.ClipboardPanelBinding.bind(inflated)
        return ClipboardPanelController(
            context = service,
            store = store,
            keyboardView = kv,
            inputArea = area,
            panelRoot = clipBinding.clipboardPanelRoot,
            btnBack = clipBinding.clipboardBtnBack,
            iconBack = clipBinding.clipboardIconBack,
            titleBack = clipBinding.clipboardTitleBack,
            btnClear = clipBinding.clipboardBtnClear,
            clearConfirmBar = clipBinding.clipboardClearConfirmBar,
            clearConfirmLabel = clipBinding.clipboardClearConfirmLabel,
            btnClearCancel = clipBinding.clipboardBtnClearCancel,
            btnClearOk = clipBinding.clipboardBtnClearOk,
            topDivider = clipBinding.clipboardTopDivider,
            listView = clipBinding.clipboardList,
            emptyView = clipBinding.clipboardEmpty,
            emptyTitle = clipBinding.clipboardEmptyTitle,
            emptyHint = clipBinding.clipboardEmptyHint,
        ).also { controller ->
            controller.onCommitText = { text ->
                activeEditorInstance.commitText(text, false)
            }
            controller.onDismissed = {
                HkrimeService.getServiceOrNull()?.syncHandwritingLayoutState()
            }
            clipboardPanelController = controller
        }
    }

    private fun ensureQuickSheetPanelController(): com.hazukieq.hkrime.ime.panel.QuickSheetPanelController? {
        quickSheetPanelController?.let { return it }
        val stub = stubQuickSheetPanel ?: return null
        val kv = mainKeyboardView ?: return null
        val area = inputArea ?: return null
        val inflated = stub.inflate()
        stubQuickSheetPanel = null
        val quickBinding = com.hazukieq.hkrime.databinding.QuickSheetPanelBinding.bind(inflated)
        return com.hazukieq.hkrime.ime.panel.QuickSheetPanelController(
            context = service,
            keyboardView = kv,
            inputArea = area,
            panelRoot = quickBinding.quickSheetPanelRoot,
            btnBack = quickBinding.quickSheetBtnBack,
            iconBack = quickBinding.quickSheetIconBack,
            titleView = quickBinding.quickSheetTitle,
            actionView = quickBinding.quickSheetAction,
            topDivider = quickBinding.quickSheetTopDivider,
            listView = quickBinding.quickSheetList,
            emptyView = quickBinding.quickSheetEmpty,
        ).also {
            it.onOpenHandwriting = {
                val sid = Hkrime.getSchemaId()
                    ?.takeIf { s -> s.isNotEmpty() && s != ".default" }
                    ?: prefs.general.lastActiveSchemaId
                if (sid.isNotEmpty()) {
                    prefs.looks.setSelectedKeyboardLayout(
                        sid,
                        com.hazukieq.hkrime.data.KeyboardLayoutResolver.LAYOUT_HANDWRITING,
                    )
                }
                service.initKeyboard()
            }
            it.onDismissed = {
                HkrimeService.getServiceOrNull()?.syncHandwritingLayoutState()
            }
            quickSheetPanelController = it
        }
    }

    private fun ensureHandwritingPanelController(): com.hazukieq.hkrime.ime.handwriting.HandwritingPanelController? {
        handwritingPanelController?.let { return it }
        val kv = mainKeyboardView ?: return null
        val area = inputArea ?: return null
        return com.hazukieq.hkrime.ime.handwriting.HandwritingPanelController(
            context = service,
            keyboardView = kv,
            inputArea = area,
            candidateView = candidateView,
            onCommitText = { text, reading ->
                if (text.isNotEmpty()) {
                    activeEditorInstance.commitText(text)
                    if (text.trim().isNotEmpty()) {
                        Hkrime.recordCommit(text, reading)
                    }
                }
            },
            onDismissed = {
                service.updateComposing()
            },
        ).also { handwritingPanelController = it }
    }

    fun openHandwritingPanel(canvasRect: android.graphics.Rect? = null) {
        val rect = canvasRect ?: runCatching { service.keyboardSwitcher?.currentKeyboard?.handwritingCanvasRect }.getOrNull()
        val controller = ensureHandwritingPanelController() ?: return
        cancelMultiKeyCompositionAndClearUi()
        hideCandidatePanel()
        quickSheetPanelController?.takeIf { it.isShown }?.hide()
        controller.show(rect)
    }

    fun closeHandwritingPanel() {
        handwritingPanelController?.takeIf { it.isShown }?.hide()
    }

    /**
     * hkrime-core session 非線程安全：與 [MultiKeyController] 的後台枚舉共用同一把鎖，
     * 保證「UI 線程 process_key」與「Default 線程 enumerate_candidates」不會並發。
     */
    private inline fun <T> withEngineLock(block: () -> T): T =
        synchronized(MultiKeyController.ENGINE_LOCK, block)

    // ---------- 候選展開面板 ----------

    /**
     * 解析當前鍵盤對應的純 Schema 驅動多鍵配置與管線類型：
     * 所有非 26 鍵布局（12 鍵 / 9 鍵 / 14～18 鍵自定義 `atoms` 布局）統一使用 [MultiKeyProfile.SchemaDriven]，
     * 運行時鍵位映射與語音學規則 100% 由 `MultiKeyTokenBindings` + `PhonologySpec` 驅動，零方言/布局硬編碼。
     */
    private fun resolveActiveMultiKey(): Pair<com.hazukieq.hkrime.core.multikey.MultiKeyProfile, com.hazukieq.hkrime.core.panel.InputPipeline>? = runCatching {
        // 外設物理鍵盤模式未構建觸屏 keyboardSwitcher，直接返回 null（走直出），絕不誤觸發觸屏鏈路初始化。
        val switcher = service.keyboardSwitcher ?: return@runCatching null
        val keyboard = switcher.getCurrentKeyboardName()
        val cfg = Config.get(service)
        val pipeline = when {
            cfg.isKeyboardLayoutOfType(keyboard, com.hazukieq.hkrime.data.KeyboardLayoutResolver.TYPE_12KEY) ->
                com.hazukieq.hkrime.core.panel.InputPipeline.HAKKA_12KEY
            cfg.isKeyboardLayoutOfType(keyboard, com.hazukieq.hkrime.data.KeyboardLayoutResolver.TYPE_9KEY) ->
                com.hazukieq.hkrime.core.panel.InputPipeline.MULTI_KEY_9
            else -> {
                val hasAtoms = switcher.currentKeyboard.keys
                    ?.any { key -> key.click?.hasAtoms() == true } == true
                if (!hasAtoms) return@runCatching null
                com.hazukieq.hkrime.core.panel.InputPipeline.MULTI_KEY_DYNAMIC
            }
        }
        val layoutId = when (pipeline) {
            com.hazukieq.hkrime.core.panel.InputPipeline.HAKKA_12KEY -> "12key"
            com.hazukieq.hkrime.core.panel.InputPipeline.MULTI_KEY_9 -> "9key"
            else -> keyboard.ifEmpty { "dynamic" }
        }
        if (!com.hazukieq.hkrime.core.multikey.PhonologySpec.active.present &&
            Hkrime.isInitialized() && !Hkrime.isEmpty()
        ) {
            com.hazukieq.hkrime.core.multikey.PhonologySpec.updateActive(
                com.hazukieq.hkrime.core.multikey.PhonologySpec.fromJson(Hkrime.getPhonologySpecJson()),
            )
        }
        com.hazukieq.hkrime.core.multikey.MultiKeyProfile.forSchemaDriven(layoutId) to pipeline
    }.getOrNull()

    /**
     * 統一輸入管線解析（全應用單一真相來源）：
     * - 任意非 26 鍵音碼布局（12 鍵 / 9 鍵 / 動態 `atoms` 布局）→ 統一 `MultiKeyProfile.SchemaDriven`
     * - 26 鍵 / 碼表直出 → 按方案聲明顯式分發 `PHONETIC_QWERTY` / `DOUBLE_PINYIN` / `TABLE` / `GENERIC_DIRECT`
     */
    fun activeInputPipeline(): com.hazukieq.hkrime.core.panel.InputPipeline {
        val prevProfile = com.hazukieq.hkrime.core.multikey.MultiKeyProfile.active
        val resolved = resolveActiveMultiKey()
        val pipeline = if (resolved != null) {
            val (profile, multiPipeline) = resolved
            com.hazukieq.hkrime.core.multikey.MultiKeyProfile.active = profile
            if (profile != prevProfile) {
                MultiKeyTokenBindings.update(Hkrime.getTokenBindings())
            }
            multiPipeline
        } else {
            MultiKeyTokenBindings.update(emptyMap())
            com.hazukieq.hkrime.core.panel.InputPipeline.fromLoadedDirectSchema(Hkrime.getSchemaId())
        }
        Hkrime.setActiveMultiKeyKeyboard(pipeline.isMultiKey)
        return pipeline
    }

    /** 當前是否處於多鍵（9 鍵 / 12 鍵 / 動態多鍵）組字管線。 */
    fun isMultiKeyMode(): Boolean =
        !service.isHardwareKeyboardModeActive && activeInputPipeline().isMultiKey

    /**
     * 「用戶想要面板開著」的意圖。
     *
     * 只靠 [isCandidatePanelShown] 判斷會漏：選字/上屏那一瞬間 view 可能短暫不可見，
     * 於是 refresh(full=false) 建出一份「沒有分組」的快照，面板就只剩 `{we} … 本地原文`；
     * 再關一次再開一次才拿到分組。這裡用意圖兜住這一瞬。
     */
    private var panelWanted = false

    fun isCandidatePanelShown(): Boolean =
        candidatePanelController?.isShown == true ||
            candidatePanelRoot?.visibility == android.view.View.VISIBLE

    /**
     * 統一刷新：面板已顯示或要求顯示時傳 full=true，確保連續選字後仍有完整分組。
     */
    private fun refreshMultiKey() {
        multiKeyController?.phonetics = composition.phonetics
        multiKeyController?.refresh(
            immediate = true,
            full = panelWanted || isCandidatePanelShown(),
        )
    }

    /** 設置頁切換音節推進排序模式後立即清空多鍵快照緩存並按需重刷。 */
    fun onSyllableSortChanged() {
        multiKeyController?.invalidateForOptions()
        if (isMultiKeyMode() && (composition.active || Hkrime.isComposing())) {
            refreshMultiKey()
        }
    }

    /** 主題/配色/深淺模式切換時即時同步展開面板、符號面板、編輯面板與剪切板面板。 */
    fun applyTheme() {
        candidatePanelController?.applyTheme()
        keyboardSyllableSidebarController?.applyTheme()
        symbolPanelController?.applyTheme()
        editPanelController?.applyTheme()
        clipboardPanelController?.applyTheme()
        quickSheetPanelController?.applyTheme()
        handwritingPanelController?.applyTheme()
    }

    private var editSelectionAnchor: Int = -1
    private var editSelectionFocus: Int = -1

    private fun resetEditSelectionAnchor() {
        editSelectionAnchor = -1
        editSelectionFocus = -1
    }

    private fun handleEditPanelAction(action: EditPanelController.EditAction, selecting: Boolean) {
        val ic = service.currentInputConnection ?: return
        fun sendKey(keyCode: Int, meta: Int = 0) {
            val now = android.os.SystemClock.uptimeMillis()
            ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0, meta))
            ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0, meta))
        }
        fun sendShiftedKey(keyCode: Int) {
            val now = android.os.SystemClock.uptimeMillis()
            val shiftMeta = KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
            ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SHIFT_LEFT, 0, shiftMeta))
            ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0, shiftMeta))
            ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0, shiftMeta))
            ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_SHIFT_LEFT, 0, 0))
        }
        fun extendSelectionByExtractedText(dir: EditPanelController.EditAction): Boolean {
            val extracted = ic.getExtractedText(android.view.inputmethod.ExtractedTextRequest(), 0)
                ?: return false
            val text = extracted.text ?: return false
            val len = text.length
            val selStart = extracted.selectionStart.coerceIn(0, len)
            val selEnd = extracted.selectionEnd.coerceIn(0, len)
            if (editSelectionAnchor < 0 || editSelectionAnchor > len) {
                editSelectionAnchor = selStart
                editSelectionFocus = selEnd
            } else if (selStart != editSelectionAnchor && selEnd != editSelectionAnchor) {
                editSelectionAnchor = selStart
                editSelectionFocus = selEnd
            }
            val curFocus = editSelectionFocus.coerceIn(0, len)
            val nextFocus = when (dir) {
                EditPanelController.EditAction.LEFT -> (curFocus - 1).coerceAtLeast(0)
                EditPanelController.EditAction.RIGHT -> (curFocus + 1).coerceAtMost(len)
                EditPanelController.EditAction.HOME -> {
                    val nl = text.lastIndexOf('\n', (curFocus - 1).coerceAtLeast(0))
                    if (nl >= 0) nl + 1 else 0
                }
                EditPanelController.EditAction.END -> {
                    val nl = text.indexOf('\n', curFocus)
                    if (nl >= 0) nl else len
                }
                else -> return false
            }
            editSelectionFocus = nextFocus
            return ic.setSelection(editSelectionAnchor, nextFocus)
        }

        if (!selecting) resetEditSelectionAnchor()

        when (action) {
            EditPanelController.EditAction.UP -> {
                if (selecting) {
                    resetEditSelectionAnchor()
                    sendShiftedKey(KeyEvent.KEYCODE_DPAD_UP)
                } else {
                    sendKey(KeyEvent.KEYCODE_DPAD_UP)
                }
            }
            EditPanelController.EditAction.DOWN -> {
                if (selecting) {
                    resetEditSelectionAnchor()
                    sendShiftedKey(KeyEvent.KEYCODE_DPAD_DOWN)
                } else {
                    sendKey(KeyEvent.KEYCODE_DPAD_DOWN)
                }
            }
            EditPanelController.EditAction.LEFT -> {
                if (selecting) {
                    if (!extendSelectionByExtractedText(action)) sendShiftedKey(KeyEvent.KEYCODE_DPAD_LEFT)
                } else {
                    sendKey(KeyEvent.KEYCODE_DPAD_LEFT)
                }
            }
            EditPanelController.EditAction.RIGHT -> {
                if (selecting) {
                    if (!extendSelectionByExtractedText(action)) sendShiftedKey(KeyEvent.KEYCODE_DPAD_RIGHT)
                } else {
                    sendKey(KeyEvent.KEYCODE_DPAD_RIGHT)
                }
            }
            EditPanelController.EditAction.HOME -> {
                if (selecting) {
                    if (!extendSelectionByExtractedText(action)) sendShiftedKey(KeyEvent.KEYCODE_MOVE_HOME)
                } else {
                    sendKey(KeyEvent.KEYCODE_MOVE_HOME)
                }
            }
            EditPanelController.EditAction.END -> {
                if (selecting) {
                    if (!extendSelectionByExtractedText(action)) sendShiftedKey(KeyEvent.KEYCODE_MOVE_END)
                } else {
                    sendKey(KeyEvent.KEYCODE_MOVE_END)
                }
            }
            EditPanelController.EditAction.SELECT_ALL -> {
                resetEditSelectionAnchor()
                ic.performContextMenuAction(android.R.id.selectAll)
            }
            EditPanelController.EditAction.COPY -> ic.performContextMenuAction(android.R.id.copy)
            EditPanelController.EditAction.CUT -> {
                resetEditSelectionAnchor()
                val cutText = runCatching { ic.getSelectedText(0)?.toString() }.getOrNull().orEmpty()
                val ok = ic.performContextMenuAction(android.R.id.cut) ||
                    run { sendKey(KeyEvent.KEYCODE_X, KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON); true }
                if (ok && cutText.isNotEmpty()) {
                    activeEditorInstance.recordUndoDelete(cutText)
                }
            }
            EditPanelController.EditAction.PASTE -> {
                resetEditSelectionAnchor()
                val clipText = runCatching {
                    val cm = service.getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                        as? android.content.ClipboardManager
                    cm?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(service)?.toString()
                }.getOrNull().orEmpty()
                if (ic.performContextMenuAction(android.R.id.paste) && clipText.isNotEmpty()) {
                    activeEditorInstance.recordUndoInsert(clipText)
                }
            }
            EditPanelController.EditAction.UNDO -> {
                resetEditSelectionAnchor()
                if (!activeEditorInstance.performImeUndo()) {
                    if (!ic.performContextMenuAction(android.R.id.undo)) {
                        sendKey(KeyEvent.KEYCODE_Z, KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON)
                    }
                }
            }
            EditPanelController.EditAction.DELETE -> {
                resetEditSelectionAnchor()
                val deleted = runCatching {
                    ic.getSelectedText(0)?.toString()?.takeIf { it.isNotEmpty() }
                        ?: ic.getTextBeforeCursor(1, 0)?.toString()
                }.getOrNull().orEmpty()
                sendKey(KeyEvent.KEYCODE_DEL)
                if (deleted.isNotEmpty()) {
                    activeEditorInstance.recordUndoDelete(deleted)
                }
            }
        }
    }

    /** 懸浮 preedit 點擊音節觸發局部前綴鎖定：統一經由 ENGINE_LOCK 與多鍵狀態機同步（多鍵走後台線程避開主線程解碼守衛）。 */
    fun onPreeditSyllableTapped(syllableIdx: Int) {
        if (syllableIdx <= 0) return
        if (!isMultiKeyMode()) {
            val locked = withEngineLock { Hkrime.lockPrefixSyllables(syllableIdx) }
            if (locked) service.updateComposing()
            return
        }
        launch(com.hazukieq.hkrime.core.HkrimeEngineExecutor.dispatcher) {
            val locked = withEngineLock {
                multiKeyController?.flushPendingRestoreLocked()
                if (!Hkrime.lockPrefixSyllables(syllableIdx)) return@withEngineLock false
                val actual = Hkrime.getInput().orEmpty()
                composition.input(actual)
                multiKeyController?.phonetics = composition.phonetics
                PreeditPresentation.invalidate(composition.selectedText, composition.phonetics)
                multiKeyController?.invalidateForEngine()
                true
            }
            if (!locked) return@launch
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                service.updateComposing()
                refreshMultiKey()
            }
        }
    }

    /**
     * 左列音節行：確認一段完整音節（消費實際匹配跨度）。
     * 字母行統一走 [onInitialLetter]：還有待確認碼就確認首拼，否則替換最後一段的首拼。
     */
    private fun confirmMultiKeyPhonetic(reading: String, initialOnly: Boolean, contextKey: String) {
        withEngineLock {
            if (!isMultiKeyMode()) return@withEngineLock
            multiKeyController?.flushPendingRestoreLocked()
            val local = EngineLocalState.read()
            if (!composition.bindEditor(currentEditorIdentity())) return@withEngineLock
            composition.input(local.remaining)
            val expectedKey = CandidateSelection.phoneticContextKey(
                local.remaining,
                composition.phonetics.size,
            )
            if (!CandidateSelection.isCurrent(contextKey, expectedKey)) {
                refreshMultiKey()
                return@withEngineLock
            }
            if (!composition.confirmPhonetic(reading, initialOnly)) return@withEngineLock
            applyPhoneticChange()
        }
    }

    /** 左列字母行：確認下一段首拼或細化最後一段（同一份原碼，不另消費）。 */
    private fun onInitialLetter(letter: String) {
        withEngineLock {
            if (!isMultiKeyMode()) return@withEngineLock
            multiKeyController?.flushPendingRestoreLocked()
            val local = EngineLocalState.read()
            if (!composition.bindEditor(currentEditorIdentity())) return@withEngineLock
            composition.input(local.remaining)
            if (!composition.onInitialLetter(letter)) return@withEngineLock
            applyPhoneticChange()
        }
    }

    /**
     * 拼音確認/細化後立刻用緩存或樂觀快照推進左列與預覽（<1ms），
     * 同時把引擎原碼重放與全量枚舉交給後台線程無縫補齊。
     */
    private fun applyPhoneticChange() {
        val rem = composition.remaining
        val confirmed = composition.phonetics
        val full = panelWanted || isCandidatePanelShown()
        multiKeyController?.scheduleRestore(rem, confirmed)
        PreeditPresentation.invalidate(composition.selectedText, confirmed)
        preservePanelReading = false
        val instant = multiKeyController?.lookupCached(rem, confirmed, full)
            ?: optimisticPhoneticForActiveProfile(rem, confirmed)
        if (instant != null) {
            onMultiKeySnapshot(instant)
        } else {
            service.updateComposing()
        }
        refreshMultiKey()
    }

    /** 統一多鍵樂觀瞬時快照（客語 12 鍵、普通話 9 鍵及後續多鍵方案共用同一構建器）。 */
    private fun optimisticPhoneticForActiveProfile(
        remaining: String,
        confirmed: List<com.hazukieq.hkrime.core.multikey.PhoneticSelection>,
    ): PanelSnapshot? = MultiKeySnapshotBuilder.optimisticPhonetic(
        previous = currentSnapshot,
        remaining = remaining,
        phonetics = confirmed,
        profile = MultiKeyProfile.active,
    )

    /** 切換展開面板；空候選時 ▼ 的語義是「收起鍵盤」。 */
    fun toggleCandidatePanel() {
        val hw = handwritingPanelController
        if (hw != null && (hw.isShown || (isCandidatePanelShown() && hw.hasPendingCandidates()))) {
            if (isCandidatePanelShown()) {
                candidatePanelController?.hide()
                candidateView?.setPanelOpen(false)
                hw.setCanvasVisible(true)
            } else {
                val hwSnap = hw.buildPanelSnapshot()
                if (hwSnap != null) {
                    val panel = ensureCandidatePanelController()
                    hw.setCanvasVisible(false)
                    panel?.submit(hwSnap)
                    panel?.show()
                    candidateView?.setPanelOpen(panel?.isShown == true)
                } else {
                    HkrimeService.getService().requestHideSelf(0)
                }
            }
            return
        }
        if (isMultiKeyMode()) {
            if (panelWanted || isCandidatePanelShown()) hideCandidatePanel() else showCandidatePanel()
            return
        }
        if (isCandidatePanelShown()) {
            hideCandidatePanel()
            return
        }
        if (!Hkrime.isComposing()) {
            HkrimeService.getService().requestHideSelf(0)
            return
        }
        showCandidatePanel()
    }

    fun showCandidatePanel() {
        if (!Hkrime.isComposing()) return
        panelWanted = true
        if (isMultiKeyMode()) {
            // 保持鍵盤可見，完整快照到達才展示面板，不在主線程同步枚舉。
            refreshMultiKey()
        } else {
            refreshDirectPanel(showIfHidden = true, preserveReading = false, reason = "show")
        }
        candidateView?.setPanelOpen(candidatePanelController?.isShown == true)
    }

    /**
     * 非多鍵方案（26 鍵音碼、雙拼、五筆、部件拆字等直出方案）展開面板單次異步刷新：
     * - 與多鍵方案對齊：保持鍵盤/當前內容可見，後台一次構建首屏完整快照（CONFIRM_RECOMMEND_LIMIT=120，
     *   底部「全部」按需懶加載至 CONFIRM_ALL_LIMIT=1000）後一次性提交並展示；
     * - 徹底消除兩段式刷新（60→600）引起的左列分組跳變與閃爍，同時避免 600 條生僻擴展漢字一次性湧入
     *   FlexboxLayoutManager 導致主線程掉幀卡死；
     * - 後續按鍵、點選或收起面板時立即取消在途後台任務。
     */
    private fun refreshDirectPanel(
        showIfHidden: Boolean,
        preserveReading: Boolean,
        reason: String = "refresh",
    ) {
        directExpandJob?.cancel()
        directExpandJob = launch(kotlinx.coroutines.Dispatchers.Default) {
            val t0 = System.nanoTime()
            val fullSnapshot = buildDirectSnapshot(PanelTuning.CONFIRM_RECOMMEND_LIMIT)
            val buildMs = (System.nanoTime() - t0) / 1_000_000L
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                if (!panelWanted || !activeInputPipeline().isDirect) return@withContext
                if (fullSnapshot.isEmpty || !Hkrime.isComposing()) {
                    if (!showIfHidden) hideCandidatePanel()
                    return@withContext
                }
                if (!showIfHidden && !isCandidatePanelShown()) return@withContext
                lastDirectContextKey = fullSnapshot.contextKey
                val tUi = System.nanoTime()
                val panel = ensureCandidatePanelController()
                panel?.submit(fullSnapshot, preserveReading = preserveReading)
                if (showIfHidden && panel?.isShown != true) {
                    panel?.show()
                }
                candidateView?.setPanelOpen(panel?.isShown == true)
                val uiMs = (System.nanoTime() - tUi) / 1_000_000L
                com.hazukieq.hkrime.util.DiagLog.d(
                    "direct-panel",
                    "reason=$reason code=${fullSnapshot.input} groups=${fullSnapshot.groups.size} items=${fullSnapshot.recommend.size} hasMore=${fullSnapshot.hasMore} build=${buildMs}ms ui=${uiMs}ms",
                )
            }
        }
    }

    /** 展開面板滾動到底部點擊「全部」：後台按需枚舉至 CONFIRM_ALL_LIMIT（1000）。 */
    private fun loadAllPanelCandidates() {
        if (!panelWanted || !isCandidatePanelShown() || !Hkrime.isComposing()) return
        if (activeInputPipeline().isMultiKey) {
            multiKeyController?.refresh(immediate = true, full = true, loadAll = true)
            return
        }
        directExpandJob?.cancel()
        directExpandJob = launch(kotlinx.coroutines.Dispatchers.Default) {
            val fullSnapshot = buildDirectSnapshot(PanelTuning.CONFIRM_ALL_LIMIT)
            if (fullSnapshot.isEmpty) return@launch
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                if (panelWanted && isCandidatePanelShown() && activeInputPipeline().isDirect) {
                    candidatePanelController?.submit(fullSnapshot, preserveReading = true)
                }
            }
        }
    }

    /**
     * 26 鍵音碼原生左列過濾：設置 hkrime-core `hkrime_first_syllable` 屬性（`""` / `"<len>"` / `"<len>:<syl>"`），
     * 由引擎建圖期 O(1) 原地重算活躍段並刷新面板，保留已選前綴與左列高亮。
     */
    private fun applyDirectRailFilter(filter: String, @Suppress("UNUSED_PARAMETER") reading: String) {
        if (activeInputPipeline().isMultiKey || !Hkrime.isComposing()) return
        directExpandJob?.cancel()
        withEngineLock {
            runCatching {
                Hkrime.setProperty("hkrime_first_syllable", filter)
                Hkrime.getContexts()
            }
        }
        lastDirectContextKey = ""
        refreshDirectPanel(showIfHidden = false, preserveReading = true, reason = "railFilter")
    }

    fun hideCandidatePanel() {
        panelWanted = false
        lastDirectContextKey = ""
        directExpandJob?.cancel()
        directExpandJob = null
        if (activeInputPipeline().isDirect) {
            withEngineLock {
                runCatching {
                    if (!Hkrime.getProperty("hkrime_first_syllable").isNullOrEmpty()) {
                        Hkrime.setProperty("hkrime_first_syllable", "")
                        Hkrime.getContexts()
                    }
                }
            }
        }
        candidatePanelController?.hide()
        symbolPanelController?.hide()
        editPanelController?.hide()
        clipboardPanelController?.hide()
        quickSheetPanelController?.hide()
        candidateView?.setPanelOpen(false)
        syncKeyboardSyllableSidebar()
        if (Hkrime.isComposing()) {
            runCatching { service.updateComposing() }
                .onFailure { Timber.e(it, "%s: hide updateComposing failed", activePipelineLogTag()) }
        }
    }

    /** 12 鍵快照落地：條與面板同源，面板保持打開直到輸入清空。 */
    private fun onMultiKeySnapshot(snapshot: PanelSnapshot) {
        if (lastKeyAtNs != 0L) {
            // 量「按鍵 → 候選條落地」延遲：僅對非空快照計時（避免切輸入框清空組合產生假長耗時）
            if (!snapshot.isEmpty && com.hazukieq.hkrime.BuildConfig.DEBUG) {
                Timber.d(
                    "%s:latency %.1fms input=[%s] items=%d",
                    activePipelineLogTag(),
                    (System.nanoTime() - lastKeyAtNs) / 1e6,
                    snapshot.input,
                    snapshot.barItems.size,
                )
            }
            lastKeyAtNs = 0L
        }
        if (snapshot.isEmpty) {
            if (!composition.active) panelWanted = false
        }
        currentSnapshot = snapshot
        val preferredChanged = PreeditPresentation.publish(snapshot, composition.selectedText)
        candidateBarBinder?.bind(snapshot)
        if (panelWanted || candidatePanelController != null) {
            val panel = if (panelWanted) ensureCandidatePanelController() else candidatePanelController
            panel?.submit(snapshot, preserveReading = preservePanelReading)
            preservePanelReading = false
            if (panelWanted && snapshot.groups.isNotEmpty() && panel?.isShown != true) {
                panel?.show()
            }
        } else {
            preservePanelReading = false
        }
        if (snapshot.isEmpty || (!snapshot.hasCandidates && snapshot.fallback == null && snapshot.phonetics.isEmpty())) {
            if (candidatePanelController?.isShown == true) candidatePanelController?.hide()
        }
        // 面板可能被 submit() 自動收起（上屏後無剩餘碼），箭頭方向要跟著回到 ▼
        candidateView?.setPanelOpen(candidatePanelController?.isShown == true)
        syncKeyboardSyllableSidebar(snapshot)
        // 首選變化或上一幀未完成讀音渲染時補畫 preedit，使用已發布快照；
        // 同時同步嵌入式輸入框預覽（内部有等值去重，未變化時 0 開銷）。
        if (Hkrime.isComposing() || composition.active) {
            if (preferredChanged) {
                refreshPreeditAfterSnapshot()
            } else {
                activeEditorInstance.updateComposingText()
            }
        }
    }

    /** 同步標準非 26 鍵原生左側固定列（與 KeyboardView 同屬鍵盤層，不隨覆蓋面板開合反覆顯隱）。 */
    @JvmOverloads
    fun syncKeyboardSyllableSidebar(snapshot: PanelSnapshot = currentSnapshot) {
        val keyboard = runCatching { service.keyboardSwitcher?.currentKeyboard }.getOrNull()
        keyboardSyllableSidebarController?.sync(
            snapshot = snapshot,
            keyboard = keyboard,
            isNon26Phonetic = isMultiKeyMode(),
        )
    }

    /**
     * 快照落地後重畫一次編碼區（preedit）：`getComposition()` 讀的正是上面剛發布的
     * 「候選條第一條」，而按鍵鏈路裡的 `updateComposing()` 在快照之前就跑了 —— 不補這一下，
     * preedit 會永遠落後一個按鍵（顯示上一條候選的讀音）。只在首條變化時做，避免每鍵重畫。
     *
     * `updateComposing()` 內部會再走 [onCandidatesRefreshed]；這裡抑制那一次，因為當前快照
     * 已經是最新的（再刷只是一次緩存命中 + 重複一次 bind）。
     */
    private fun refreshPreeditAfterSnapshot() {
        suppressSnapshotRefresh = true
        runCatching { service.updateComposing() }
            .onFailure { Timber.e(it, "%s: preedit refresh failed", activePipelineLogTag()) }
        suppressSnapshotRefresh = false
    }

    private val composition = CompositionSession()
    private var preservePanelReading = false
    private var rawEngineCommitAllowed = false

    /** 所有 12 鍵來源先證實消費範圍，再寫同一份選擇日誌。 */
    private fun chooseMultiKey(item: CandidateItem, contextKey: String, origin: CompositionSession.Origin) {
        withEngineLock {
            multiKeyController?.flushPendingRestoreLocked()
            if (!composition.bindEditor(currentEditorIdentity())) {
                Timber.w("bar_tap_drop reason=bindEditor_mismatch origin=%s text=%s", origin, item.text)
                cancelMultiKeyComposition()
                refreshMultiKey()
                return@withEngineLock
            }
            val local = EngineLocalState.read()
            val actualKey = multiKeyController?.contextKey(local).orEmpty()
            if (!CandidateSelection.isCurrent(contextKey, actualKey) || local.remaining.isEmpty()) {
                Timber.w(
                    "bar_tap_drop reason=stale_context origin=%s text=%s expected=%s actual=%s remaining=%s",
                    origin, item.text, contextKey.replace('\u0000', '|'), actualKey.replace('\u0000', '|'), local.remaining,
                )
                multiKeyController?.invalidateForEngine()
                refreshMultiKey()
                return@withEngineLock
            }
            // 標點/符號不是 12 鍵碼串，沒有可證實的碼位消費：交引擎選中並提交。
            if (!CompositionInput.isCodeString(local.input)) {
                selectEngineCandidate(item)
                return@withEngineLock
            }
            val consumed = CandidateSelection.consumedEnd(item, local.remaining, origin) ?: run {
                Timber.w("%s: unresolved selection text=%s reading=%s", activePipelineLogTag(), item.text, item.comment)
                refreshMultiKey()
                return@withEngineLock
            }
            Timber.i(
                "%s: pick text=%s reading=%s nativeEnd=%s consumed=%d remaining=%s origin=%s",
                activePipelineLogTag(), item.text, item.inputSpan?.reading, item.engineSpan?.end, consumed, local.remaining, origin,
            )
            // 預先捕獲當前候選條首項（在 invalidateForEngine 之前），供未走原生 select_candidate 時補報糾錯。
            val topBarBeforePick = multiKeyController?.snapshot?.barEntries?.firstOrNull()
            if (composition.picks.isEmpty()) {
                val topEnd = topBarBeforePick?.inputSpan?.end ?: topBarBeforePick?.engineSpan?.end
                initialFullSpanTop1 = if (topBarBeforePick != null && topEnd == local.remaining.length) {
                    topBarBeforePick.text
                } else {
                    null
                }
            }
            // 原生部分選中不應與 App 日誌並存；保留原碼，退格仍可交引擎撤回。
            if (local.consumedEnd != 0) {
                Timber.w(
                    "bar_tap_drop reason=native_consumed_nonzero origin=%s text=%s consumedEnd=%d remaining=%s",
                    origin, item.text, local.consumedEnd, local.remaining,
                )
                refreshMultiKey()
                return@withEngineLock
            }
            composition.input(local.remaining)
            if (!composition.pick(item.text, item.inputSpan!!.reading, consumed, origin)) {
                Timber.w(
                    "bar_tap_drop reason=composition_pick_rejected origin=%s text=%s consumed=%d remaining=%s phonetics=%s completed=%s",
                    origin, item.text, consumed, composition.remaining, composition.phonetics, composition.completed() != null,
                )
                refreshMultiKey()
                return@withEngineLock
            }
            preservePanelReading = true
            multiKeyController?.invalidateForEngine()
            PreeditPresentation.invalidate(composition.selectedText, composition.phonetics)
            if (composition.remaining.isNotEmpty()) {
                // 分段前端選詞不走 select_candidate：若同跨度下跳過首候選，補報糾錯信號。
                if (topBarBeforePick != null && topBarBeforePick.text != item.text) {
                    val topEnd = topBarBeforePick.inputSpan?.end ?: topBarBeforePick.engineSpan?.end
                    if (topEnd == consumed) {
                        Hkrime.recordCorrection(item.text, topBarBeforePick.text)
                    }
                }
                restoreMultiKeyCode(composition.remaining)
            } else {
                // 僅單段整選時走原生 select_candidate；多段拼接（如 碳+基+米）若對末段提前 select_candidate
                // 會把末段逆序寫在前面，且前序片段走 learnPhrase 不記相鄰 bigram（導致高頻二元組自動成詞永不觸發）。
                // 多段統一由 commitCompletedSelection 按原始從左到右順序逐段 recordCommit + 整詞 learnPhrase。
                var nativeSelected = false
                if (composition.picks.size <= 1 && item.index >= 0 && item.engineSpan != null) {
                    // 快照 contextKey 已在同一引擎鎖內驗證；篩選後的 index 仍是原 menu 全局下標。
                    nativeSelected = runCatching {
                        val ok = Hkrime.select_candidate(item.index)
                        Hkrime.getContexts()
                        Hkrime.getCommit()
                        ok
                    }.getOrDefault(false)
                }
                if (!nativeSelected) {
                    // 未走原生 select_candidate 時，由前端補報同跨度跳選糾錯。
                    if (topBarBeforePick != null && topBarBeforePick.text != item.text) {
                        val topEnd = topBarBeforePick.inputSpan?.end ?: topBarBeforePick.engineSpan?.end
                        if (topEnd == consumed) {
                            Hkrime.recordCorrection(item.text, topBarBeforePick.text)
                        }
                    }
                    // 多段拼詞上屏（如逐字/逐詞拼出組合）若結果不同於本輪初始整串首候選，補報整串糾錯閉環。
                    val initTop1 = initialFullSpanTop1
                    if (composition.picks.size >= 2 && !initTop1.isNullOrEmpty() &&
                        composition.selectedText != initTop1
                    ) {
                        Hkrime.recordCorrection(composition.selectedText, initTop1)
                    }
                }
                initialFullSpanTop1 = null
                Hkrime.clearComposition()
                commitCompletedSelection(nativeSelectedLastPick = nativeSelected)
            }
            setSegmentAnchor(composition.selectedText.lastOrNull())
            service.updateComposing()
            refreshMultiKey()
        }
    }

    /** 非碼串（標點/符號）候選：不記選擇日誌，交引擎選中並立即提交。 */
    private fun selectEngineCandidate(item: CandidateItem) {
        if (item.index < 0) {
            refreshMultiKey()
            return
        }
        val ok = runCatching { Hkrime.select_candidate(item.index) }.getOrDefault(false)
        if (!ok) {
            Timber.w("%s: engine candidate %d not selectable", activePipelineLogTag(), item.index)
            refreshMultiKey()
            return
        }
        runCatching { Hkrime.getContexts() }
        // 使用者明確點選的非碼串候選，允許本次引擎 commit buffer 直通編輯器。
        rawEngineCommitAllowed = true
        activeEditorInstance.commitEngineText()
        service.updateComposing()
        refreshMultiKey()
    }

    private fun commitCompletedSelection(nativeSelectedLastPick: Boolean = false) {
        val completed = composition.completed() ?: return
        // false/例外保留完整 journal 與許可，使用者仍可退格重選或確認重試。
        runCatching { activeEditorInstance.commitText(completed.text, false) }
            .onSuccess {
                // 將前端分段拼接或未經原生 select_candidate 的選擇回寫引擎（避免重複記賬與 Channel B 自我循環污染）
                val validPicks = completed.picks.filter { it.text.isNotEmpty() && it.reading.isNotBlank() }
                if (nativeSelectedLastPick) {
                    // 末段已由 select_candidate 寫入 UserLexicon + Channel B；前序片段僅補學詞頻（不逆序污染 preceding_text_）
                    for (pick in completed.picks.dropLast(1)) {
                        if (pick.text.isNotEmpty() && pick.reading.isNotBlank()) {
                            Hkrime.learnPhrase(pick.text, pick.reading.trim())
                        }
                    }
                } else {
                    for (pick in validPicks) {
                        Hkrime.recordCommit(pick.text, pick.reading.trim())
                    }
                }
                if (validPicks.size >= 2 && validPicks.size == completed.picks.size) {
                    val fullReading = validPicks.joinToString(" ") { it.reading.trim() }
                    val syllableCount = fullReading.split(' ').count { it.isNotEmpty() }
                    if (syllableCount in 2..16) {
                        Hkrime.learnPhrase(completed.text, fullReading)
                    }
                }
                if (validPicks.isNotEmpty()) {
                    Hkrime.scheduleFlushDebounced()
                }
                // 這輪已提交：清掉已確認序列的會話屬性，下一次按鍵建菜單不能沿用舊過濾/簡拼開關。
                Hkrime.setProperty(com.hazukieq.hkrime.core.multikey.InitialDisambiguation.PROPERTY, "")
                multiKeyController?.phonetics = emptyList()
            }
            .onFailure { Timber.e(it, "%s: editor commit failed", activePipelineLogTag()) }
    }

    /** 編輯器寫入前的最後守衛：生產與離線測試共用 commitThrough 交易。 */
    private fun currentEditorIdentity() = CompositionSession.EditorIdentity(
        activeEditorInstance.editorInfo, activeEditorInstance.inputConnection,
    )

    fun onEditorSessionChanged() {
        withEngineLock {
            val editor = currentEditorIdentity()
            if (!composition.bindEditor(editor)) {
                cancelMultiKeyComposition()
                composition.bindEditor(editor)
            }
        }
    }

    fun commitEditorText(text: String, editor: CompositionSession.EditorIdentity, write: () -> Boolean): Boolean = withEngineLock {
        if (!editor.same(currentEditorIdentity())) return@withEngineLock false
        if (!composition.belongsTo(editor)) {
            cancelMultiKeyComposition()
            return@withEngineLock false
        }
        if (!composition.active) {
            return@withEngineLock if (isMultiKeyMode() && Hkrime.isComposing()) false else write()
        }
        composition.commitThrough(text, editor, write) ?: return@withEngineLock false
        PreeditPresentation.invalidate("")
        Hkrime.setProperty(com.hazukieq.hkrime.core.multikey.InitialDisambiguation.PROPERTY, "")
        multiKeyController?.phonetics = emptyList()
        multiKeyController?.invalidateForEngine()
        true
    }

    private fun restoreMultiKeyCode(code: String) {
        multiKeyController?.phonetics = composition.phonetics
        Hkrime.setProperty(com.hazukieq.hkrime.core.multikey.InitialDisambiguation.PROPERTY,
            com.hazukieq.hkrime.core.multikey.PhoneticSelection.constraint(composition.phonetics))
        MultiKeyController.replayEngineCodeLocked(code, syncTokenBindings)
    }

    /** 原生 buffer 不等同於使用者完成選擇。拒絕意外提交並還原待選碼。 */
    fun consumeMultiKeyEngineCommit(): Boolean = withEngineLock {
        val committed = Hkrime.getCommit()
        val allowRaw = rawEngineCommitAllowed
        rawEngineCommitAllowed = false
        if (committed && allowRaw && !composition.active) {
            activeEditorInstance.commitText(Hkrime.getCommitText(), false)
        } else if (committed) {
            Timber.w("%s: blocked unsolicited engine commit; remaining=%s", activePipelineLogTag(), composition.remaining)
            restoreMultiKeyCode(composition.remaining)
        } else {
            val actual = Hkrime.getInput().orEmpty()
            when {
                actual.isEmpty() && composition.remaining.isNotEmpty() -> restoreMultiKeyCode(composition.remaining)
                // 標點/符號不是碼串：不進 12 鍵選擇日誌，等用戶明確點選後直通提交。
                !CompositionInput.isCodeString(actual) -> composition.cancel()
                else -> composition.input(actual)
            }
        }
        PreeditPresentation.invalidate(composition.selectedText, composition.phonetics)
        service.updateComposing()
        committed
    }

    fun hasMultiKeySession(): Boolean = composition.active

    /** 在引擎處理按鍵前保存預期碼，防止 auto_commit 清空後無法恢復剛按的鍵。 */
    fun beforeMultiKeyEngineKey(event: IntArray) {
        if (!isMultiKeyMode() || Hkrime.isAsciiMode() || event.isEmpty()) return
        if (event.size > 1 && event[1] and Hkrime.META_RELEASE_ON != 0) return
        onEditorSessionChanged()
        multiKeyController?.flushPendingRestoreLocked()
        if (Hkrime.getInput().isNullOrEmpty() && composition.remaining.isNotEmpty()) {
            restoreMultiKeyCode(composition.remaining)
        }
        val code = Hkrime.getInput().orEmpty()
        val caret = runCatching { Hkrime.getCaretPos() }.getOrDefault(code.length)
        val intent = CompositionInput.beforeKey(code, caret, event[0], composition.canUndo)
        rawEngineCommitAllowed = intent.allowRawCommit
        composition.input(intent.code)
        multiKeyController?.phonetics = composition.phonetics
        PreeditPresentation.invalidate(composition.selectedText, composition.phonetics)
        multiKeyController?.invalidateForEngine()
    }

    /** 軟鍵盤與實體鍵盤共用；回車/空格只選一次，不強制提交尾碼。 */
    fun handleMultiKeyKey(keyCode: Int): Boolean {
        if (!isMultiKeyMode() || (!composition.active && !Hkrime.isComposing())) return false
        if (keyCode == KeyEvent.KEYCODE_ESCAPE || keyCode == KeyEvent.KEYCODE_BACK) {
            cancelMultiKeyComposition()
            service.updateComposing()
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_DEL) {
            // 快路徑：僅撤銷左列拼音確認時，不需先在主線程 flush 上一次後台重放（即將被新約束覆蓋），
            // 避免剛點完左列緊接著退格時主線程被上一次 80~100ms 後台枚舉阻塞。
            if (composition.phonetics.isNotEmpty() && composition.shouldUndoOnBackspace) {
                val prevRemaining = composition.remaining
                val restored = composition.undo()
                val rem = restored ?: composition.remaining
                if (rem == prevRemaining) {
                    val confirmed = composition.phonetics
                    val full = panelWanted || isCandidatePanelShown()
                    multiKeyController?.scheduleRestore(rem, confirmed)
                    PreeditPresentation.invalidate(composition.selectedText, confirmed)
                    preservePanelReading = true
                    val instant = multiKeyController?.lookupCached(rem, confirmed, full)
                        ?: optimisticPhoneticForActiveProfile(rem, confirmed)
                    if (instant != null) {
                        onMultiKeySnapshot(instant)
                    } else if (multiKeyController == null) {
                        service.updateComposing()
                    }
                    refreshMultiKey()
                    return true
                }
                // 意外走到原碼變化分支（防禦性兜底）：同步還原引擎原碼
                withEngineLock {
                    restoreMultiKeyCode(rem)
                    multiKeyController?.invalidateForEngine()
                    PreeditPresentation.invalidate(composition.selectedText, composition.phonetics)
                    preservePanelReading = true
                }
                service.updateComposing()
                refreshMultiKey()
                return true
            }
            var prevRemaining = ""
            var restoredCode: String? = null
            var shouldUndo = false
            withEngineLock {
                multiKeyController?.flushPendingRestoreLocked()
                prevRemaining = composition.remaining
                shouldUndo = composition.shouldUndoOnBackspace
                if (shouldUndo) {
                    restoredCode = composition.undo()
                    val rem = restoredCode ?: composition.remaining
                    if (rem != prevRemaining) {
                        // 撤銷了選字（剩餘原碼已變化）：同步還原引擎原碼並使舊緩存失效，
                        // 防止樂觀快照閃出舊尾碼候選，也避免連按退格或按鍵釋放時讀到過期輸入。
                        restoreMultiKeyCode(rem)
                        multiKeyController?.invalidateForEngine()
                    } else {
                        // 僅撤銷拼音確認（原碼未變）：保留瞬時緩存/樂觀切換體驗，後台重放約束。
                        multiKeyController?.scheduleRestore(rem, composition.phonetics)
                    }
                    PreeditPresentation.invalidate(composition.selectedText, composition.phonetics)
                    preservePanelReading = true
                }
            }
            if (!shouldUndo) return false
            val rem = restoredCode ?: composition.remaining
            val confirmed = composition.phonetics
            val full = panelWanted || isCandidatePanelShown()
            if (rem != prevRemaining) {
                service.updateComposing()
                refreshMultiKey()
                return true
            }
            val instant = multiKeyController?.lookupCached(rem, confirmed, full)
                ?: optimisticPhoneticForActiveProfile(rem, confirmed)
            if (instant != null) {
                onMultiKeySnapshot(instant)
            } else if (multiKeyController == null) {
                service.updateComposing()
            }
            refreshMultiKey()
            return true
        }
        if (keyCode in KeyEvent.KEYCODE_1..KeyEvent.KEYCODE_9) {
            val idx = keyCode - KeyEvent.KEYCODE_1
            val item = currentSnapshot.barItems.getOrNull(idx)
            if (item != null) {
                chooseMultiKey(item, currentSnapshot.contextKey, CompositionSession.Origin.BAR)
            } else {
                refreshMultiKey()
            }
            return true
        }
        if (keyCode != KeyEvent.KEYCODE_SPACE && keyCode != KeyEvent.KEYCODE_ENTER) return false
        if (composition.remaining.isEmpty() && composition.confirmSelected()) {
            commitCompletedSelection()
            service.updateComposing()
            refreshMultiKey()
            return true
        }
        val origin = if (keyCode == KeyEvent.KEYCODE_SPACE) CompositionSession.Origin.SPACE else CompositionSession.Origin.RETURN
        val item = currentSnapshot.barItems.firstOrNull()
        if (item != null) chooseMultiKey(item, currentSnapshot.contextKey, origin) else refreshMultiKey()
        return true
    }

    /**
     * 12 鍵與 26 鍵共用的組字期特殊鍵保護：
     * 1) 忽略開頭或連續重複的分詞符 `'`；
     * 2) 若光標前意外存在多個連續 `'`，單次退格一併刪除。
     */
    fun handleComposingSpecialKey(keyCode: Int, metaState: Int): Boolean {
        if (metaState != 0) return false
        if (keyCode == KeyEvent.KEYCODE_APOSTROPHE && (Hkrime.isComposing() || composition.active)) {
            return withEngineLock {
                if (isMultiKeyMode()) multiKeyController?.flushPendingRestoreLocked()
                val input = Hkrime.getInput().orEmpty()
                val caret = runCatching { Hkrime.getCaretPos() }.getOrDefault(input.length)
                CompositionInput.shouldIgnoreDelimiter(input, caret, allowWhenEmpty = false)
            }
        }
        if (keyCode == KeyEvent.KEYCODE_DEL && Hkrime.isComposing()) {
            return withEngineLock {
                if (isMultiKeyMode()) multiKeyController?.flushPendingRestoreLocked()
                val input = Hkrime.getInput().orEmpty()
                val caret = runCatching { Hkrime.getCaretPos() }.getOrDefault(input.length)
                val count = CompositionInput.backspaceCount(input, caret)
                if (count <= 1) return@withEngineLock false
                if (isMultiKeyMode() && !Hkrime.isAsciiMode()) {
                    onEditorSessionChanged()
                    rawEngineCommitAllowed = false
                    composition.input(CompositionInput.applyBackspace(input, caret))
                    multiKeyController?.phonetics = composition.phonetics
                    PreeditPresentation.invalidate(composition.selectedText, composition.phonetics)
                    multiKeyController?.invalidateForEngine()
                }
                val backEvent = Event.getEngineEvent(KeyEvent.KEYCODE_DEL, 0)
                repeat(count) {
                    if (!Hkrime.isComposing()) return@repeat
                    Hkrime.onKey(backEvent)
                }
                activeEditorInstance.commitEngineText()
                true
            }
        }
        // 3) 碼表方案（五筆/五筆畫/部件拆字）無匹配候選時按空格或回車：
        //    對齊搜狗等主流輸入法，清空無效編碼且不上屏原碼（直接為空）。
        if ((keyCode == KeyEvent.KEYCODE_SPACE || keyCode == KeyEvent.KEYCODE_ENTER) &&
            !isMultiKeyMode() &&
            !Hkrime.isAsciiMode() &&
            Hkrime.isComposing() &&
            activeInputPipeline() == com.hazukieq.hkrime.core.panel.InputPipeline.TABLE
        ) {
            val isEmptyTable = withEngineLock {
                val cands = Hkrime.getCandidates()
                cands == null || cands.isEmpty()
            }
            if (isEmptyTable) {
                withEngineLock { Hkrime.clearComposition() }
                hideCandidatePanel()
                service.updateComposing()
                return true
            }
        }
        return false
    }

    fun cancelMultiKeyComposition() {
        withEngineLock {
            val hadSession = composition.active || isMultiKeyMode()
            composition.cancel()
            multiKeyController?.phonetics = emptyList()
            Hkrime.setProperty(com.hazukieq.hkrime.core.multikey.InitialDisambiguation.PROPERTY, "")
            rawEngineCommitAllowed = false
            PreeditPresentation.invalidate("")
            if (hadSession) Hkrime.clearComposition()
            multiKeyController?.invalidateForEngine()
        }
    }

    /** 取消多鍵組合並同步清空候選條、左側音節欄與編碼預覽（用於切入符號/編輯/剪貼板等覆蓋面板）。 */
    private fun cancelMultiKeyCompositionAndClearUi() {
        if (!composition.active) return
        cancelMultiKeyComposition()
        onMultiKeySnapshot(PanelSnapshot.EMPTY)
        service.updateComposing()
    }

    private fun onPickPanelCandidate(item: CandidatePanelAdapter.Item) {
        if (item.contextKey.startsWith(com.hazukieq.hkrime.ime.handwriting.HandwritingPanelController.HW_CONTEXT_PREFIX)) {
            handwritingPanelController?.handleCandidatePressed(item.index)
            candidatePanelController?.hide()
            candidateView?.setPanelOpen(false)
            handwritingPanelController?.setCanvasVisible(true)
            return
        }
        if (activeInputPipeline().isDirect) { pickDirectPanelCandidate(item); return }
        if (item.contextKey != currentSnapshot.contextKey) { refreshMultiKey(); return }
        val fallback = currentSnapshot.fallback
        if (fallback != null && item.index < 0 && item.segment == -1 && item.text == fallback.letters) {
            chooseMultiKey(CandidateSelection.fallback(item.text, currentSnapshot.remaining),
                item.contextKey, CompositionSession.Origin.FALLBACK)
            return
        }
        chooseMultiKey(
            CandidateItem(
                item.text,
                item.comment,
                item.index,
                item.segment,
                item.restCode,
                item.inputSpan,
                item.engineSpan,
                openccModified = item.openccModified,
            ),
            item.contextKey,
            CompositionSession.Origin.PANEL,
        )
    }

    /** 更新「按段選字」的關聯度錨點（前一個上屏的字）；變化時讓快照緩存失效。 */
    private fun setSegmentAnchor(anchor: Char?) {
        val controller = multiKeyController ?: return
        if (controller.segmentAnchor == anchor) return
        controller.segmentAnchor = anchor
    }

    /**
     * 非 12 鍵面板點候選：走 hkrime-core 的全量下標（與 12 鍵同一套語義）。
     * index < 0 是「本地原文」兜底項：直接提交當前組合，不學習。
     */
    private fun pickDirectPanelCandidate(item: CandidatePanelAdapter.Item) {
        directExpandJob?.cancel()
        if (item.index < 0) {
            withEngineLock { runCatching { Hkrime.commitComposition() } }
            runCatching { activeEditorInstance.commitEngineText() }
                .onFailure { Timber.e(it, "direct panel: commitEngineText failed") }
            return
        }
        val ok = withEngineLock {
            runCatching {
                val selected = Hkrime.select_candidate(item.index)
                if (selected) Hkrime.getContexts()
                selected
            }.getOrDefault(false)
        }
        if (!ok) {
            Timber.w("direct panel: select_candidate(%d) failed", item.index)
            return
        }
        runCatching { activeEditorInstance.commitEngineText() }
            .onFailure { Timber.e(it, "direct panel: commitEngineText failed") }
    }

    /** 除錯：只印出分段信息，不再移動 caret / 改引擎狀態。 */
    fun debugCaretScan() {
        val input = Hkrime.getInput() ?: return
        Timber.i(
            "caretScan input=[%s] caret=%s segs=%s",
            input,
            Hkrime.getCaretPos(),
            Hkrime.getCompositionSegmentsList().joinToString(","),
        )
    }

    /** 除錯：列印當前快照與真實 UI 視圖狀態（懸浮 preedit 與候選條）。 */
    fun debugCaretProbe() {
        val snapshot = multiKeyController?.snapshot
        val (preeditShowing, preeditUiText) = service.debugTouchPreeditUiState()
        val barTexts = candidateView?.debugVisibleTexts(8).orEmpty()
        Timber.i(
            "caretProbe snapshot input=[%s] consumedEnd=%s remaining=[%s] initial=[%s] groups=%s",
            snapshot?.input,
            snapshot?.consumedEnd,
            snapshot?.remaining,
            snapshot?.initial?.toString().orEmpty(),
            snapshot?.groups?.joinToString("|") { "${it.reading}:${it.size}" },
        )
        val (panelShown, railLabels, gridTexts) = candidatePanelController?.debugPanelUiState()
            ?: Triple(false, emptyList(), emptyList())
        Timber.i(
            "caretProbe ui preeditShowing=%s preedit=[%s] bar=[%s] schema=[%s]",
            preeditShowing,
            preeditUiText,
            barTexts.joinToString("|"),
            Hkrime.getSchemaId(),
        )
        Timber.i(
            "caretProbe panel shown=%s rail=[%s] grid=[%s]",
            panelShown,
            railLabels.joinToString("|"),
            gridTexts.joinToString("|"),
        )
    }

    /** 候選刷新後呼叫：12 鍵重建快照；其它方案只刷新展開面板。 */
    fun onCandidatesRefreshed() {
        val refreshT0 = System.nanoTime()
        try {
            doOnCandidatesRefreshed()
        } finally {
            val ms = (System.nanoTime() - refreshT0) / 1e6
            if (ms > 40.0) Timber.w("perf: onCandidatesRefreshed %.1fms", ms)
        }
    }

    private fun doOnCandidatesRefreshed() {
        if (!Hkrime.isComposing() && !composition.active) setSegmentAnchor(null)
        if (isMultiKeyMode()) {
            // 按鍵後立即重建快照（不 debounce）；面板關閉時固定枚舉 64 條，
            // 面板打開才全量枚舉（按鍵卡頓的另一半原因：每鍵 600 條枚舉）。
            if (suppressSnapshotRefresh) {
                // 這次刷新是「快照落地後重畫 preedit」帶來的，當前快照已是最新，不必重建。
                suppressSnapshotRefresh = false
                return
            }
            refreshMultiKey()
            return
        }
        if (!Hkrime.isComposing()) {
            directBarItems = emptyList()
            candidateBarBinder?.clear()
            syncKeyboardSyllableSidebar(PanelSnapshot.EMPTY)
            if (isCandidatePanelShown() || panelWanted) hideCandidatePanel()
            return
        }
        val barSnap = buildDirectSnapshot(PanelTuning.BAR_CANDIDATES)
        if (barSnap.barItems.isNotEmpty() || barSnap.fallback != null) {
            directBarItems = barSnap.barItems
            candidateBarBinder?.bind(barSnap)
        } else {
            directBarItems = emptyList()
            candidateBarBinder?.clear()
        }
        syncKeyboardSyllableSidebar(PanelSnapshot.EMPTY)
        if (!isCandidatePanelShown() && !panelWanted) return
        // 宿主光標閃爍/重複 onUpdateSelection 等空刷新：若引擎編碼狀態未變且面板已展開，直接跳過，
        // 避免每隔 1 秒重複重繪面板與左列閃爍。
        if (isCandidatePanelShown() && lastDirectContextKey.isNotEmpty()) {
            val currentKey = withEngineLock {
                runCatching { EngineLocalState.read().contextKey }.getOrDefault("")
            }
            if (currentKey == lastDirectContextKey) return
        }
        refreshDirectPanel(showIfHidden = !isCandidatePanelShown(), preserveReading = false, reason = "composing")
    }

    // ---------- 展開面板：非 12 鍵方案（全字母 26 鍵等） ----------

    /**
     * 非客語 12 鍵方案（如 26 鍵 rime_ice、朙月拼音、五筆、筆畫、其它方言/語言）的展開面板快照：
     * - 絕不混入客語 12 鍵詞庫或客語音節分組；
     * - 始終保留左列：優先按引擎 comment 分組，無 comment 時按候選覆蓋的 preedit 音節/編碼跨度分組。
     */
    private fun buildDirectSnapshot(
        maxCandidates: Int = PanelTuning.MAX_CANDIDATES,
    ): com.hazukieq.hkrime.core.panel.PanelSnapshot = withEngineLock {
        runCatching {
            Hkrime.setProperty(com.hazukieq.hkrime.core.multikey.InitialDisambiguation.PROPERTY, "")
            val local = EngineLocalState.read()
            if (local.isEmpty) return@runCatching com.hazukieq.hkrime.core.panel.PanelSnapshot.EMPTY
            val schemaId = Hkrime.getSchemaId()
            val pipeline = com.hazukieq.hkrime.core.panel.InputPipeline.fromLoadedDirectSchema(schemaId)
            val tableRailMode = com.hazukieq.hkrime.core.panel.TableRailMode.fromLoadedSchema(schemaId)
            DirectPanelSnapshotBuilder.build(
                local = local,
                maxCandidates = maxCandidates,
                pipeline = pipeline,
                tableRailMode = tableRailMode,
            )
        }.getOrDefault(com.hazukieq.hkrime.core.panel.PanelSnapshot.EMPTY)
    }

    /**
     * Cancels all coroutines and cleans up.
     */
    /** 響應系統低內存回調，安全釋放可重建的快照緩存與面板空閒視圖池。 */
    fun trimMemory(aggressive: Boolean) {
        multiKeyController?.clearSnapshotCache()
        if (aggressive) {
            candidatePanelController?.trimMemory()
        }
    }

    override fun onDestroy() {
        cancelMultiKeyComposition()
        clipChangeListener?.let { listener ->
            runCatching {
                val cm = service.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.removePrimaryClipChangedListener(listener)
            }
        }
        clipChangeListener = null
        intentReceiver?.unregisterReceiver(service)
        intentReceiver = null

        candidateView?.setCandidateListener(null)
        candidateView = null

        candidateRoot = null

        mainKeyboardView?.setOnKeyboardActionListener(null)
        mainKeyboardView = null

        quickSheetPanelController?.destroy()
        quickSheetPanelController = null
        handwritingPanelController?.destroy()
        handwritingPanelController = null

        cancel()
        instance = null
    }

    override fun onStartInputView(instance: EditorInstance, restarting: Boolean) {
        super.onStartInputView(instance, restarting)
        lastKeyAtNs = 0L
        // 新輸入框/新會話：面板狀態一律復位，否則會留下「鍵盤被 GONE、面板空的」灰塊
        if (!restarting) {
            cancelMultiKeyComposition()
            handwritingPanelController?.clearCanvasAndCandidates()
        }
        hideCandidatePanel()
        multiKeyController?.reset()
        candidatePanelRoot?.visibility = android.view.View.GONE
        isComposable = false
        performEnterAsLineBreak = false
        var tempAsciiMode = if (shouldResetAsciiMode) false else null
        var keyboardType =
            when (instance.editorInfo!!.imeOptions and EditorInfo.IME_FLAG_FORCE_ASCII) {
                EditorInfo.IME_FLAG_FORCE_ASCII -> {
                    tempAsciiMode = true
                    ".ascii"
                }
                else -> {
                    val inputAttrsRaw = instance.editorInfo!!.inputType
                    when (inputAttrsRaw and InputType.TYPE_MASK_CLASS) {
                        InputType.TYPE_CLASS_NUMBER,
                        InputType.TYPE_CLASS_PHONE,
                        InputType.TYPE_CLASS_DATETIME -> {
                            tempAsciiMode = true
                            "number"
                        }
                        InputType.TYPE_CLASS_TEXT -> {
                            when (inputAttrsRaw and InputType.TYPE_MASK_VARIATION) {
                                InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE -> {
                                    null.also { performEnterAsLineBreak = true }
                                }
                                InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
                                InputType.TYPE_TEXT_VARIATION_PASSWORD,
                                InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
                                InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
                                InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD -> {
                                    Timber.i(
                                        "EditorInfo: " +
                                            " inputAttrsRaw" + inputAttrsRaw +
                                            "; InputType" + (inputAttrsRaw and InputType.TYPE_MASK_VARIATION)
                                    )

                                    tempAsciiMode = true
                                    ".ascii"
                                }
                                else -> null.also { isComposable = true }
                            }
                        }
                        else -> {
                            if (inputAttrsRaw <= 0) return
                            null.also { isComposable = inputAttrsRaw > 0 }
                        }
                    }
                }
            }

        clipboardStore?.syncFromSystem(service)
        keyboardSwitcher.let {
            it.resize(service.maxWidth)
            // Select a keyboard based on the input type of the editing field.
            it.startKeyboard(keyboardType)
        }

        // style/reset_ascii_mode指定了弹出键盘时是否重置ASCII状态。
        // 键盘的reset_ascii_mode指定了重置时是否重置到keyboard的ascii_mode描述的状态；
        // 但输入框已明确要求强制 ASCII（数字/验证码/电话/密码）时，不得被重置回中文态。
        if (tempAsciiMode != true && shouldResetAsciiMode && keyboardSwitcher.currentKeyboard.isResetAsciiMode) {
            tempAsciiMode = keyboardSwitcher.currentKeyboard.asciiMode
        }
        val targetAscii = tempAsciiMode
        if (Hkrime.isInitialized()) {
            targetAscii?.let { Hkrime.setOption("ascii_mode", it) }
            isComposable = isComposable && !Hkrime.isEmpty()
        } else if (targetAscii != null) {
            // 僅延後同步 ascii_mode，不在首幀繪製前搶先啟動 Hkrime.get()
            service.setPendingAsciiModeAfterWarmup(targetAscii)
        }
    }

    fun onOptionChanged(option: String, value: Boolean) {
        if (service.isHardwareKeyboardModeActive) return
        when (option) {
            "ascii_mode" -> {
                if (value && composition.active) cancelMultiKeyComposition()
            }
            "_hide_candidate" -> {
                candidateRoot?.visibility = if (!value) View.VISIBLE else View.GONE
                service.setCandidatesViewShown(isComposable && !value)
            }
            "_hide_key_hint" -> if (mainKeyboardView != null) mainKeyboardView!!.setShowHint(!value)
            "_hide_key_symbol" -> if (mainKeyboardView != null) mainKeyboardView!!.setShowSymbol(!value)
            else -> if (option.startsWith("_keyboard_") &&
                option.length > 10 && value
            ) {
                val keyboard = option.substring(10)
                keyboardSwitcher.switchToKeyboard(keyboard)
                service.bindKeyboardToInputView()
            } else if (option.startsWith("_key_") && option.length > 5 && value) {
                shouldUpdateEngineOption = false // 防止在 handleNotification 中 setOption
                val key = option.substring(5)
                onEvent(Event(key))
                shouldUpdateEngineOption = true
            }
        }
        // 僅在真正影響鍵面標籤/狀態的選項變化時才重繪整張鍵盤，避免 soft_cursor/_horizontal/global_* 觸發全鍵盤重繪。
        val affectsKeyVisual = option == "ascii_mode" ||
            option == "full_shape" ||
            option == "ascii_punct" ||
            option == "_hide_key_hint" ||
            option == "_hide_key_symbol" ||
            option.startsWith("_keyboard_") ||
            option.startsWith("_key_")
        if (affectsKeyVisual) {
            mainKeyboardView?.invalidateAllKeys()
        }

        // 方案開關改變 filter 輸出，使快照緩存失效並刷新。
        multiKeyController?.invalidateForOptions()
        PreeditPresentation.invalidate(composition.selectedText, composition.phonetics)
        if (isMultiKeyMode()) {
            if (Hkrime.isComposing()) refreshMultiKey()
        } else if (isCandidatePanelShown() || panelWanted) {
            lastDirectContextKey = ""
            refreshDirectPanel(showIfHidden = !isCandidatePanelShown(), preserveReading = true, reason = "option")
        }
    }

    override fun onPress(keyEventCode: Int) {
        service.inputFeedbackManager?.let {
            it.keyPressVibrate()
            it.keyPressSound(keyEventCode)
        }
    }

    override fun onRelease(keyEventCode: Int) {
        Timber.d(
            "\t<HkrimeInput>\tonRelease() needSendUpEngineKey=" + needSendUpEngineKey + ", keyEventcode=" + keyEventCode +
                ", Event.getEngineEvent=" + Event.getEngineEvent(keyEventCode, Hkrime.META_RELEASE_ON)
        )
        if (needSendUpEngineKey) {
            // 按鍵釋放也會處理引擎與上下文，必須和後台枚舉共用引擎鎖。
            withEngineLock {
                multiKeyController?.flushPendingRestoreLocked()
                if (shouldUpdateEngineOption) {
                    Hkrime.setOption("soft_cursors", true)
                    Hkrime.setOption("_horizontal", service.imeConfig.getBoolean("horizontal"))
                    shouldUpdateEngineOption = false
                }
                // todo 释放按键可能不对
                val handled = Hkrime.onKey(Event.getEngineEvent(keyEventCode, Hkrime.META_RELEASE_ON))
                if (handled || !isMultiKeyMode()) {
                    activeEditorInstance.commitEngineText()
                }
            }
        }
        Timber.d("\t<HkrimeInput>\tonRelease() finish")
    }

    // KeyboardEvent 处理软键盘事件
    /** 最近一次按鍵的時間戳（ns）：用來量「按鍵 → 候選條落地」的延遲。 */
    private var lastKeyAtNs = 0L


    /** 最近一次發佈的快照：候選條、面板、preedit 預覽、空格上屏全部只讀這一份。 */
    private var currentSnapshot: PanelSnapshot = PanelSnapshot.EMPTY

    /**
     * 抑制「下一次候選刷新」：快照落地後重畫 preedit 會走 `updateComposing()`，
     * 而它內部會調 [onCandidatesRefreshed] 再刷一次快照——那時快照已經是最新的，純屬重複。
     */
    private var suppressSnapshotRefresh = false

    override fun onEvent(event: Event?) {
        lastKeyAtNs = System.nanoTime()
        withEngineLock { onEventLocked(event) }
    }

    private fun onEventLocked(event: Event?) {
        event ?: return
        if (event.hasAtoms()) {
            onTokenKeyLocked(event.atoms)
            return
        }
        if (!event.commit.isNullOrEmpty()) {
            // 手寫模式下點右側標點鍵時，先將待選首字上屏，再落標點
            handwritingPanelController?.takeIf { it.isShown }?.commitPendingTop1IfAny()
            // Directly commit the text and don't dispatch to Hkrime
            activeEditorInstance.commitText(event.commit, false)
            return
        }
        if (!event.text.isNullOrEmpty()) {
            onText(event.text)
            return
        }
        when (event.code) {
            KeyEvent.KEYCODE_SWITCH_CHARSET -> { // Switch status
                if (event.toggle == "ascii_mode" && !Hkrime.isAsciiMode() && composition.active) {
                    cancelMultiKeyComposition()
                }
                Hkrime.toggleOption(event.toggle)
                activeEditorInstance.commitEngineText()
            }
            KeyEvent.KEYCODE_EISU -> { // Switch keyboard
                if (ClipboardPanelController.isClipboardSelect(event.select)) {
                    toggleClipboardPanel()
                    return
                }
                if (EditPanelController.isEditSelect(event.select)) {
                    cancelMultiKeyCompositionAndClearUi()
                    hideCandidatePanel()
                    handwritingPanelController?.takeIf { it.isShown }?.hide()
                    ensureEditPanelController()?.show()
                    return
                }
                val symbolTab = SymbolPanelController.mapSelectToInitialTab(event.select)
                if (symbolTab != null) {
                    cancelMultiKeyCompositionAndClearUi()
                    hideCandidatePanel()
                    handwritingPanelController?.takeIf { it.isShown }?.hide()
                    ensureSymbolPanelController()?.show(symbolTab)
                    return
                }
                val targetSelect = if (event.isKeyboardToggle) {
                    event.resolveToggleTarget(
                        keyboardSwitcher.getCurrentKeyboardName(),
                        keyboardSwitcher.keyboardNames.firstOrNull().orEmpty(),
                    )
                } else {
                    event.select
                }
                symbolPanelController?.hide()
                editPanelController?.hide()
                clipboardPanelController?.hide()
                quickSheetPanelController?.hide()
                keyboardSwitcher.switchToKeyboard(targetSelect)
                if (!isMultiKeyMode() && composition.active) {
                    cancelMultiKeyComposition()
                }
                /** Set ascii mode according to keyboard's settings, can not place into [Hkrime.handleNotification] */
                Hkrime.setOption("ascii_mode", keyboardSwitcher.asciiMode)
                service.bindKeyboardToInputView()
                service.updateComposing()
            }
            KeyEvent.KEYCODE_LANGUAGE_SWITCH -> { // Switch IME
                when {
                    event.select!!.contentEquals(".next") -> {
                        service.switchToNextIme()
                    }
                    event.select.isNotEmpty() -> {
                        service.switchToPrevIme()
                    }
                    else -> {
                        imeManager.showInputMethodPicker()
                    }
                }
            }
            KeyEvent.KEYCODE_FUNCTION -> { // Command Express
                // Command placeholder format:
                // %s或者%1$s爲當前字符
                // %2$s爲當前輸入的編碼
                // %3$s爲光標前字符
                // %4$s爲光標前所有字符
                val arg = String.format(
                    event.option,
                    activeEditorInstance.lastCommittedText,
                    Hkrime.getInput(),
                    activeEditorInstance.getTextBeforeCursor(1),
                    activeEditorInstance.getTextBeforeCursor(1024)
                )
                if (event.command == "paste_by_char") {
                    service.pasteByChar()
                } else if (event.command == "candidate_panel") {
                    // 12 鍵 /、：在組字中切換候選面板，主題對應 Panel_toggle 事件。
                    toggleCandidatePanel()
                } else if (event.command == "symbol_panel") {
                    cancelMultiKeyCompositionAndClearUi()
                    hideCandidatePanel()
                    ensureSymbolPanelController()?.show(event.option)
                } else {
                    val textFromCommand = ShortcutUtils
                        .call(service, event.command, arg)
                    if (textFromCommand != null) {
                        activeEditorInstance.commitText(textFromCommand)
                        service.updateComposing()
                    }
                }
            }
            KeyEvent.KEYCODE_SETTINGS -> { // Settings
                when (event.option) {
                    "theme" -> toggleQuickSheetPanel(com.hazukieq.hkrime.ime.panel.QuickSheetPanelController.Mode.THEME)
                    "color" -> toggleQuickSheetPanel(com.hazukieq.hkrime.ime.panel.QuickSheetPanelController.Mode.THEME)
                    "schema" -> toggleQuickSheetPanel(com.hazukieq.hkrime.ime.panel.QuickSheetPanelController.Mode.SCHEMA)
                    else -> service.launchSettings()
                }
            }
            KeyEvent.KEYCODE_PROG_RED -> toggleQuickSheetPanel(com.hazukieq.hkrime.ime.panel.QuickSheetPanelController.Mode.THEME) // Color schemes
            // 長按 meta/Menu 顯示原生內嵌方案切換面板（與剪切板視覺一致）。
            KeyEvent.KEYCODE_MENU -> toggleQuickSheetPanel(com.hazukieq.hkrime.ime.panel.QuickSheetPanelController.Mode.SCHEMA)
            else -> onKey(event.code, event.mask or keyboardSwitcher.currentKeyboard.modifer)
        }
    }

    private fun onTokenKeyLocked(atoms: Array<String>) {
        if (atoms.isEmpty()) return
        if (Hkrime.isAsciiMode()) {
            activeEditorInstance.commitText(atoms[0], false)
            return
        }
        if (isMultiKeyMode()) {
            onEditorSessionChanged()
            multiKeyController?.flushPendingRestoreLocked()
            if (Hkrime.getInput().isNullOrEmpty() && composition.remaining.isNotEmpty()) {
                restoreMultiKeyCode(composition.remaining)
            }
            // 若當前處於符號候選菜單（如按 `/` 彈出 `、 / ／ ÷`），先將主符號上屏再開啟新碼串，
            // 避免後續被 consumeMultiKeyEngineCommit 的 unsolicited commit 護欄吞掉。
            val preInput = Hkrime.getInput().orEmpty()
            if (!composition.active && preInput.isNotEmpty() && !CompositionInput.isCodeString(preInput)) {
                if (Hkrime.selectCandidate(0) && Hkrime.getCommit()) {
                    activeEditorInstance.commitText(Hkrime.getCommitText(), false)
                }
            }
            val currentLen = maxOf(
                Hkrime.getInput().orEmpty().length,
                composition.remaining.length,
            )
            if (currentLen >= com.hazukieq.hkrime.core.multikey.CompositionInput.MAX_CODE_LENGTH) {
                service.notifyCodeLimitReached()
                return
            }
            val t0 = System.nanoTime()
            Hkrime.pushTokenKey(atoms)
            val t1 = System.nanoTime()
            val bindings = Hkrime.getTokenBindings()
            MultiKeyTokenBindings.update(bindings)
            val actual = Hkrime.getInput().orEmpty()
            rawEngineCommitAllowed = false
            composition.input(actual)
            multiKeyController?.phonetics = composition.phonetics
            PreeditPresentation.invalidate(composition.selectedText, composition.phonetics)
            multiKeyController?.invalidateForEngine()
            val t2 = System.nanoTime()
            activeEditorInstance.commitEngineText()
            val t3 = System.nanoTime()
            if ((t3 - t0) > 30_000_000L) {
                Timber.i(
                    "%s:slow-token push=%.1fms prep=%.1fms commit=%.1fms total=%.1fms",
                    activePipelineLogTag(),
                    (t1 - t0) / 1e6, (t2 - t1) / 1e6, (t3 - t2) / 1e6, (t3 - t0) / 1e6,
                )
            }
            return
        }
        if (com.hazukieq.hkrime.core.multikey.CompositionInput.isCodeLimitReached(
                Hkrime.getInput(),
            )
        ) {
            service.notifyCodeLimitReached()
            return
        }
        Hkrime.pushTokenKey(atoms)
        activeEditorInstance.commitEngineText()
    }

    override fun onKey(keyEventCode: Int, metaState: Int) {
        printModifierKeyState(metaState, "keyEventCode=" + keyEventCode)
        val hw = handwritingPanelController
        if (hw != null && hw.isShown) {
            when (keyEventCode) {
                KeyEvent.KEYCODE_DEL -> if (hw.handleBackspace()) return
                KeyEvent.KEYCODE_SPACE -> if (hw.commitPendingTop1IfAny()) return
                KeyEvent.KEYCODE_ENTER -> if (hw.commitPendingTop1IfAny()) return
            }
        }
        if (service.handleKey(keyEventCode, metaState)) return
        if (metaState == 0) {
            unshiftedDirectCommitChar(keyEventCode)?.let { ch ->
                needSendUpEngineKey = false
                activeEditorInstance.commitText(ch.toString(), false)
                return
            }
        }
        if (Keycode.hasSymbolLabel(keyEventCode)) {
            needSendUpEngineKey = false
            activeEditorInstance.commitText(Keycode.getSymbolLabell(Keycode.valueOf(keyEventCode)))
            return
        }
        needSendUpEngineKey = false
        activeEditorInstance.sendDownUpKeyEvent(keyEventCode, metaState)
    }

    override fun onText(text: CharSequence?) {
        withEngineLock { onTextLocked(text) }
    }

    private fun onTextLocked(text: CharSequence?) {
        text ?: return
        handwritingPanelController?.takeIf { it.isShown }?.commitPendingTop1IfAny()
        if (isMultiKeyMode()) multiKeyController?.flushPendingRestoreLocked()
        if (!text.startsWithAsciiChar() && Hkrime.isComposing() && !(isMultiKeyMode() && !Hkrime.isAsciiMode())) {
            Hkrime.commitComposition()
            activeEditorInstance.commitEngineText()
        }
        var textToParse = text
        while (textToParse!!.isNotEmpty()) {
            var target: String
            val escapeTagMatcher = DELIMITER_PROPERTY_KEY.toPattern().matcher(textToParse)
            val propertyGroupMatcher = DELIMITER_PROPERTY_GROUP.toPattern().matcher(textToParse)
            when {
                escapeTagMatcher.matches() -> {
                    target = escapeTagMatcher.group(1) ?: ""
                    if (target.isNotEmpty() && target.all { it == '\'' } && (Hkrime.isComposing() || composition.active)) {
                        val input = Hkrime.getInput().orEmpty()
                        val caret = runCatching { Hkrime.getCaretPos() }.getOrDefault(input.length)
                        if (CompositionInput.shouldIgnoreDelimiter(input, caret, allowWhenEmpty = false)) {
                            textToParse = textToParse.substring(target.length)
                            continue
                        }
                        if (!isMultiKeyMode() && !Hkrime.isAsciiMode() &&
                            activeInputPipeline() == com.hazukieq.hkrime.core.panel.InputPipeline.TABLE
                        ) {
                            val sid = Hkrime.getSchemaId()
                            val alpha = Hkrime.getSchemaValueCached(sid, "table/alphabet")?.toString().orEmpty()
                            val tableDelim = Hkrime.getSchemaValueCached(sid, "table/delimiter")?.toString().orEmpty()
                            val sentenceRaw = Hkrime.getSchemaValueCached(sid, "lexicon/sentence")
                            val tableSentence = sentenceRaw == true ||
                                sentenceRaw?.toString().equals("true", ignoreCase = true)
                            val cands = Hkrime.getCandidates()
                            if ((!alpha.contains('\'') && !tableDelim.contains('\'') && !tableSentence) ||
                                cands == null || cands.isEmpty()
                            ) {
                                textToParse = textToParse.substring(target.length)
                                continue
                            }
                        }
                        if (CompositionInput.isCodeLimitReached(input)) {
                            service.notifyCodeLimitReached()
                            textToParse = textToParse.substring(target.length)
                            continue
                        }
                        val consumedLen = target.length
                        target = "'"
                        if (isMultiKeyMode() && !Hkrime.isAsciiMode()) {
                            onEditorSessionChanged()
                            val intent = CompositionInput.beforeKey(input, caret, '\''.code, composition.canUndo)
                            rawEngineCommitAllowed = false
                            composition.input(intent.code)
                            multiKeyController?.phonetics = composition.phonetics
                            PreeditPresentation.invalidate(composition.selectedText, composition.phonetics)
                            multiKeyController?.invalidateForEngine()
                        }
                        Hkrime.onText(target)
                        if (!activeEditorInstance.commitEngineText() && !Hkrime.isComposing()) {
                            activeEditorInstance.commitText(target)
                        }
                        service.updateComposing()
                        textToParse = textToParse.substring(consumedLen)
                        continue
                    }
                    Hkrime.onText(target)
                    if (!activeEditorInstance.commitEngineText() && !Hkrime.isComposing()) {
                        activeEditorInstance.commitText(target)
                    }
                    service.updateComposing()
                }
                propertyGroupMatcher.matches() -> {
                    target = propertyGroupMatcher.group(1) ?: ""
                    onEvent(Event(target))
                }
                else -> {
                    target = textToParse.substring(0, 1)
                    onEvent(Event(target))
                }
            }
            textToParse = textToParse.substring(target.length)
        }
        needSendUpEngineKey = false
    }

    /**
     * Commits the pressed candidate and suggest the following words.
     */
    override fun onCandidatePressed(index: Int) {
        withEngineLock { onCandidatePressedLocked(index) }
    }

    private fun onCandidatePressedLocked(index: Int) {
        onPress(0)
        if (handwritingPanelController?.handleCandidatePressed(index) == true) {
            return
        }
        if (isMultiKeyMode() && (Hkrime.isComposing() || composition.active ||
                currentSnapshot.hasCandidates || currentSnapshot.fallback != null)) {
            onTwelveKeyCandidatePressed(index)
            return
        }
        if (isMultiKeyMode()) {
            // 未組字：候選條上的條目是方案開關
            if (index >= 0) {
                Hkrime.toggleOption(index)
                service.updateComposing()
            }
            return
        }
        if (!Hkrime.isComposing()) {
            if (index >= 0) {
                Hkrime.toggleOption(index)
                service.updateComposing()
            }
        } else if (true) {
            val barItem = directBarItems.getOrNull(index)
            if (barItem != null) {
                if (barItem.index < 0) {
                    Hkrime.commitComposition()
                    activeEditorInstance.commitEngineText()
                } else {
                    if (Hkrime.select_candidate(barItem.index)) {
                        Hkrime.getContexts()
                        activeEditorInstance.commitEngineText()
                    }
                }
            } else if (Hkrime.selectCandidate(index)) {
                activeEditorInstance.commitEngineText()
            } else if (index == 0 && Hkrime.isComposing() && Hkrime.getCandidates().isNullOrEmpty()) {
                // 組字中無引擎候選（如五筆空碼 pphj）：點候選條上的編碼兜底項直接上屏原碼。
                Hkrime.commitComposition()
                activeEditorInstance.commitEngineText()
            }
        } else if (index == 9) {
            service.handleKey(KeyEvent.KEYCODE_0, 0)
        } else {
            service.handleKey(KeyEvent.KEYCODE_1 + index, 0)
        }
    }

    /** 12 鍵候選條：index 是條目下標；fallback 是條目列表末尾的本地原文項。 */
    private fun onTwelveKeyCandidatePressed(index: Int) {
        val snapshot = currentSnapshot
        val item = snapshot.barItems.getOrNull(index)
        if (item != null) {
            chooseMultiKey(item, snapshot.contextKey, CompositionSession.Origin.BAR)
        } else if (index == snapshot.barItems.size && snapshot.fallback != null) {
            chooseMultiKey(
                CandidateSelection.fallback(snapshot.fallback.letters, snapshot.remaining),
                snapshot.contextKey, CompositionSession.Origin.FALLBACK,
            )
        } else {
            Timber.w(
                "bar_tap_drop reason=bar_item_oob index=%d barSize=%d hasFallback=%s ctx=%s",
                index, snapshot.barItems.size, snapshot.fallback != null, snapshot.contextKey.replace('\u0000', '|'),
            )
        }
    }

    override fun onCandidateSymbolPressed(arrow: String) {
        withEngineLock { onCandidateSymbolPressedLocked(arrow) }
    }

    private fun onCandidateSymbolPressedLocked(arrow: String) {
        when (arrow) {
            Candidate.PAGE_UP_BUTTON -> onKey(KeyEvent.KEYCODE_PAGE_UP, 0)
            Candidate.PAGE_DOWN_BUTTON -> onKey(KeyEvent.KEYCODE_PAGE_DOWN, 0)
            Candidate.PAGE_EX_BUTTON -> toggleCandidatePanel()
            // 候選為空時，右側按鈕的行為是收起鍵盤
            Candidate.HIDE_KEYBOARD_BUTTON -> HkrimeService.getService().requestHideSelf(0)
            // Gboard 式左側菜單：原生內嵌開關面板（與剪切板視覺一致）
            Candidate.MENU_BUTTON ->
                toggleQuickSheetPanel(com.hazukieq.hkrime.ime.panel.QuickSheetPanelController.Mode.SWITCH)
            // 原生剪切板面板
            Candidate.CLIPBOARD_BUTTON -> toggleClipboardPanel()
            // 剪切板右側：原生文字編輯面板
            Candidate.EDIT_BUTTON -> toggleEditPanel()
            // 剪切板右側：原生輸入方案切換面板
            Candidate.SCHEMA_BUTTON ->
                toggleQuickSheetPanel(com.hazukieq.hkrime.ime.panel.QuickSheetPanelController.Mode.SCHEMA)
            // 方案右側：原生快速切換鍵盤布局面板
            Candidate.LAYOUT_BUTTON ->
                toggleQuickSheetPanel(com.hazukieq.hkrime.ime.panel.QuickSheetPanelController.Mode.LAYOUT)
            // 展開箭頭左側：原生內嵌配色/主題面板
            Candidate.THEME_BUTTON ->
                toggleQuickSheetPanel(com.hazukieq.hkrime.ime.panel.QuickSheetPanelController.Mode.THEME)
        }
    }

    private fun toggleQuickSheetPanel(mode: com.hazukieq.hkrime.ime.panel.QuickSheetPanelController.Mode) {
        val controller = ensureQuickSheetPanelController() ?: return
        if (controller.isShown && controller.currentMode == mode) {
            controller.hide()
            return
        }
        cancelMultiKeyCompositionAndClearUi()
        hideCandidatePanel()
        handwritingPanelController?.takeIf { it.isShown }?.hide()
        controller.show(mode)
    }

    private fun toggleClipboardPanel() {
        val controller = ensureClipboardPanelController() ?: return
        if (controller.isShown) {
            controller.hide()
            return
        }
        cancelMultiKeyCompositionAndClearUi()
        hideCandidatePanel()
        handwritingPanelController?.takeIf { it.isShown }?.hide()
        controller.show()
    }

    private fun toggleEditPanel() {
        val controller = ensureEditPanelController() ?: return
        if (controller.isShown) {
            controller.hide()
            return
        }
        cancelMultiKeyCompositionAndClearUi()
        hideCandidatePanel()
        handwritingPanelController?.takeIf { it.isShown }?.hide()
        controller.show()
    }

    override fun onCandidateLongClicked(index: Int) {
        // 12 鍵候選使用全局下標，當前禁用長按刪詞，避免以頁內位置誤刪。
        if (isMultiKeyMode()) return
        Hkrime.deleteCandidate(index)
        service.updateComposing()
    }
}
