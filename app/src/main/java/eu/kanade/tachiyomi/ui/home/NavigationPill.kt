// AM (NAVIGATION_PILL) -->
package eu.kanade.tachiyomi.ui.home

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.AnimationVector4D
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.TwoWayConverter
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateValue
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBarDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastForEach
import androidx.navigation3.runtime.result.LocalResultEventBus
import kotlinx.coroutines.flow.collectLatest
import mihon.app.di.appGraph
import mihon.core.navigation.GlobalSearchRoute
import mihon.core.navigation.LocalNavigator
import mihon.core.navigation.Navigator
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.Search
import tachiyomi.i18n.MR
import tachiyomi.i18n.animiru.AMMR
import tachiyomi.presentation.core.i18n.pluralStringResource

private fun getOffsetX(numOfTabs: Int): Float = (0.5f * numOfTabs) - 0.5f

@Composable
fun NavigationPill(
    tabs: List<TopLevelRoute>,
    tabNavigator: Navigator,
    labelFade: Int,
    modifier: Modifier = Modifier,
) {
    val configuration = LocalConfiguration.current

    val navigator = LocalNavigator.current
    val dockWidth = (configuration.screenWidthDp - 94).coerceAtLeast(240)
    val pillItemWidth = (dockWidth / tabs.size).dp
    val pillItemHeight = 48.dp

    val currentTabIndex by remember {
        derivedStateOf { tabs.indexOfFirst { it::class == tabNavigator.current::class } }
    }
    val indexedTabs = tabs.mapIndexed { index, tab -> index to tab }
    var oldIndex by remember { mutableIntStateOf(currentTabIndex) }

    val updateTab: (Int) -> Unit = { index ->
        val tab = indexedTabs.getOrNull(index)?.second ?: tabs[0]
        if (tab != tabNavigator.current) {
            tabNavigator.replaceAll(tab)
        }
    }

    val navigationOffsetX = animateDpAsState(
        targetValue = pillItemWidth * (currentTabIndex - getOffsetX(tabs.size)),
        animationSpec = tween(durationMillis = labelFade * 2),
    )

    BackHandler(
        enabled = tabNavigator.current != TopLevelRoute.Library,
        onBack = { updateTab(0) },
    )

    LaunchedEffect(currentTabIndex) {
        oldIndex = currentTabIndex
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            modifier = Modifier
                .weight(1f)
                .selectableGroup(),
            shape = RoundedCornerShape(50),
            color = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.82f),
            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.25f)),
            shadowElevation = 12.dp,
            tonalElevation = 1.4.dp,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 4.dp)
                    .semantics { testTagsAsResourceId = true },
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                tabs.fastForEach { tab ->
                    val isSel = tabNavigator.current::class == tab::class
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(50))
                            .then(
                                if (isSel) {
                                    Modifier.background(
                                        MaterialTheme.colorScheme.primary.copy(alpha = 0.22f),
                                    )
                                } else {
                                    Modifier
                                },
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        NavigationPillItem(tab, tabNavigator, updateTab, pillItemWidth, pillItemHeight)
                    }
                }
            }
        }

        Surface(
            onClick = { navigator.push(GlobalSearchRoute("")) },
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.82f),
            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.25f)),
            shadowElevation = 12.dp,
            modifier = Modifier.size(52.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = MaterialSymbols.Rounded.Search,
                    contentDescription = "Search",
                )
            }
        }
    }
}

@Composable
private fun NavigationPillItem(
    tab: TopLevelRoute,
    tabNavigator: Navigator,
    updateTab: (Int) -> Unit,
    pillItemWidth: Dp,
    pillItemHeight: Dp,
) {
    val resultBus = LocalResultEventBus.current

    val selected = tabNavigator.current::class == tab::class
    val options = tab.options(selected)
    val tabIndex = TABS.indexOf(tab)
    val onClick: () -> Unit = {
        if (!selected) {
            updateTab(tabIndex)
        } else {
            resultBus.sendResult(
                resultKey = tab.reselectEventKey,
                result = Unit,
            )
        }
    }

    // AM (TAB_HOLD) -->
    val onLongClick: () -> Unit = {
        if (selected) {
            resultBus.sendResult(
                resultKey = tab.reselectHoldEventKey,
                result = Unit,
            )
        }
    }
    // <-- AM (TAB_HOLD)

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(width = pillItemWidth, height = pillItemHeight)
                .clip(MaterialTheme.shapes.extraLarge)
                // AM (TAB_HOLD) -->
                .combinedClickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    enabled = true,
                    role = Role.Tab,
                    onLongClick = onLongClick,
                    onClick = onClick,
                )
                .semantics {
                    this.selected = selected
                }
                .testTag("tab_${options.title}"),
            // <-- AM (TAB_HOLD)
            contentAlignment = Alignment.Center,
        ) {
            NavigationIconItem(tab, options)
        }

        Text(
            text = options.title,
            style = MaterialTheme.typography.labelSmall.copy(
                fontSize = androidx.compose.ui.unit.TextUnit(10f, androidx.compose.ui.unit.TextUnitType.Sp),
                lineHeight = androidx.compose.ui.unit.TextUnit(12f, androidx.compose.ui.unit.TextUnitType.Sp),
            ),
            maxLines = 1,
            softWrap = false,
            overflow = androidx.compose.ui.text.style.TextOverflow.Clip,
            modifier = Modifier.padding(bottom = 2.dp, top = 2.dp),
        )
    }
}

@Composable
private fun NavigationIconItem(tab: TopLevelRoute, options: TabOptions) {
    val context = LocalContext.current
    BadgedBox(
        badge = {
            when (tab) {
                is TopLevelRoute.Updates -> {
                    val count by produceState(initialValue = 0) {
                        val pref = context.appGraph.libraryPreferences
                        pref.newUpdatesCount.changes()
                            .collectLatest { value = if (pref.newShowUpdatesCount.get()) it else 0 }
                    }
                    if (count > 0) {
                        Badge {
                            val desc = pluralStringResource(
                                AMMR.plurals.notification_episodes_generic,
                                count = count,
                                count,
                            )
                            Text(
                                text = count.toString(),
                                modifier = Modifier.semantics { contentDescription = desc },
                            )
                        }
                    }
                }
                is TopLevelRoute.Browse -> {
                    val count by produceState(initialValue = 0) {
                        val pref = context.appGraph.sourcePreferences
                        pref.extensionUpdatesCount.changes().collectLatest { value = it }
                    }
                    if (count > 0) {
                        Badge {
                            val desc = pluralStringResource(
                                MR.plurals.update_check_notification_ext_updates,
                                count = count,
                                count,
                            )
                            Text(
                                text = count.toString(),
                                modifier = Modifier.semantics { contentDescription = desc },
                            )
                        }
                    }
                }
                else -> {}
            }
        },
    ) {
        Icon(
            painter = options.icon,
            contentDescription = options.title,
            tint = LocalContentColor.current,
            modifier = Modifier.size(28.dp),
        )
    }
}

@Composable
private fun NavigationPillItemBackground(
    pillItemWidth: Dp,
    pillItemHeight: Dp,
    pillOffsetX: State<Dp>,
    cornerSizes: State<CornerSizes>,
) {
    Box(
        modifier = Modifier
            .requiredWidth(pillItemWidth)
            .height(pillItemHeight)
            .graphicsLayer {
                translationX = pillOffsetX.value.toPx()
            }
            .background(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = RoundedCornerShape(
                    topStart = cornerSizes.value.topStart,
                    topEnd = cornerSizes.value.topEnd,
                    bottomStart = cornerSizes.value.bottomStart,
                    bottomEnd = cornerSizes.value.bottomEnd,
                ),
            ),
    )
}

data class CornerSizes(
    val topStart: Dp,
    val topEnd: Dp,
    val bottomStart: Dp,
    val bottomEnd: Dp,
)
// <-- AM (NAVIGATION_PILL)
