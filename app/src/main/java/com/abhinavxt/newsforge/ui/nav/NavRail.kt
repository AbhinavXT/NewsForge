package com.abhinavxt.newsforge.ui.nav

import androidx.annotation.DrawableRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.abhinavxt.newsforge.R
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.Hairline

/** Past this scale "Calendar" and "Portfolio" no longer fit the dock or the rail. */
internal const val NAV_MAX_FONT_SCALE = 1.25f

private val RAIL_WIDTH = 80.dp

/** What the rail keeps clear of on its own side, so the screens beside it must not pad for it again. */
internal val railInsets: WindowInsets
    @Composable get() = WindowInsets.systemBars.union(WindowInsets.displayCutout)

/**
 * The tabs down the side, for windows too wide for the bottom dock: the same accent and
 * growing bar, turned to run along the left edge.
 */
@Composable
internal fun NavRail(selected: Tab, onSelect: (Tab) -> Unit) {
    val density = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(density.density, minOf(density.fontScale, NAV_MAX_FONT_SCALE))) {
        Row(Modifier.fillMaxHeight().background(MaterialTheme.colorScheme.background)) {
            Column(
                Modifier
                    .windowInsetsPadding(railInsets.only(WindowInsetsSides.Start + WindowInsetsSides.Vertical))
                    .width(RAIL_WIDTH)
                    .fillMaxHeight()
                    // A phone on its side with large text may not have room for all five.
                    .verticalScroll(rememberScrollState())
                    .padding(vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                for (tab in Tab.entries) RailItem(tab, tab == selected, onSelect)
            }
            Box(Modifier.width(1.dp).fillMaxHeight().background(Hairline))
        }
    }
}

@Composable
private fun RailItem(tab: Tab, isSelected: Boolean, onSelect: (Tab) -> Unit) {
    val tint by animateColorAsState(
        if (isSelected) MaterialTheme.colorScheme.primary else Chalk500,
        label = "rail-tint",
    )
    val barHeight by animateDpAsState(
        if (isSelected) 24.dp else 0.dp,
        animationSpec = spring(dampingRatio = 0.7f, stiffness = 600f),
        label = "rail-bar-height",
    )
    Box(
        Modifier
            .fillMaxWidth()
            .height(64.dp)
            .selectable(
                selected = isSelected,
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Tab,
            ) { onSelect(tab) },
    ) {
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
                painter = painterResource(tabIcon(tab)),
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(21.dp),
            )
            Text(
                text = tab.label,
                maxLines = 1,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.SemiBold,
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
