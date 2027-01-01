package com.danielsapps.suite1337.ui.viewer

import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.local.ClipSemanticSearchMath
import com.danielsapps.suite1337.core.ai.local.ClipSimilarityMatch
import com.danielsapps.suite1337.core.ai.local.LocalAiImageEngine
import com.danielsapps.suite1337.data.local.MediaClipEmbeddingDao
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VisuallySimilarPhotosSheet(
    anchorUri: Uri,
    localAiImageEngine: LocalAiImageEngine?,
    embeddingDao: MediaClipEmbeddingDao?,
    allowHiddenPrefix: Boolean,
    onOpenUri: (Uri) -> Unit,
    onOpenModelManager: (() -> Unit)?,
    onDismiss: () -> Unit
) {
    var isLoading by remember(anchorUri) { mutableStateOf(true) }
    var matches by remember(anchorUri) { mutableStateOf<List<ClipSimilarityMatch>>(emptyList()) }
    var errorMsg by remember(anchorUri) { mutableStateOf<String?>(null) }

    LaunchedEffect(anchorUri) {
        isLoading = true
        errorMsg = null
        if (localAiImageEngine == null || embeddingDao == null) {
            errorMsg = "CLIP engine unavailable"
            isLoading = false
            return@LaunchedEffect
        }
        val anchorKey = anchorUri.toString()
        val result = withContext(Dispatchers.IO) {
            val stored = embeddingDao.getByUri(anchorKey)
            val queryVec = if (stored != null && stored.embeddingFp16.isNotEmpty()) {
                ClipSemanticSearchMath.decodeFp16(stored.embeddingFp16, stored.embeddingDim)
            } else {
                localAiImageEngine.computeAndPersistClipVisionEmbedding(anchorUri).getOrNull()
            }
            if (queryVec == null || queryVec.isEmpty()) {
                null
            } else {
                val all = embeddingDao.getAll()
                    .filter { allowHiddenPrefix || !it.uri.contains("/.") }
                    .map { it.uri to it.embeddingFp16 }
                ClipSemanticSearchMath.rankByCosineSimilarity(
                    queryVector = queryVec,
                    candidates = all,
                    dim = queryVec.size,
                    minSimilarity = 0.55f,
                    topK = 36,
                    excludeUri = anchorKey
                )
            }
        }
        if (result == null) {
            errorMsg = "clip_missing"
        } else {
            matches = result
        }
        isLoading = false
    }

    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = stringResource(R.string.viewer_action_find_similar),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )

            when {
                isLoading -> {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Text(stringResource(R.string.ai_similar_searching), style = MaterialTheme.typography.bodySmall)
                }
                errorMsg == "clip_missing" -> {
                    Text(stringResource(R.string.ai_similar_model_missing), style = MaterialTheme.typography.bodyMedium)
                    if (onOpenModelManager != null) {
                        OutlinedButton(onClick = onOpenModelManager, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(stringResource(R.string.ai_action_download_model))
                        }
                    }
                }
                matches.isEmpty() -> {
                    Text(stringResource(R.string.ai_similar_empty), style = MaterialTheme.typography.bodyMedium)
                }
                else -> {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(3),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth().height(360.dp)
                    ) {
                        items(matches, key = { it.uri }) { match ->
                            Box(
                                modifier = Modifier
                                    .aspectRatio(1f)
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable {
                                        onOpenUri(Uri.parse(match.uri))
                                        onDismiss()
                                    }
                            ) {
                                AsyncImage(
                                    model = Uri.parse(match.uri),
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                                Surface(
                                    color = Color.Black.copy(alpha = 0.72f),
                                    shape = RoundedCornerShape(6.dp),
                                    modifier = Modifier.align(Alignment.BottomEnd).padding(4.dp)
                                ) {
                                    Text(
                                        text = "${match.percentMatch}%",
                                        color = Color.White,
                                        style = MaterialTheme.typography.labelSmall,
                                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
