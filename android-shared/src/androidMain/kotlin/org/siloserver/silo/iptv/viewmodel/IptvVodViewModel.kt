package org.siloserver.silo.iptv.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.siloserver.silo.iptv.IptvVodCategory
import org.siloserver.silo.iptv.IptvVodEpisode
import org.siloserver.silo.iptv.IptvVodKind
import org.siloserver.silo.iptv.IptvVodMovie
import org.siloserver.silo.iptv.IptvVodMovieDetails
import org.siloserver.silo.iptv.IptvVodResumeProgress
import org.siloserver.silo.iptv.IptvVodSeries
import org.siloserver.silo.iptv.IptvVodSeriesDetails
import org.siloserver.silo.iptv.repository.IptvRepository
import org.siloserver.silo.iptv.repository.ResolvedStreamRequest

data class IptvVodUiState(
    val vodEnabled: Boolean = false,
    val activeKind: IptvVodKind = IptvVodKind.MOVIE,
    val categories: List<IptvVodCategory> = emptyList(),
    val selectedCategoryId: String? = null, // null = All
    val searchQuery: String = "",
    val movies: List<IptvVodMovie> = emptyList(),
    val series: List<IptvVodSeries> = emptyList(),
    val progressByKey: Map<String, IptvVodResumeProgress> = emptyMap(),
    val isSyncing: Boolean = false,
    val syncMessage: String? = null,
    val syncError: String? = null,
    val isQuerying: Boolean = false,
    val selectedMovieDetails: IptvVodMovieDetails? = null,
    val loadingMovieDetails: Boolean = false,
    val selectedSeriesDetails: IptvVodSeriesDetails? = null,
    val loadingSeriesDetails: Boolean = false,
    val detailError: String? = null,
)

/**
 * Dedicated ViewModel for opt-in IPTV VOD (Movies & Series).
 *
 * Stays completely idle (0 DB queries, 0 network requests) while
 * `IptvSettings.vodEnabled` is false.
 */
class IptvVodViewModel(
    val repository: IptvRepository,
) : ViewModel() {
    private val activeKind = MutableStateFlow(IptvVodKind.MOVIE)
    private val selectedCategoryId = MutableStateFlow<String?>(null)
    private val searchQuery = MutableStateFlow("")

    private val _movies = MutableStateFlow<List<IptvVodMovie>>(emptyList())
    private val _series = MutableStateFlow<List<IptvVodSeries>>(emptyList())
    private val _isQuerying = MutableStateFlow(false)

    private val _selectedMovieDetails = MutableStateFlow<IptvVodMovieDetails?>(null)
    private val _loadingMovieDetails = MutableStateFlow(false)
    private val _selectedSeriesDetails = MutableStateFlow<IptvVodSeriesDetails?>(null)
    private val _loadingSeriesDetails = MutableStateFlow(false)
    private val _detailError = MutableStateFlow<String?>(null)

    private var queryJob: Job? = null
    private var syncedOnceForSession = false

    private val scopedAccountIds: StateFlow<List<String>> = repository.accounts
        .combine(repository.settingsStore.settings) { accounts, _ -> accounts.map { it.id } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val baseState = combine(
        repository.settingsStore.settings,
        scopedAccountIds,
        repository.vodCategories,
        activeKind,
        selectedCategoryId,
    ) { settings, accIds, allCats, kind, selCat ->
        val idSet = accIds.toHashSet()
        val filteredCats = allCats.filter { cat ->
            cat.accountId in idSet &&
                cat.kind == kind &&
                (!settings.lockAdultGroups || !cat.isAdult)
        }
        val validSel = selCat?.takeIf { id -> filteredCats.any { it.categoryId == id } }
        BaseSlice(
            vodEnabled = settings.vodEnabled,
            includeAdult = !settings.lockAdultGroups,
            accountIds = accIds,
            kind = kind,
            categories = filteredCats,
            selectedCategoryId = validSel,
        )
    }

    private data class BaseSlice(
        val vodEnabled: Boolean,
        val includeAdult: Boolean,
        val accountIds: List<String>,
        val kind: IptvVodKind,
        val categories: List<IptvVodCategory>,
        val selectedCategoryId: String?,
    )

    private data class DetailSlice(
        val movieDetails: IptvVodMovieDetails?,
        val loadingMovie: Boolean,
        val seriesDetails: IptvVodSeriesDetails?,
        val loadingSeries: Boolean,
        val error: String?,
    )

    private val detailSlice = combine(
        _selectedMovieDetails,
        _loadingMovieDetails,
        _selectedSeriesDetails,
        _loadingSeriesDetails,
        _detailError,
    ) { m, lm, s, ls, err -> DetailSlice(m, lm, s, ls, err) }

    private data class ListSlice(
        val movies: List<IptvVodMovie>,
        val series: List<IptvVodSeries>,
        val progress: Map<String, IptvVodResumeProgress>,
        val syncing: Boolean,
        val syncMsg: String?,
        val syncErr: String?,
        val querying: Boolean,
    )

    private val listSlice = combine(
        _movies,
        _series,
        repository.vodProgress,
        repository.vodSyncing,
        repository.vodSyncMessage,
    ) { m, s, p, syncing, msg ->
        ListSlice(m, s, p, syncing, msg, null, false)
    }.combine(combine(repository.vodSyncError, _isQuerying) { err, q -> err to q }) { slice, (err, q) ->
        slice.copy(syncErr = err, querying = q)
    }

    val uiState: StateFlow<IptvVodUiState> = combine(
        baseState,
        searchQuery,
        listSlice,
        detailSlice,
    ) { base, query, lists, details ->
        IptvVodUiState(
            vodEnabled = base.vodEnabled,
            activeKind = base.kind,
            categories = base.categories,
            selectedCategoryId = base.selectedCategoryId,
            searchQuery = query,
            movies = lists.movies,
            series = lists.series,
            progressByKey = lists.progress,
            isSyncing = lists.syncing,
            syncMessage = lists.syncMsg,
            syncError = lists.syncErr,
            isQuerying = lists.querying,
            selectedMovieDetails = details.movieDetails,
            loadingMovieDetails = details.loadingMovie,
            selectedSeriesDetails = details.seriesDetails,
            loadingSeriesDetails = details.loadingSeries,
            detailError = details.error,
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, IptvVodUiState())

    init {
        viewModelScope.launch {
            combine(baseState, searchQuery) { base, query -> base to query }
                .collect { (base, query) ->
                    if (!base.vodEnabled) {
                        syncedOnceForSession = false
                        _movies.value = emptyList()
                        _series.value = emptyList()
                        return@collect
                    }
                    if (!syncedOnceForSession && base.accountIds.isNotEmpty()) {
                        syncedOnceForSession = true
                        launch {
                            repository.syncVodIfDue(force = false)
                            runCatalogQuery(base, searchQuery.value)
                        }
                    }
                    scheduleCatalogQuery(base, query)
                }
        }
    }

    private fun scheduleCatalogQuery(base: BaseSlice, query: String) {
        queryJob?.cancel()
        queryJob = viewModelScope.launch {
            if (query.isNotBlank()) delay(180L)
            runCatalogQuery(base, query)
        }
    }

    private suspend fun runCatalogQuery(base: BaseSlice, query: String) {
        if (!base.vodEnabled || base.accountIds.isEmpty()) {
            _movies.value = emptyList()
            _series.value = emptyList()
            return
        }
        _isQuerying.value = true
        try {
            when (base.kind) {
                IptvVodKind.MOVIE -> {
                    _movies.value = repository.queryVodMovies(
                        accountIds = base.accountIds,
                        categoryId = base.selectedCategoryId,
                        query = query,
                        includeAdult = base.includeAdult,
                    )
                }
                IptvVodKind.SERIES -> {
                    _series.value = repository.queryVodSeries(
                        accountIds = base.accountIds,
                        categoryId = base.selectedCategoryId,
                        query = query,
                        includeAdult = base.includeAdult,
                    )
                }
            }
        } finally {
            _isQuerying.value = false
        }
    }

    fun setKind(kind: IptvVodKind) {
        if (activeKind.value != kind) {
            activeKind.value = kind
            selectedCategoryId.value = null
            searchQuery.value = ""
            dismissDetails()
        }
    }

    fun selectCategory(categoryId: String?) {
        selectedCategoryId.value = categoryId
    }

    fun updateSearchQuery(query: String) {
        searchQuery.value = query
    }

    fun refreshVodCatalogNow() {
        viewModelScope.launch {
            repository.syncVodIfDue(force = true)
            val st = uiState.value
            val accIds = scopedAccountIds.value
            val settings = repository.settingsStore.current()
            runCatalogQuery(
                BaseSlice(
                    vodEnabled = settings.vodEnabled,
                    includeAdult = !settings.lockAdultGroups,
                    accountIds = accIds,
                    kind = st.activeKind,
                    categories = st.categories,
                    selectedCategoryId = st.selectedCategoryId,
                ),
                st.searchQuery,
            )
        }
    }

    fun openMovieDetails(movie: IptvVodMovie) {
        _selectedSeriesDetails.value = null
        _detailError.value = null
        _selectedMovieDetails.value = IptvVodMovieDetails(movie = movie)
        _loadingMovieDetails.value = true
        viewModelScope.launch {
            try {
                _selectedMovieDetails.value = repository.fetchVodMovieDetails(movie)
            } finally {
                _loadingMovieDetails.value = false
            }
        }
    }

    fun openSeriesDetails(series: IptvVodSeries) {
        _selectedMovieDetails.value = null
        _detailError.value = null
        _selectedSeriesDetails.value = IptvVodSeriesDetails(series = series)
        _loadingSeriesDetails.value = true
        viewModelScope.launch {
            val res = repository.fetchVodSeriesDetails(series)
            res.onSuccess { _selectedSeriesDetails.value = it }
                .onFailure { _detailError.value = it.message ?: "Failed to load episodes" }
            _loadingSeriesDetails.value = false
        }
    }

    fun dismissDetails() {
        _selectedMovieDetails.value = null
        _selectedSeriesDetails.value = null
        _loadingMovieDetails.value = false
        _loadingSeriesDetails.value = false
        _detailError.value = null
    }

    suspend fun resolveMovieStream(details: IptvVodMovieDetails): ResolvedStreamRequest? =
        repository.resolveVodMovieStream(details.movie, details.containerExtension)

    suspend fun resolveEpisodeStream(series: IptvVodSeries, episode: IptvVodEpisode): ResolvedStreamRequest? =
        repository.resolveVodEpisodeStream(series, episode)

    suspend fun getResumePositionMs(accountId: String, contentKey: String): Long =
        repository.getVodProgress(accountId, contentKey)?.positionMs ?: 0L
}
