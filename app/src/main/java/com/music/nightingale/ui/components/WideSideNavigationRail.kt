package com.music.nightingale.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.music.nightingale.R
import com.music.nightingale.ui.icons.SfIcons

/** Breakpoint from which the main shell switches from bottom tab bar to a left side rail/sidebar. */
val SIDE_NAV_MIN_WIDTH: Dp = 840.dp

/** Breakpoint from which the side rail expands into a full iPadOS / Apple Music sidebar with text labels beside icons. */
private val SIDE_NAV_EXPANDED_WIDTH: Dp = 1100.dp

/**
 * Apple Music / iPadOS-inspired translucent side navigation rail for large tablets,
 * unfolded foldables in landscape, and ultra-wide displays.
 */
@Composable
fun WideSideNavigationRail(
    tabs: List<BottomTab>,
    selectedIndex: Int,
    windowWidth: Dp,
    inSettings: Boolean,
    onTabSelected: (Int) -> Unit,
    onActiveTabTap: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val expanded = windowWidth >= SIDE_NAV_EXPANDED_WIDTH
    val railWidth = if (expanded) 224.dp else 84.dp
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val railBg = if (isDark) {
        Color(0xFF101116).copy(alpha = 0.72f)
    } else {
        Color(0xFFFFFFFF).copy(alpha = 0.72f)
    }
    val dividerColor = MaterialTheme.colorScheme.outline.copy(alpha = if (isDark) 0.28f else 0.35f)

    Row(modifier = modifier.fillMaxHeight()) {
        Column(
            modifier = Modifier
                .width(railWidth)
                .fillMaxHeight()
                .background(railBg)
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = if (expanded) 12.dp else 10.dp, vertical = 14.dp),
            horizontalAlignment = if (expanded) Alignment.Start else Alignment.CenterHorizontally,
        ) {
            // Brand header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = if (expanded) 8.dp else 0.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = if (expanded) Arrangement.Start else Arrangement.Center,
            ) {
                Image(
                    painter = painterResource(R.drawable.ic_nightingale_logo),
                    contentDescription = "Nightingale Music",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(if (expanded) 34.dp else 38.dp)
                        .clip(RoundedCornerShape(10.dp)),
                )
                if (expanded) {
                    Spacer(Modifier.width(10.dp))
                    Column {
                        Text(
                            text = "夜莺音乐",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onBackground,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                        )
                        Text(
                            text = "Nightingale",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                }
            }

            Spacer(Modifier.height(14.dp))

            // Primary navigation destinations
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                horizontalAlignment = if (expanded) Alignment.Start else Alignment.CenterHorizontally,
            ) {
                tabs.forEachIndexed { index, tab ->
                    val selected = !inSettings && index == selectedIndex
                    SideRailNavItem(
                        tab = tab,
                        selected = selected,
                        expanded = expanded,
                        onClick = {
                            if (selected) onActiveTabTap() else onTabSelected(index)
                        },
                    )
                }
            }

            // Bottom quick shortcut to Settings
            Spacer(Modifier.height(8.dp))
            SideRailNavItem(
                tab = BottomTab("设置", SfIcons.Settings),
                selected = inSettings,
                expanded = expanded,
                onClick = onOpenSettings,
            )
        }

        // Subtle vertical separator line
        Box(
            modifier = Modifier
                .width(0.5.dp)
                .fillMaxHeight()
                .background(dividerColor),
        )
    }
}

@Composable
private fun SideRailNavItem(
    tab: BottomTab,
    selected: Boolean,
    expanded: Boolean,
    onClick: () -> Unit,
) {
    val activeBg = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
    val contentColor = if (selected) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }

    if (expanded) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(if (selected) activeBg else Color.Transparent)
                .clickable(onClick = onClick)
                .padding(horizontal = 12.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = tab.icon,
                contentDescription = tab.label,
                tint = contentColor,
                modifier = Modifier.size(21.dp),
            )
            Text(
                text = tab.label,
                style = MaterialTheme.typography.bodyLarge,
                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onBackground,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    } else {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(if (selected) activeBg else Color.Transparent)
                .clickable(onClick = onClick)
                .padding(vertical = 10.dp, horizontal = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                imageVector = tab.icon,
                contentDescription = tab.label,
                tint = contentColor,
                modifier = Modifier.size(22.dp),
            )
            Text(
                text = tab.label,
                style = MaterialTheme.typography.labelSmall,
                color = contentColor,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
