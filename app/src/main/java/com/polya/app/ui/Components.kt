package com.polya.app.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.polya.app.R
import com.polya.app.data.Book
import com.polya.app.data.Screen
import com.polya.app.ui.theme.P

@Composable
fun T(
    text: String,
    size: Int = 15,
    bold: Boolean = false,
    color: Color = P.Text,
    modifier: Modifier = Modifier,
    lineHeight: Int = (size * 1.35).toInt(),
    maxLines: Int = Int.MAX_VALUE,
    align: TextAlign = TextAlign.Start,
    spacing: Float = 0f,
) {
    Text(
        text,
        modifier,
        style =
            TextStyle(
                fontFamily = P.FontUI,
                fontSize = size.sp,
                lineHeight = lineHeight.sp,
                fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
                color = color,
                letterSpacing = spacing.sp,
                textAlign = align,
            ),
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
fun SpacerH(h: Int) {
    Spacer(Modifier.height(h.dp))
}

@Composable
fun SpacerW(w: Int) {
    Spacer(Modifier.width(w.dp))
}

@Composable
fun Rule(color: Color = P.Line) {
    Box(Modifier.fillMaxWidth().height(1.dp).background(color))
}

@Composable
fun Glyph(
    @DrawableRes id: Int,
    description: String? = null,
    size: Int = 24,
    color: Color = P.Text,
) {
    Icon(
        painterResource(id),
        contentDescription = description,
        tint = color,
        modifier = Modifier.size(size.dp),
    )
}

@Composable
fun IconAction(
    @DrawableRes id: Int,
    label: String,
    onClick: () -> Unit,
    color: Color = P.Text,
    size: Int = 24,
    box: Int = 44,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier
            .size(box.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Glyph(id, label, size, color)
    }
}

@Composable
fun PButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    height: Int = 49,
    secondary: Boolean = false,
    paper: Boolean = false,
    @DrawableRes icon: Int? = null,
    enabled: Boolean = true,
) {
    val bg = if (paper) P.PaperInk else if (secondary) P.Raised else P.Accent
    val fg = if (paper || secondary) P.Text else P.Inverse
    Row(
        modifier
            .heightIn(min = height.dp)
            .height(height.dp)
            .clip(RoundedCornerShape(11.dp))
            .background(if (enabled) bg else bg.copy(alpha = .45f))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Glyph(icon, null, 19, fg)
            SpacerW(8)
        }
        T(
            label,
            15,
            true,
            fg,
            maxLines = 2,
            align = TextAlign.Center,
            lineHeight = 19,
            spacing = -.26f,
        )
    }
}

@Composable
fun Avatar(initials: String, size: Int = 38, onClick: (() -> Unit)? = null, alt: Boolean = false) {
    val mod =
        Modifier.size(size.dp)
            .clip(CircleShape)
            .background(if (alt) Color(0xFF2C2D37) else Color(0xFF29323D))
    Box(
        if (onClick != null) mod.clickable(role = Role.Button, onClick = onClick) else mod,
        contentAlignment = Alignment.Center,
    ) {
        T(initials, 12, true, P.Accent, lineHeight = 16)
    }
}

@Composable
fun Header(
    title: String,
    onBack: (() -> Unit)? = null,
    action: Int? = null,
    actionLabel: String = "",
    onAction: () -> Unit = {},
    light: Boolean = false,
) {
    val ink = if (light) P.PaperInk else P.Text
    Row(
        Modifier.fillMaxWidth()
            .height(if (onBack != null) 52.dp else 64.dp)
            .padding(horizontal = if (onBack != null) 12.dp else 24.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            IconAction(R.drawable.ic_back, "Назад", onBack, ink)
            SpacerW(0)
        }
        T(
            title,
            if (onBack != null) 20 else 31,
            true,
            ink,
            Modifier.weight(1f),
            if (onBack != null) 26 else 38,
            spacing = if (onBack != null) -.4f else -1.1f,
            maxLines = 1,
        )
        if (action != null) IconAction(action, actionLabel, onAction, ink)
    }
}

@Composable
fun Section(title: String, action: String? = null, onAction: () -> Unit = {}) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        T(title, 21, true, modifier = Modifier.weight(1f), lineHeight = 27, spacing = -.5f)
        if (action != null)
            Row(
                Modifier.heightIn(min = 36.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .clickable(role = Role.Button, onClick = onAction),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                T(action, 13, true, P.Accent, lineHeight = 20)
                Glyph(R.drawable.ic_right, null, 15, P.Accent)
            }
    }
}

@Composable
fun Cover(
    book: Book,
    width: Dp,
    height: Dp = width / 0.705f,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    val fg = if (book.lightCover) P.PaperInk else P.Text
    val round = if (width >= 60.dp) 7.dp else 4.dp
    val base =
        modifier
            .width(width)
            .height(height)
            .clip(RoundedCornerShape(round))
            .background(Color(book.coverColor))
    Column(if (onClick == null) base else base.clickable(role = Role.Button, onClick = onClick)) {
        if (book.artwork != null) {
            Image(
                painterResource(book.artwork),
                null,
                Modifier.fillMaxWidth().height(height * .62f),
                contentScale = ContentScale.Crop,
            )
        } else {
            Box(
                Modifier.fillMaxWidth().height(height * .62f).background(P.Dim),
                contentAlignment = Alignment.Center,
            ) {
                Glyph(
                    R.drawable.ic_book,
                    null,
                    (width.value * .35f).toInt().coerceAtLeast(18),
                    P.Accent,
                )
            }
        }
        Column(
            Modifier.fillMaxWidth()
                .weight(1f)
                .padding(horizontal = width * .08f, vertical = height * .033f),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            T(
                book.title,
                (width.value * .103f).toInt().coerceAtLeast(6),
                true,
                fg,
                lineHeight = (width.value * .13f).toInt().coerceAtLeast(7),
                maxLines = 2,
            )
            T(
                book.coverAuthor,
                (width.value * .055f).toInt().coerceAtLeast(4),
                false,
                fg.copy(alpha = .86f),
                lineHeight = (width.value * .075f).toInt().coerceAtLeast(5),
                maxLines = 1,
            )
        }
    }
}

@Composable
fun Progress(percent: Float, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(3.dp)).background(P.Line)) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(percent.coerceIn(0f, 1f)).background(P.Accent))
    }
}

@Composable
fun PolyaNav(active: Screen, onTab: (Screen) -> Unit) {
    Column(Modifier.fillMaxWidth().background(P.Bg)) {
        Rule()
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 10.dp).height(72.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val values =
                listOf(
                    Triple(Screen.HOME, R.drawable.ic_home, "Главная"),
                    Triple(Screen.SEARCH, R.drawable.ic_search, "Поиск"),
                    Triple(Screen.REVIEWS, R.drawable.ic_chat, "Рецензии"),
                    Triple(Screen.LIBRARY, R.drawable.ic_book, "Мои книги"),
                )
            values.forEach { (screen, icon, label) ->
                val isActive = screen == active
                val col = if (isActive) P.Accent else P.Muted
                Column(
                    Modifier.weight(1f)
                        .fillMaxHeight()
                        .semantics { selected = isActive }
                        .clickable(role = Role.Tab) { onTab(screen) },
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        Modifier.padding(top = 6.dp)
                            .width(27.dp)
                            .height(3.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(if (isActive) P.Accent else Color.Transparent)
                    )
                    SpacerH(9)
                    Glyph(icon, null, 23, col)
                    SpacerH(5)
                    T(label, 11, true, col, lineHeight = 15, align = TextAlign.Center, maxLines = 1)
                }
            }
        }
    }
}

@Composable
fun Tabs(labels: List<String>, selected: Int, onSelect: (Int) -> Unit, gap: Int = 23) {
    Box(Modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth().align(Alignment.BottomCenter).height(1.dp).background(P.Line))
        Row(horizontalArrangement = Arrangement.spacedBy(gap.dp)) {
            labels.forEachIndexed { index, label ->
                Column(
                    Modifier.heightIn(min = 44.dp)
                        .clickable(role = Role.Tab) { onSelect(index) }
                        .semantics { this.selected = index == selected },
                    horizontalAlignment = Alignment.Start,
                    verticalArrangement = Arrangement.Bottom,
                ) {
                    T(
                        label,
                        14,
                        true,
                        if (index == selected) P.Text else P.Muted,
                        lineHeight = 21,
                        maxLines = 1,
                    )
                    SpacerH(10)
                    // Match the reference underline to its label rather than using a filled tab.
                    Box(
                        Modifier.width((label.length * 7.2f).dp)
                            .height(3.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(if (index == selected) P.Accent else Color.Transparent)
                    )
                }
            }
        }
    }
}

@Composable
fun Empty(text: String) {
    T(text, 15, false, P.Muted, Modifier.fillMaxWidth().padding(vertical = 28.dp), lineHeight = 22)
}
