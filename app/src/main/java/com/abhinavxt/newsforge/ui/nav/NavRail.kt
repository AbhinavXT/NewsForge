package com.abhinavxt.newsforge.ui.nav

import androidx.annotation.DrawableRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.abhinavxt.newsforge.R
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.Hairline

/** Past this scale "Calendar" and "Portfolio" no longer fit the dock or the rail. */
internal const val NAV_MAX_FONT_SCALE = 1.25f

private val RAIL_WIDTH = 80.dp

/** Under this the rail's entries are drawn closer. */
private val SHORT_RAIL = 480.dp

/** The bar's and the rail's last entry, which is an action and not a [Tab]. */
internal const val ASK_LABEL = "Ask"

/** What the rail keeps clear of on its own side, so the screens beside it must not pad for it again. */
internal val railInsets: WindowInsets
    @Composable get() = WindowInsets.systemBars.union(WindowInsets.displayCutout)

/**
 * The tabs down the side, for windows too wide for the bottom dock: the same accent and
 * growing bar, turned to run along the left edge.
 */
@Composable
internal fun NavRail(selected: Tab, onSelect: (Tab) -> Unit, asking: Boolean, onAsk: () -> Unit) {
    val density = LocalDensity.current
    // A phone on its side has height for six entries only at the smallest size a finger can hit.
    val short = with(density) { LocalWindowInfo.current.containerSize.height.toDp() } < SHORT_RAIL
    val itemHeight = if (short) 48.dp else 64.dp
    CompositionLocalProvider(LocalDensity provides Density(density.density, minOf(density.fontScale, NAV_MAX_FONT_SCALE))) {
        Row(Modifier.fillMaxHeight().background(MaterialTheme.colorScheme.background)) {
            Column(
                Modifier
                    .windowInsetsPadding(railInsets.only(WindowInsetsSides.Start + WindowInsetsSides.Vertical))
                    .width(RAIL_WIDTH)
                    .fillMaxHeight()
                    // A short window with large text may not have room for all of them.
                    .verticalScroll(rememberScrollState())
                    .padding(vertical = if (short) 0.dp else 8.dp),
                verticalArrangement = Arrangement.spacedBy(if (short) 0.dp else 4.dp),
            ) {
                for (tab in Tab.entries) {
                    RailItem(
                        tab.label, tabIcon(tab), lit = tab == selected, marked = tab == selected, itemHeight,
                        Modifier.selectable(
                            selected = tab == selected,
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            role = Role.Tab,
                        ) { onSelect(tab) },
                    )
                }
                RailItem(
                    ASK_LABEL, R.drawable.ic_ask, lit = asking, marked = false, itemHeight,
                    Modifier.clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Button,
                        onClick = onAsk,
                    ),
                )
            }
            Box(Modifier.width(1.dp).fillMaxHeight().background(Hairline))
        }
    }
}

/** @param marked whether the bar of the selected tab shows beside it. */
@Composable
private fun RailItem(
    label: String,
    @DrawableRes icon: Int,
    lit: Boolean,
    marked: Boolean,
    height: Dp,
    action: Modifier,
) {
    val tint by animateColorAsState(
        if (lit) MaterialTheme.colorScheme.primary else Chalk500,
        label = "rail-tint",
    )
    val barHeight by animateDpAsState(
        if (marked) 24.dp else 0.dp,
        animationSpec = spring(dampingRatio = 0.7f, stiffness = 600f),
        label = "rail-bar-height",
    )
    Box(Modifier.fillMaxWidth().height(height).then(action)) {
        Box(
            Modifier
                .align(Alignment.CenterStart)
                .width(2.dp)
                .height(barHeight)
                .clip(RoundedCornerShape(topEnd = 2.dp, bottomEnd = 2.dp))
                .background(MaterialTheme.colorScheme.primary)
        )
        Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                painter = painterResource(icon),
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(21.dp),
            )
            Text(
                text = label,
                maxLines = 1,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = if (lit) FontWeight.Bold else FontWeight.SemiBold,
                color = tint,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

/**
 * Icons for the tabs, in the dock and the rail.
 *
 * Mapped here rather than hung off [Tab] so the navigation model stays a pure enum with
 * no resource ids in it — `Nav` is covered by plain JVM tests and should not need an
 * Android `R` on the classpath to be one.
 */
@DrawableRes
internal fun tabIcon(tab: Tab): Int = when (tab) {
    Tab.HOME -> R.drawable.ic_home
    Tab.NEWS -> R.drawable.ic_news
    Tab.CALENDAR -> R.drawable.ic_calendar
    Tab.DESK -> R.drawable.ic_desk
    Tab.PORTFOLIO -> R.drawable.ic_briefcase
}
