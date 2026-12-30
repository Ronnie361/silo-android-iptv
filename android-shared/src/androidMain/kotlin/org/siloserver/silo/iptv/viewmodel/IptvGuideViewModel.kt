package org.siloserver.silo.iptv.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.siloserver.silo.iptv.IptvAccount
import org.siloserver.silo.iptv.IptvCategory
import org.siloserver.silo.iptv.IptvChannel
import org.siloserver.silo.iptv.IptvChannelPrefs
import org.siloserver.silo.iptv.IptvCustomGroup
import org.siloserver.silo.iptv.IptvGuideTimeline
import org.siloserver.silo.iptv.IptvProgram
import org.siloserver.silo.iptv.IptvReminder
import org.siloserver.silo.iptv.SiloAccountIdentity
import org.siloserver.silo.iptv.repository.IptvRepository
import org.siloserver.silo.iptv.repository.IptvSearchResult
import org.siloserver.silo.iptv.repository.IptvSyncStatus
import org.siloserver.silo.iptv.store.IptvSettings
import org.siloserver.silo.iptv.sync.IptvCloudSyncClient
import org.siloserver.silo.iptv.sync.IptvCloudSyncUiState

enum class IptvGuideMode {
    SIDEBAR,
    GRID,
}

enum class IptvFilterChip(val label: String) {
    ALL("All"),
    FAVORITES("Favourites"),
    CATCH_UP("Catch-up"),
}

data class IptvSidebarCategory(
    val id: String,
    val accountId: String?,
    val name: String,
    val count: Int,
    val isSpecialFavorites: Boolean = false,
    val isSpecialAll: Boolean = false,
    val isCustomGroup: Boolean = false,
    val isLocked: Boolean = false,
)

data class IptvGuideHero(
    val channel: IptvChannel? = null,
    val program: IptvProgram? = null,
    val isFavorite: Boolean = false,
    val hasReminder: Boolean = false,
)

data class IptvGuideUiState(
    val accounts: List<IptvAccount> = emptyList(),
    val activeSiloAccount: SiloAccountIdentity = SiloAccountIdentity(),
    val settings: IptvSettings = IptvSettings(),
    val syncStatus: IptvSyncStatus = IptvSyncStatus(),
    val requestsLast24h: Int = 0,
    val sidebarCategories: List<IptvSidebarCategory> = emptyList(),
    val allCategories: List<IptvCategory> = emptyList(),
    val customGroups: List<IptvCustomGroup> = emptyList(),
    val selectedCategoryId: String = SPECIAL_ALL_ID,
    val visibleChannels: List<IptvChannel> = emptyList(),
    val programsByChannelKey: Map<String, List<IptvProgram>> = emptyMap(),
    val channelPrefs: Map<String, IptvChannelPrefs> = emptyMap(),
    val reminders: List<IptvReminder> = emptyList(),
    val mode: IptvGuideMode = IptvGuideMode.SIDEBAR,
    val filterChip: IptvFilterChip = IptvFilterChip.ALL,
    val dayOffset: Int = 0,
    val windowStartMs: Long = IptvGuideTimeline.floorToHalfHour(System.currentTimeMillis()) - IptvGuideTimeline.HALF_HOUR_MS,
    val windowEndMs: Long = IptvGuideTimeline.floorToHalfHour(System.currentTimeMillis()) + 5L * 3_600_000L,
    val nowMs: Long = System.currentTimeMillis(),
    val hero: IptvGuideHero = IptvGuideHero(),
    val unlockedCategoryIds: Set<String> = emptySet(),
    val searchQuery: String = "",
    val searchResult: IptvSearchResult = IptvSearchResult(emptyList(), emptyList()),
    val bannerMessage: String? = null,
) {
    val hasAccounts: Boolean get() = accounts.isNotEmpty()
    val selectedCategory: IptvSidebarCategory?
        get() = sidebarCategories.firstOrNull { it.id == selectedCategoryId }

    companion object {
        const val SPECIAL_FAVORITES_ID = "__favorites__"
        const val SPECIAL_ALL_ID = "__all__"
    }
}

/**
 * Shared Live TV Guide & Settings ViewModel for both Android TV and Phone apps.
 *
 * Performance architecture:
 * - Heavy lineup indexing (filtering/grouping 10k–20k channels) runs on [Dispatchers.Default]
 *   ONLY when the underlying Room tables or parental unlock state change.
 * - High-frequency UI streams ([heroState], [guideMode], [nowMs], [searchQuery], [searchResult],
 *   [bannerMessage]) are exposed separately so D-pad focus moves, clock ticks, and sidebar slides
 *   NEVER re-filter the channel lineup or recompose the entire EPG grid.
 * - EPG programmes are loaded lazily on [Dispatchers.IO] for the visible viewport window (±25 rows).
 */
class IptvGuideViewModel(
    val repository: IptvRepository,
    val cloudSyncClient: IptvCloudSyncClient? = null,
) : ViewModel() {

    val cloudSyncState: StateFlow<IptvCloudSyncUiState> =
        cloudSyncClient?.state ?: MutableStateFlow(IptvCloudSyncUiState()).asStateFlow()

    private var cloudPushJob: Job? = null

    private val _selectedCategoryId = MutableStateFlow<String?>(null)
    private val _filterChip = MutableStateFlow(IptvFilterChip.ALL)
    private val _dayOffset = MutableStateFlow(0)
    private val _unlockedCategoryIds = MutableStateFlow<Set<String>>(emptySet())

    // Decoupled high-frequency UI flows (do NOT trigger channel lineup re-filtering)
    private val _guideMode = MutableStateFlow(IptvGuideMode.SIDEBAR)
    val guideMode: StateFlow<IptvGuideMode> = _guideMode.asStateFlow()

    private val _nowMs = MutableStateFlow(System.currentTimeMillis())
    val nowMs: StateFlow<Long> = _nowMs.asStateFlow()

    private val _rawHero = MutableStateFlow(IptvGuideHero())
    private val _bannerMessage = MutableStateFlow<String?>(null)
    val bannerMessage: StateFlow<String?> = _bannerMessage.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _searchResult = MutableStateFlow(IptvSearchResult(emptyList(), emptyList()))
    val searchResult: StateFlow<IptvSearchResult> = _searchResult.asStateFlow()

    private val _programs = MutableStateFlow<Map<String, List<IptvProgram>>>(emptyMap())
    val programsByChannelKey: StateFlow<Map<String, List<IptvProgram>>> = _programs.asStateFlow()

    private var heroDebounceJob: Job? = null
    private var categoryPreviewJob: Job? = null
    private var shortEpgDebounceJob: Job? = null
    private var programsLoadJob: Job? = null
    private var searchJob: Job? = null

    private data class IndexedLineup(
        val accounts: List<IptvAccount> = emptyList(),
        val activeSiloAccount: SiloAccountIdentity = SiloAccountIdentity(),
        val categories: List<IptvCategory> = emptyList(),
        val customGroups: List<IptvCustomGroup> = emptyList(),
        val prefs: Map<String, IptvChannelPrefs> = emptyMap(),
        val reminders: List<IptvReminder> = emptyList(),
        val settings: IptvSettings = IptvSettings(),
        val syncStatus: IptvSyncStatus = IptvSyncStatus(),
        val requests24h: Int = 0,
        val sidebarCategories: List<IptvSidebarCategory> = emptyList(),
        val allowedChannels: List<IptvChannel> = emptyList(),
        val favoriteChannels: List<IptvChannel> = emptyList(),
        val channelsByCategoryKey: Map<String, List<IptvChannel>> = emptyMap(),
        val channelsByCustomGroup: Map<String, List<IptvChannel>> = emptyMap(),
        val lockedCatKeys: Set<String> = emptySet(),
        val defaultCategoryId: String = IptvGuideUiState.SPECIAL_ALL_ID,
    )

    private data class RepoRaw(
        val accounts: List<IptvAccount>,
        val activeSiloAccount: SiloAccountIdentity,
        val categories: List<IptvCategory>,
        val channels: List<IptvChannel>,
        val prefs: Map<String, IptvChannelPrefs>,
        val customGroups: List<IptvCustomGroup>,
        val reminders: List<IptvReminder>,
        val settings: IptvSettings,
        val syncStatus: IptvSyncStatus,
        val requests24h: Int,
    )

    private val repoRaw = combine(
        combine(
            repository.accounts,
            repository.activeSiloAccount,
            repository.categories,
            repository.channels,
            repository.channelPrefs,
        ) { accs, siloAcc, cats, chs, prefs -> Tuple5(accs, siloAcc, cats, chs, prefs) },
        combine(
            repository.customGroups,
            repository.reminders,
            repository.settingsStore.settings,
            repository.syncStatus,
            repository.observeRequestsLast24h(),
        ) { custom, rems, settings, sync, reqs -> Tuple5(custom, rems, settings, sync, reqs) },
    ) { first, second ->
        val activeIds = first.a.mapTo(HashSet()) { it.id }
        RepoRaw(
            accounts = first.a,
            activeSiloAccount = first.b,
            categories = first.c.filter { it.accountId in activeIds },
            channels = first.d.filter { it.accountId in activeIds },
            prefs = first.e.filterValues { it.accountId in activeIds },
            customGroups = second.a,
            reminders = second.b.filter { it.accountId in activeIds },
            settings = second.c,
            syncStatus = second.d,
            requests24h = second.e,
        )
    }

    /** Heavy indexing runs OFF the main thread and only when DB / settings / unlocks change. */
    private val indexedLineup: StateFlow<IndexedLineup> = combine(
        repoRaw,
        _unlockedCategoryIds,
    ) { snap, unlocked ->
        val lockedCatKeys = HashSet<String>()
        val hiddenCatKeys = HashSet<String>()
        for (cat in snap.categories) {
            val key = "${cat.accountId}|${cat.categoryId}"
            if (cat.isHidden) hiddenCatKeys.add(key)
            if ((cat.isLocked || (cat.isAdult && snap.settings.lockAdultGroups)) && key !in unlocked) {
                lockedCatKeys.add(key)
            }
        }

        val allowedChannels = ArrayList<IptvChannel>(snap.channels.size)
        val favoriteChannels = ArrayList<IptvChannel>()
        val byCatKey = HashMap<String, ArrayList<IptvChannel>>()
        val byCustomGroup = HashMap<String, ArrayList<IptvChannel>>()

        for (ch in snap.channels) {
            val prefKey = "${ch.accountId}|${ch.channelKey}"
            val pref = snap.prefs[prefKey]
            if (pref?.isHidden == true) continue
            val catKey = "${ch.accountId}|${ch.categoryId}"
            if (catKey in hiddenCatKeys) continue

            // Always track category membership for non-hidden channels so counts stay accurate
            byCatKey.getOrPut(catKey) { ArrayList() }.add(ch)

            val locked = catKey in lockedCatKeys || (ch.isAdult && snap.settings.lockAdultGroups && catKey !in unlocked)
            if (snap.settings.hideLockedChannelsInGuide && locked) continue

            allowedChannels.add(ch)
            if (pref?.isFavorite == true) favoriteChannels.add(ch)
            pref?.customGroupId?.let { cgId ->
                byCustomGroup.getOrPut(cgId) { ArrayList() }.add(ch)
            }
        }

        val sidebarCategories = ArrayList<IptvSidebarCategory>(snap.categories.size + snap.customGroups.size + 2)
        sidebarCategories.add(
            IptvSidebarCategory(
                id = IptvGuideUiState.SPECIAL_FAVORITES_ID,
                accountId = null,
                name = "Favourites",
                count = favoriteChannels.size,
                isSpecialFavorites = true,
            ),
        )
        sidebarCategories.add(
            IptvSidebarCategory(
                id = IptvGuideUiState.SPECIAL_ALL_ID,
                accountId = null,
                name = "All Channels",
                count = allowedChannels.size,
                isSpecialAll = true,
            ),
        )
        for (cg in snap.customGroups) {
            sidebarCategories.add(
                IptvSidebarCategory(
                    id = "custom:${cg.id}",
                    accountId = null,
                    name = cg.name,
                    count = byCustomGroup[cg.id]?.size ?: 0,
                    isCustomGroup = true,
                ),
            )
        }
        var firstNormalCatId: String? = null
        for (cat in snap.categories) {
            if (cat.isHidden) continue
            val key = "${cat.accountId}|${cat.categoryId}"
            val count = byCatKey[key]?.size ?: 0
            if (count == 0) continue
            val isLocked = key in lockedCatKeys
            if (firstNormalCatId == null && !isLocked) firstNormalCatId = key
            sidebarCategories.add(
                IptvSidebarCategory(
                    id = key,
                    accountId = cat.accountId,
                    name = cat.name,
                    count = count,
                    isLocked = isLocked,
                ),
            )
        }

        // Default to Favourites (if non-empty) or first unlocked category instead of dumping 20k All Channels on open.
        val defaultCatId = when {
            favoriteChannels.isNotEmpty() -> IptvGuideUiState.SPECIAL_FAVORITES_ID
            firstNormalCatId != null -> firstNormalCatId
            else -> IptvGuideUiState.SPECIAL_ALL_ID
        }

        IndexedLineup(
            accounts = snap.accounts,
            activeSiloAccount = snap.activeSiloAccount,
            categories = snap.categories,
            customGroups = snap.customGroups,
            prefs = snap.prefs,
            reminders = snap.reminders,
            settings = snap.settings,
            syncStatus = snap.syncStatus,
            requests24h = snap.requests24h,
            sidebarCategories = sidebarCategories,
            allowedChannels = allowedChannels,
            favoriteChannels = favoriteChannels,
            channelsByCategoryKey = byCatKey,
            channelsByCustomGroup = byCustomGroup,
            lockedCatKeys = lockedCatKeys,
            defaultCategoryId = defaultCatId,
        )
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), IndexedLineup())

    /** Structural guide state (only emits when accounts/categories/selection/day/filter change). */
    val uiState: StateFlow<IptvGuideUiState> = combine(
        indexedLineup,
        _selectedCategoryId,
        _filterChip,
        _dayOffset,
        _unlockedCategoryIds,
    ) { lineup, selectedId, filterChip, dayOffset, unlocked ->
        val now = _nowMs.value
        val (winStart, winEnd) = IptvGuideTimeline.windowForDay(now, dayOffset)

        val effectiveCatId = if (selectedId != null && lineup.sidebarCategories.any { it.id == selectedId }) {
            selectedId
        } else {
            lineup.defaultCategoryId
        }

        val baseChannels: List<IptvChannel> = when {
            effectiveCatId == IptvGuideUiState.SPECIAL_FAVORITES_ID -> lineup.favoriteChannels
            effectiveCatId == IptvGuideUiState.SPECIAL_ALL_ID -> lineup.allowedChannels
            effectiveCatId.startsWith("custom:") ->
                lineup.channelsByCustomGroup[effectiveCatId.removePrefix("custom:")].orEmpty()
            effectiveCatId in lineup.lockedCatKeys -> emptyList()
            else -> lineup.channelsByCategoryKey[effectiveCatId].orEmpty()
        }

        val filteredChannels = when (filterChip) {
            IptvFilterChip.ALL -> baseChannels
            IptvFilterChip.FAVORITES -> baseChannels.filter { lineup.prefs["${it.accountId}|${it.channelKey}"]?.isFavorite == true }
            IptvFilterChip.CATCH_UP -> baseChannels.filter { it.hasArchive }
        }

        IptvGuideUiState(
            accounts = lineup.accounts,
            activeSiloAccount = lineup.activeSiloAccount,
            settings = lineup.settings,
            syncStatus = lineup.syncStatus,
            requestsLast24h = lineup.requests24h,
            sidebarCategories = lineup.sidebarCategories,
            allCategories = lineup.categories,
            customGroups = lineup.customGroups,
            selectedCategoryId = effectiveCatId,
            visibleChannels = filteredChannels,
            programsByChannelKey = _programs.value,
            channelPrefs = lineup.prefs,
            reminders = lineup.reminders,
            mode = _guideMode.value,
            filterChip = filterChip,
            dayOffset = dayOffset,
            windowStartMs = winStart,
            windowEndMs = winEnd,
            nowMs = now,
            hero = _rawHero.value,
            unlockedCategoryIds = unlocked,
            searchQuery = _searchQuery.value,
            searchResult = _searchResult.value,
            bannerMessage = _bannerMessage.value,
        )
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), IptvGuideUiState())

    /**
     * Focused Hero state observed ONLY by the Hero banner composable so D-pad
     * focus moves never recompose the sidebar or EPG grid.
     */
    val heroState: StateFlow<IptvGuideHero> = combine(
        _rawHero,
        uiState,
        _programs,
    ) { hero, st, progs ->
        val ch = hero.channel ?: st.visibleChannels.firstOrNull()
        val prog = if (hero.channel != null) {
            hero.program
        } else {
            ch?.let { c ->
                val list = progs["${c.accountId}|${c.channelKey}"]
                val now = _nowMs.value
                list?.firstOrNull { it.isLiveAt(now) } ?: list?.firstOrNull()
            }
        }
        val isFav = ch?.let { st.channelPrefs["${it.accountId}|${it.channelKey}"]?.isFavorite == true } ?: false
        val hasRem = if (ch != null && prog != null) {
            st.reminders.any { it.accountId == ch.accountId && it.channelKey == ch.channelKey && it.startUtcMs == prog.startUtcMs }
        } else {
            false
        }
        IptvGuideHero(channel = ch, program = prog, isFavorite = isFav, hasReminder = hasRem)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), IptvGuideHero())

    private var lastLoadedRangeKey: Triple<String, Int, Long>? = null

    init {
        // 30-second clock tick for the red now-line and live progress bars
        viewModelScope.launch {
            while (isActive) {
                delay(30_000L)
                _nowMs.value = System.currentTimeMillis()
            }
        }
        // Polite launch sync (0 HTTP requests when cache is fresh)
        viewModelScope.launch {
            repository.syncIfDue()
        }
        // Self-hosted cloud sync: auto-pull whenever a signed-in Silo account becomes active
        if (cloudSyncClient != null) {
            viewModelScope.launch {
                repository.activeSiloAccount
                    .distinctUntilChanged()
                    .collect { identity ->
                        if (identity.isSignedIn) {
                            cloudSyncClient.syncOnSignInOrLaunch(manual = false)
                        }
                    }
            }
        }
        // Load initial top-of-list EPG slice when category or day changes
        viewModelScope.launch {
            uiState.collect { st ->
                if (st.visibleChannels.isNotEmpty()) {
                    loadProgramsSlice(st.selectedCategoryId, st.visibleChannels, 0, 45, st.windowStartMs, st.windowEndMs)
                }
            }
        }
    }

    /** Called by TV/Phone LazyColumn scroll observers to load EPG lazily around the viewport. */
    fun onVisibleRangeChanged(firstVisibleIndex: Int, lastVisibleIndex: Int) {
        val st = uiState.value
        if (st.visibleChannels.isEmpty()) return
        val start = (firstVisibleIndex - 10).coerceAtLeast(0)
        val end = (lastVisibleIndex + 25).coerceAtMost(st.visibleChannels.size)
        loadProgramsSlice(st.selectedCategoryId, st.visibleChannels, start, end, st.windowStartMs, st.windowEndMs)
    }

    private fun loadProgramsSlice(
        catId: String,
        channels: List<IptvChannel>,
        startIdx: Int,
        endIdxExclusive: Int,
        windowStartMs: Long,
        windowEndMs: Long,
    ) {
        val safeStart = startIdx.coerceIn(0, channels.size)
        val safeEnd = endIdxExclusive.coerceIn(safeStart, channels.size)
        if (safeStart >= safeEnd) return

        // Quantize to blocks of 20 rows so small scroll steps don't re-query SQLite constantly
        val block = safeStart / 20
        val key = Triple(catId, block, windowStartMs)
        if (key == lastLoadedRangeKey) return
        lastLoadedRangeKey = key

        val slice = channels.subList(safeStart, safeEnd)
        programsLoadJob?.cancel()
        programsLoadJob = viewModelScope.launch {
            val loaded = repository.getProgramsForChannels(slice, windowStartMs, windowEndMs)
            if (loaded.isNotEmpty()) {
                _programs.update { cur ->
                    // Bound in-memory EPG map to ~300 channels
                    if (cur.size > 300) loaded else cur + loaded
                }
            }
        }
    }

    fun selectCategory(categoryId: String) {
        categoryPreviewJob?.cancel()
        if (_selectedCategoryId.value == categoryId) return
        _selectedCategoryId.value = categoryId
        lastLoadedRangeKey = null
        _rawHero.value = IptvGuideHero()
    }

    /**
     * Debounced category selection for TV D-pad sidebar scrolling so rapidly
     * arrowing across hundreds of groups never triggers EPG SQLite queries or
     * full grid recompositions on intermediate categories.
     */
    fun selectCategoryDebounced(categoryId: String, delayMs: Long = 220L) {
        if (_selectedCategoryId.value == categoryId) {
            categoryPreviewJob?.cancel()
            return
        }
        categoryPreviewJob?.cancel()
        categoryPreviewJob = viewModelScope.launch {
            delay(delayMs)
            if (_selectedCategoryId.value != categoryId) {
                _selectedCategoryId.value = categoryId
                lastLoadedRangeKey = null
                _rawHero.value = IptvGuideHero()
            }
        }
    }

    fun setMode(mode: IptvGuideMode) {
        if (_guideMode.value != mode) _guideMode.value = mode
    }

    fun cycleFilterChip() {
        val values = IptvFilterChip.entries
        _filterChip.value = values[(values.indexOf(_filterChip.value) + 1) % values.size]
    }

    fun setFilterChip(chip: IptvFilterChip) {
        _filterChip.value = chip
    }

    fun shiftDay(delta: Int) {
        _dayOffset.value = (_dayOffset.value + delta).coerceIn(-2, 3)
        lastLoadedRangeKey = null
        _programs.value = emptyMap()
    }

    fun jumpToNow() {
        _nowMs.value = System.currentTimeMillis()
        if (_dayOffset.value != 0) {
            _dayOffset.value = 0
            lastLoadedRangeKey = null
            _programs.value = emptyMap()
        }
    }

    fun onHeroFocused(channel: IptvChannel, program: IptvProgram?, immediate: Boolean = false) {
        heroDebounceJob?.cancel()
        if (immediate) {
            _rawHero.value = IptvGuideHero(channel = channel, program = program)
        } else {
            heroDebounceJob = viewModelScope.launch {
                delay(150L)
                _rawHero.value = IptvGuideHero(channel = channel, program = program)
            }
        }

        if (program == null) {
            shortEpgDebounceJob?.cancel()
            shortEpgDebounceJob = viewModelScope.launch {
                delay(650L)
                repository.fetchShortEpgFallbackIfNeeded(channel)
                val st = uiState.value
                val refreshed = repository.getProgramsForChannels(listOf(channel), st.windowStartMs, st.windowEndMs)
                if (refreshed.isNotEmpty()) {
                    _programs.update { it + refreshed }
                }
            }
        }
    }

    fun unlockCategoryWithPin(categoryId: String, pin: String, onResult: (Boolean) -> Unit) {
        viewModelScope.launch {
            val ok = repository.settingsStore.verifyParentalPin(pin)
            if (ok) {
                _unlockedCategoryIds.update { it + categoryId }
                _selectedCategoryId.value = categoryId
            }
            onResult(ok)
        }
    }

    fun updateSearchQuery(query: String) {
        _searchQuery.value = query
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            delay(220L)
            _searchResult.value = repository.searchGuide(query)
        }
    }

    fun toggleFavorite(channel: IptvChannel) {
        viewModelScope.launch {
            repository.toggleFavorite(channel)
            scheduleCloudPush()
        }
    }

    fun toggleReminder(channel: IptvChannel, program: IptvProgram) {
        viewModelScope.launch {
            val added = repository.toggleReminder(channel, program)
            showBanner(if (added) "Reminder set for ${program.title}" else "Reminder removed")
        }
    }

    fun addXtreamAccount(
        name: String,
        serverUrl: String,
        username: String,
        password: String,
        customEpgUrl: String?,
        onDone: (Result<IptvAccount>) -> Unit,
    ) {
        viewModelScope.launch {
            val res = repository.addXtreamAccount(name, serverUrl, username, password, customEpgUrl)
            res.onSuccess {
                showBanner("Added ${it.name}")
                scheduleCloudPush(delayMs = 200L)
            }
            onDone(res)
        }
    }

    fun addM3uAccount(
        name: String,
        playlistUrl: String,
        epgUrl: String?,
        onDone: (Result<IptvAccount>) -> Unit,
    ) {
        viewModelScope.launch {
            val res = repository.addM3uAccount(name, playlistUrl, epgUrl)
            res.onSuccess {
                showBanner("Added ${it.name}")
                scheduleCloudPush(delayMs = 200L)
            }
            onDone(res)
        }
    }

    fun refreshAccountNow(accountId: String) {
        viewModelScope.launch {
            val res = repository.refreshAccountNow(accountId)
            res.onFailure { showBanner(it.message ?: "Refresh failed") }
                .onSuccess { showBanner("Channels & TV Guide updated") }
        }
    }

    fun refreshEpgNow(accountId: String) {
        viewModelScope.launch {
            val res = repository.refreshEpgOnlyNow(accountId)
            res.onFailure { showBanner(it.message ?: "Guide refresh failed") }
                .onSuccess { showBanner("TV Guide updated") }
        }
    }

    fun removeAccount(accountId: String) {
        viewModelScope.launch {
            repository.removeAccount(accountId)
            showBanner("Account removed")
            scheduleCloudPush(delayMs = 200L)
        }
    }

    fun syncCloudNow() {
        val client = cloudSyncClient ?: return
        viewModelScope.launch {
            val res = client.syncOnSignInOrLaunch(manual = true)
            res.onFailure { showBanner(it.message ?: "Cloud sync failed") }
                .onSuccess { count ->
                    val msg = client.state.value.message
                    showBanner(msg ?: if (count > 0) "Synced $count provider(s)" else "Cloud sync complete")
                }
        }
    }

    fun pushCloudNow() {
        val client = cloudSyncClient ?: return
        viewModelScope.launch {
            val res = client.pushLocalChangesIfEnabled(manual = true)
            res.onFailure { showBanner(it.message ?: "Cloud upload failed") }
                .onSuccess { showBanner(client.state.value.message ?: "Uploaded encrypted vault") }
        }
    }

    fun scheduleCloudPush(delayMs: Long = 1_200L) {
        val client = cloudSyncClient ?: return
        cloudPushJob?.cancel()
        cloudPushJob = viewModelScope.launch {
            if (delayMs > 0L) delay(delayMs)
            client.pushLocalChangesIfEnabled(manual = false)
        }
    }

    fun showBanner(message: String) {
        viewModelScope.launch {
            _bannerMessage.value = message
            delay(3_000L)
            if (_bannerMessage.value == message) _bannerMessage.value = null
        }
    }

    private data class Tuple4<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)
    private data class Tuple5<A, B, C, D, E>(val a: A, val b: B, val c: C, val d: D, val e: E)
}
