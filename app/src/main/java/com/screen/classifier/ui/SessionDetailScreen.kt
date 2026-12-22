package com.screen.classifier.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.screen.classifier.domain.ContentType
import com.screen.classifier.domain.ContentUnit
import com.screen.classifier.domain.Session

@Composable
fun SessionDetailScreen(
    uiState: SessionDetailUiState,
    onSelectType: (ContentType?) -> Unit,
    onSearchQueryChanged: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        uiState.session?.let { session ->
            item(key = "session_summary") {
                SessionSummaryCard(
                    session = session,
                    totalCount = uiState.allUnits.size,
                    feedPostCount = uiState.feedPostCount,
                    reelCount = uiState.reelCount,
                    commentCount = uiState.commentCount,
                )
            }
        }

        item(key = "search_bar") {
            OutlinedTextField(
                value = uiState.searchQuery,
                onValueChange = onSearchQueryChanged,
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = { Text("Search text or @author") },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.Search,
                        contentDescription = "Search Content Units",
                    )
                },
                trailingIcon = {
                    if (uiState.searchQuery.isNotEmpty()) {
                        IconButton(onClick = { onSearchQueryChanged("") }) {
                            Icon(
                                imageVector = Icons.Default.Clear,
                                contentDescription = "Clear search",
                            )
                        }
                    }
                },
            )
        }

        item(key = "type_filters") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = uiState.selectedType == null,
                    onClick = { onSelectType(null) },
                    label = { Text("All (${uiState.allUnits.size})") },
                )
                FilterChip(
                    selected = uiState.selectedType == ContentType.FEED_POST,
                    onClick = { onSelectType(ContentType.FEED_POST) },
                    label = { Text("${ContentType.FEED_POST.displayLabel} (${uiState.feedPostCount})") },
                )
                FilterChip(
                    selected = uiState.selectedType == ContentType.REEL,
                    onClick = { onSelectType(ContentType.REEL) },
                    label = { Text("${ContentType.REEL.displayLabel} (${uiState.reelCount})") },
                )
                FilterChip(
                    selected = uiState.selectedType == ContentType.COMMENT,
                    onClick = { onSelectType(ContentType.COMMENT) },
                    label = { Text("${ContentType.COMMENT.displayLabel} (${uiState.commentCount})") },
                )
            }
        }

        if (uiState.filteredUnits.isEmpty()) {
            item(key = "empty_units") {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    ),
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = if (uiState.allUnits.isEmpty()) {
                                "No Content Units captured in this Session"
                            } else {
                                "No matching Content Units"
                            },
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = if (uiState.allUnits.isEmpty()) {
                                "Feed Posts, Reels, and Comments encountered while browsing Instagram during this Session appear here."
                            } else {
                                "Try clearing your search query or switching the content type filter."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
        } else {
            items(
                items = uiState.filteredUnits,
                key = { unit -> unit.id },
            ) { unit ->
                ContentUnitCard(unit = unit)
            }
        }
    }
}

@Composable
private fun SessionSummaryCard(
    session: Session,
    totalCount: Int,
    feedPostCount: Int,
    reelCount: Int,
    commentCount: Int,
) {
    val nowMillis = System.currentTimeMillis()
    val startText = SessionFormatters.formatTimestamp(session.startedAtMillis)
    val endText = session.endedAtMillis?.let { SessionFormatters.formatTimestamp(it) } ?: "Ongoing"
    val durationText = SessionFormatters.formatDuration(session.durationMillis(nowMillis))

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        ),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = "Session #${session.id} · $totalCount Content ${if (totalCount == 1) "Unit" else "Units"}",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Start: $startText · End: $endText",
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                text = "Duration: $durationText",
                style = MaterialTheme.typography.bodySmall,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Feed Posts: $feedPostCount · Reels: $reelCount · Comments: $commentCount",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

@Composable
private fun ContentUnitCard(unit: ContentUnit) {
    val capturedText = SessionFormatters.formatTimestamp(unit.capturedAtMillis)

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Surface(
                    color = when (unit.contentType) {
                        ContentType.FEED_POST -> MaterialTheme.colorScheme.primaryContainer
                        ContentType.REEL -> MaterialTheme.colorScheme.tertiaryContainer
                        ContentType.COMMENT -> MaterialTheme.colorScheme.surfaceVariant
                    },
                    contentColor = when (unit.contentType) {
                        ContentType.FEED_POST -> MaterialTheme.colorScheme.onPrimaryContainer
                        ContentType.REEL -> MaterialTheme.colorScheme.onTertiaryContainer
                        ContentType.COMMENT -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    shape = MaterialTheme.shapes.small,
                ) {
                    Text(
                        text = unit.contentType.displayLabel,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }

                if (unit.isSponsored) {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                        shape = MaterialTheme.shapes.small,
                    ) {
                        Text(
                            text = "Sponsored",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        )
                    }
                }

                if (!unit.authorHandle.isNullOrBlank()) {
                    Text(
                        text = "@${unit.authorHandle}",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = unit.text,
                style = MaterialTheme.typography.bodyMedium,
            )

            Spacer(modifier = Modifier.height(6.dp))

            Text(
                text = "Captured: $capturedText",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
