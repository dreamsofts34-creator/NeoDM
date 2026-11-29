package com.dreamsofts.neodm.downloads.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.FtsDao
import com.dreamsofts.neodm.data.HistoryFilter
import kotlinx.coroutines.launch
import com.dreamsofts.neodm.downloads.R
import androidx.compose.ui.platform.LocalContext

/**
 * History screen (Phase 3.10, FR-3.10-01/03, contracts §10.1/10.2, T071).
 *
 * FTS search over `downloads_fts`, filters by name (the search box),
 * type, site, date, size, and status, tags from `download_tags`,
 * paged results (50 per page, "Load more" — never a full-table load).
 * Every result is the `downloads` row joined back from the index
 * (contracts §10.1): the index is never presented as a second truth.
 */
@Composable
fun HistoryScreen(
    ftsDao: FtsDao,
    onOpenDownload: (DownloadEntity) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(HistoryFilter()) }
    var results by remember { mutableStateOf<List<DownloadEntity>>(emptyList()) }
    var page by remember { mutableStateOf(0) }
    var hasMore by remember { mutableStateOf(false) }
    var tags by remember { mutableStateOf<List<String>>(emptyList()) }

    fun load(nextPage: Int) {
        scope.launch {
            val pageResults = ftsDao.searchFiltered(filter.copy(query = query).toQuery(nextPage))
            results = if (nextPage == 0) pageResults else results + pageResults
            page = nextPage
            hasMore = pageResults.size == HistoryFilter.PAGE_SIZE
        }
    }

    LaunchedEffect(query, filter) {
        tags = ftsDao.allTags()
        load(0)
    }

    Column(
        modifier = modifier.fillMaxSize().padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            label = { Text(stringResource(R.string.history_search_hint)) },
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = context.getString(R.string.history_search_hint) },
            singleLine = true,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (tag in tags) {
                FilterChip(
                    selected = filter.tag == tag,
                    onClick = {
                        filter = if (filter.tag == tag) filter.copy(tag = null) else filter.copy(tag = tag)
                    },
                    label = { Text(tag) },
                )
            }
        }
        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(results, key = { it.id }) { row ->
                HistoryRow(row = row, onClick = { onOpenDownload(row) })
            }
            if (hasMore) {
                item {
                    Button(onClick = { load(page + 1) }, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.common_load_more))
                    }
                }
            }
        }
    }
}

@Composable
private fun HistoryRow(row: DownloadEntity, onClick: () -> Unit) {
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(text = row.fileName, style = MaterialTheme.typography.bodyLarge)
        Text(
            text = row.status.name,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
