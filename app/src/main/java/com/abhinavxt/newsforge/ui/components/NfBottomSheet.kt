package com.abhinavxt.newsforge.ui.components

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color

/**
 * A sheet that opens in full and stays below the status bar.
 *
 * Left to itself the sheet pads its content by however much of it is under the status bar, so
 * its height changes as it is dragged. When the content almost fills the screen that moves where
 * it rests, and it jumps up and down under the finger.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NfBottomSheet(
    onDismiss: () -> Unit,
    containerColor: Color = BottomSheetDefaults.ContainerColor,
    scrimColor: Color = BottomSheetDefaults.ScrimColor,
    content: @Composable ColumnScope.() -> Unit,
) = ModalBottomSheet(
    onDismissRequest = onDismiss,
    modifier = Modifier.statusBarsPadding(),
    sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    containerColor = containerColor,
    scrimColor = scrimColor,
    content = content,
)
