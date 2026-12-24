/*
 * Copyright (C) 2026 The AviumUI Project
 * Copyright (C) 2026 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.systemui.qs.panels.ui.compose

import androidx.annotation.VisibleForTesting
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.TooltipDefaults.rememberTooltipPositionProvider
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.android.systemui.res.R
import kotlinx.coroutines.delay

@VisibleForTesting const val SHOW_DELAY = 500L

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Tooltip(
    text: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable (Modifier) -> Unit,
) {

    val tertiaryColor = MaterialTheme.colorScheme.tertiaryFixed
    val onTertiaryColor = MaterialTheme.colorScheme.onTertiaryFixed
    val tooltipMaxWidth = TooltipDefaults.richTooltipMaxWidth
    val tooltipState = rememberTooltipState(isPersistent = true)
    val interactionSource = remember { MutableInteractionSource() }
    val isHovered by interactionSource.collectIsHoveredAsState()
    val density = LocalDensity.current
    val caretWidthPx = with(density) { 14.dp.toPx() }
    val caretHeightPx = with(density) { 7.dp.toPx() }
    val caretEdgeInsetPx = with(density) { 8.dp.toPx() }
    val caretPathState = remember { mutableStateOf<Path?>(null) }
    val lastCaretGeom = remember { floatArrayOf(Float.NaN, Float.NaN, Float.NaN) }

    val tooltipActive = enabled && text.isNotBlank()

    LaunchedEffect(isHovered, tooltipActive) {
        if (tooltipActive && isHovered) {
            delay(SHOW_DELAY)
            tooltipState.show()
        } else {
            tooltipState.dismiss()
        }
    }

    TooltipBox(
        positionProvider =
            rememberTooltipPositionProvider(
                positioning = TooltipAnchorPosition.Above,
                spacingBetweenTooltipAndAnchor = 2.dp,
            ),
        tooltip = {
            // Reserve 8dp vertical room inside the Popup window so the custom caret (7dp) and
            // shadow never clip against the Popup window bounds above or below the anchor.
            Box(modifier = Modifier.padding(vertical = 8.dp)) {
                PlainTooltip(
                    // Material3 1.5.0-alpha25 caretX() misaligns carets near the left/right screen
                    // edges because abovePositioning clamps to screen edges while caretX still uses
                    // anchorLeft/anchorRight. Compute exact screen-space delta against the anchor.
                    caretShape = null,
                    shape =
                        RoundedCornerShape(
                            dimensionResource(R.dimen.common_tile_default_active_icon_corner_radius)
                        ),
                    containerColor = tertiaryColor,
                    contentColor = onTertiaryColor,
                    shadowElevation = 2.dp,
                    maxWidth = tooltipMaxWidth,
                    modifier =
                        Modifier.onGloballyPositioned { tooltipCoords ->
                                val anchorCoords = obtainAnchorBounds()
                                if (
                                    anchorCoords != null &&
                                        anchorCoords.isAttached &&
                                        tooltipCoords.isAttached
                                ) {
                                    val anchorPos = anchorCoords.positionOnScreen()
                                    val tooltipPos = tooltipCoords.positionOnScreen()
                                    val tooltipW = tooltipCoords.size.width.toFloat()
                                    val tooltipH = tooltipCoords.size.height.toFloat()
                                    val anchorMidX = anchorPos.x + anchorCoords.size.width / 2f
                                    val minX =
                                        (caretWidthPx / 2f + caretEdgeInsetPx)
                                            .coerceAtMost(tooltipW / 2f)
                                    val maxX =
                                        (tooltipW - caretWidthPx / 2f - caretEdgeInsetPx)
                                            .coerceAtLeast(tooltipW / 2f)
                                    val caretX = (anchorMidX - tooltipPos.x).coerceIn(minX, maxX)
                                    val isBelow = tooltipPos.y > anchorPos.y
                                    val prevPath = caretPathState.value
                                    val needsRebuild =
                                        prevPath == null ||
                                            kotlin.math.abs(caretX - lastCaretGeom[0]) > 0.5f ||
                                            kotlin.math.abs(tooltipH - lastCaretGeom[1]) > 0.5f ||
                                            (if (isBelow) 1f else 0f) != lastCaretGeom[2]
                                    if (needsRebuild) {
                                        lastCaretGeom[0] = caretX
                                        lastCaretGeom[1] = tooltipH
                                        lastCaretGeom[2] = if (isBelow) 1f else 0f
                                        val path =
                                            Path().apply {
                                                if (isBelow) {
                                                    moveTo(caretX - caretWidthPx / 2f, 0f)
                                                    lineTo(caretX + caretWidthPx / 2f, 0f)
                                                    lineTo(caretX, -caretHeightPx)
                                                    close()
                                                } else {
                                                    moveTo(caretX - caretWidthPx / 2f, tooltipH)
                                                    lineTo(caretX + caretWidthPx / 2f, tooltipH)
                                                    lineTo(caretX, tooltipH + caretHeightPx)
                                                    close()
                                                }
                                            }
                                        caretPathState.value = path
                                    }
                                }
                            }
                            .drawWithContent {
                                drawContent()
                                caretPathState.value?.let { path ->
                                    drawPath(path = path, color = tertiaryColor)
                                }
                            },
                ) {
                    Text(
                        text = text,
                        style = MaterialTheme.typography.labelLarge,
                        textAlign = TextAlign.Center,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 12.dp),
                    )
                }
            }
        },
        state = tooltipState,
        focusable = false,
        enableUserInput = false,
        modifier = modifier,
        content = { content(Modifier.hoverable(interactionSource)) },
    )
}
