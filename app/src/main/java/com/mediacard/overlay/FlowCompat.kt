package com.mediacard.overlay

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import kotlinx.coroutines.flow.StateFlow

/** Plain collectAsState: overlay windows should keep updating regardless of lifecycle state. */
@Composable
fun <T> StateFlow<T>.collectAsStateCompat(): State<T> = collectAsState()
