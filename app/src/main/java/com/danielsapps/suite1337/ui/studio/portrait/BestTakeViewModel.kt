package com.danielsapps.suite1337.ui.studio.portrait

import android.graphics.Bitmap
import android.net.Uri
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.local.OnnxSessionLeaseManager
import com.danielsapps.suite1337.core.studio.portrait.BestTakeComposer
import com.danielsapps.suite1337.core.studio.portrait.BestTakeSession
import com.danielsapps.suite1337.core.studio.portrait.DetectedFace5
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class BestTakeCandidateThumb(
    val frameIndex: Int,
    val thumbnail: Bitmap,
    val isBest: Boolean,
    val qualityScore: Float
)

data class BestTakePersonUi(
    val personId: Int,
    val baseFace: DetectedFace5,
    val selectedFrameIndex: Int,
    val candidates: List<BestTakeCandidateThumb>
)

data class BestTakeUiState(
    val frameUris: List<Uri> = emptyList(),
    val baseFrameIndex: Int = 0,
    val selectedPersonId: Int? = null,
    val people: List<BestTakePersonUi> = emptyList(),
    val previewBitmap: Bitmap? = null,
    val frameWidth: Int = 0,
    val frameHeight: Int = 0,
    val usedYuNetOnnx: Boolean = false,
    val isAnalyzing: Boolean = false,
    val isCompositing: Boolean = false,
    val isExporting: Boolean = false,
    val swapCount: Int = 0,
    val exportedUri: Uri? = null,
    @param:StringRes @get:StringRes val errorRes: Int? = null,
    val errorMessage: String? = null
)

class BestTakeViewModel(
    private val composer: BestTakeComposer,
    private val leaseManager: OnnxSessionLeaseManager,
    private val onMediaSaved: () -> Unit = {}
) : ViewModel() {

    private val screenLease = leaseManager.acquireScreenLease("best_take_studio")

    private val _uiState = MutableStateFlow(BestTakeUiState())
    val uiState: StateFlow<BestTakeUiState> = _uiState.asStateFlow()

    private var session: BestTakeSession? = null
    private var selectedDonorByPerson: MutableMap<Int, Int> = LinkedHashMap()

    fun loadFrames(uris: List<Uri>, baseIndex: Int = 0) {
        val clean = uris.distinct().take(8)
        if (clean.size < 2) {
            _uiState.update { it.copy(frameUris = clean, errorRes = R.string.best_take_err_min_frames, errorMessage = null) }
            return
        }
        _uiState.update {
            it.copy(frameUris = clean, baseFrameIndex = baseIndex.coerceIn(0, clean.lastIndex), isAnalyzing = true, errorRes = null, errorMessage = null, exportedUri = null)
        }
        selectedDonorByPerson.clear()
        viewModelScope.launch {
            runCatching { composer.analyzeFrames(clean, baseIndex.coerceIn(0, clean.lastIndex)) }
                .onSuccess { analyzed ->
                    session = analyzed
                    val base = analyzed.frames[analyzed.baseFrameIndex]
                    val uiPeople = buildPeopleUi(analyzed, selectedDonorByPerson)
                    _uiState.update {
                        it.copy(
                            baseFrameIndex = analyzed.baseFrameIndex,
                            selectedPersonId = uiPeople.firstOrNull()?.personId,
                            people = uiPeople,
                            previewBitmap = base.bitmap,
                            frameWidth = base.width,
                            frameHeight = base.height,
                            usedYuNetOnnx = analyzed.usedYuNetOnnx,
                            isAnalyzing = false,
                            swapCount = 0
                        )
                    }
                }
                .onFailure { err ->
                    _uiState.update { it.copy(isAnalyzing = false, errorMessage = err.message) }
                }
        }
    }

    fun switchBaseFrame(newBaseIndex: Int) {
        val uris = _uiState.value.frameUris
        if (newBaseIndex !in uris.indices || newBaseIndex == _uiState.value.baseFrameIndex) return
        loadFrames(uris, newBaseIndex)
    }

    fun selectPerson(personId: Int) = _uiState.update { it.copy(selectedPersonId = personId) }

    fun selectCandidateExpression(personId: Int, frameIndex: Int) {
        val s = session ?: return
        if (frameIndex == s.baseFrameIndex) {
            selectedDonorByPerson.remove(personId)
        } else {
            selectedDonorByPerson[personId] = frameIndex
        }
        val activeSwaps = selectedDonorByPerson.count { it.value != s.baseFrameIndex }
        _uiState.update { st ->
            st.copy(
                people = st.people.map { p ->
                    if (p.personId == personId) p.copy(selectedFrameIndex = frameIndex) else p
                },
                swapCount = activeSwaps,
                isCompositing = true,
                exportedUri = null
            )
        }
        viewModelScope.launch {
            val composed = withContext(Dispatchers.Default) {
                composer.composeSwap(s, selectedDonorByPerson.toMap())
            }
            _uiState.update { it.copy(previewBitmap = composed, isCompositing = false) }
        }
    }

    fun exportBestTake() {
        val s = session ?: return
        val bmp = _uiState.value.previewBitmap ?: return
        if (_uiState.value.isExporting) return
        _uiState.update { it.copy(isExporting = true, errorRes = null, errorMessage = null, exportedUri = null) }
        viewModelScope.launch {
            runCatching {
                composer.exportComposite(bmp, s.frames[s.baseFrameIndex].displayName)
            }.onSuccess { uri ->
                onMediaSaved()
                _uiState.update { it.copy(isExporting = false, exportedUri = uri) }
            }.onFailure { err ->
                _uiState.update { it.copy(isExporting = false, errorMessage = err.message) }
            }
        }
    }

    private fun buildPeopleUi(
        analyzed: BestTakeSession,
        selectedMap: Map<Int, Int>
    ): List<BestTakePersonUi> = analyzed.clusters.map { cluster ->
        val thumbs = cluster.candidates.map { ref ->
            val frame = analyzed.frames[ref.frameIndex]
            BestTakeCandidateThumb(
                frameIndex = ref.frameIndex,
                thumbnail = composer.cropCandidateThumbnail(frame, ref.face, sizePx = 112),
                isBest = ref.frameIndex == cluster.bestFrameIndex,
                qualityScore = ref.qualityScore
            )
        }
        BestTakePersonUi(
            personId = cluster.personId,
            baseFace = cluster.baseFace,
            selectedFrameIndex = selectedMap[cluster.personId] ?: analyzed.baseFrameIndex,
            candidates = thumbs
        )
    }

    override fun onCleared() {
        screenLease.close()
        super.onCleared()
    }

    companion object {
        fun factory(
            composer: BestTakeComposer,
            leaseManager: OnnxSessionLeaseManager,
            onMediaSaved: () -> Unit = {}
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                BestTakeViewModel(composer, leaseManager, onMediaSaved) as T
        }
    }
}
