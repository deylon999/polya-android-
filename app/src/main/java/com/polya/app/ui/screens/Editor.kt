package com.polya.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.repeatOnLifecycle
import com.polya.app.R
import com.polya.app.data.*
import com.polya.app.ui.*
import com.polya.app.ui.theme.P
import kotlin.math.roundToInt

@Composable
fun InputField(
    value: String,
    onChange: (String) -> Unit,
    placeholder: String = "",
    singleLine: Boolean = true,
    maxLength: Int = 2000,
    modifier: Modifier = Modifier,
    height: Dp = if (singleLine) 50.dp else 156.dp,
) {
    BasicTextField(
        value,
        { onChange(it.take(maxLength)) },
        modifier
            .fillMaxWidth()
            .height(height)
            .clip(RoundedCornerShape(12.dp))
            .background(P.Surface)
            .padding(horizontal = 14.dp, vertical = 13.dp),
        textStyle =
            TextStyle(color = P.Text, fontFamily = P.FontUI, fontSize = 15.sp, lineHeight = 22.sp),
        cursorBrush = SolidColor(P.Accent),
        singleLine = singleLine,
        decorationBox = { inner ->
            Box(
                Modifier.fillMaxSize(),
                contentAlignment = if (singleLine) Alignment.CenterStart else Alignment.TopStart,
            ) {
                if (value.isEmpty()) T(placeholder, 15, false, P.Muted, lineHeight = 22)
                inner()
            }
        },
    )
}

@Composable
fun Editor(s: AppState, vm: PolyaViewModel) {
    val book = s.selectedBook
    val draft = s.myDrafts.firstOrNull { it.id == s.reviewEditingId }
    var score by
        rememberSaveable(book.id, draft?.id, draft?.revision, s.editorNonce) {
            mutableIntStateOf(draft?.rating ?: s.local.ratings[book.id] ?: 92)
        }
    var title by
        rememberSaveable(book.id, draft?.id, draft?.revision, s.editorNonce) {
            mutableStateOf(draft?.title ?: "")
        }
    var body by
        rememberSaveable(book.id, draft?.id, draft?.revision, s.editorNonce) {
            mutableStateOf(draft?.body ?: "")
        }
    var spoiler by
        rememberSaveable(book.id, draft?.id, draft?.revision, s.editorNonce) {
            mutableStateOf(draft?.spoilers ?: false)
        }
    val locked = draft?.status == ReviewStatus.APPROVED
    if (locked) {
        Column(Modifier.fillMaxSize()) {
            Header("Рецензия", vm::back)
            Column(Modifier.padding(24.dp)) {
                T("Опубликовано", 14, true, P.Accent)
                SpacerH(12)
                val published = requireNotNull(draft)
                T(formatRating(published.rating), 48, true, P.Accent)
                SpacerH(12)
                T(published.title, 22, true)
                SpacerH(9)
                T(published.body, 15, false, P.Muted, lineHeight = 22)
                SpacerH(16)
                T("Оценка зафиксирована.", 13, false, P.Muted)
            }
        }
        return
    }
    Column(Modifier.fillMaxSize()) {
        Header(if (draft == null) "Новая рецензия" else "Редактирование", vm::back)
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp)
        ) {
            SpacerH(10)
            Row(
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(13.dp))
                    .background(P.Surface)
                    .padding(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Cover(book, 39.dp, 54.dp)
                SpacerW(13)
                Column(Modifier.weight(1f)) {
                    T(book.title, 16, true, lineHeight = 22)
                    T(book.author, 13, false, P.Muted, lineHeight = 19)
                }
            }
            if (draft != null) {
                SpacerH(12)
                ReviewStatusPill(draft.status)
            }
            if (
                book.id !in s.local.finished &&
                    (draft?.revision ?: 0) == 0 &&
                    s.dictionarySettings.accountId.isNotBlank()
            ) {
                SpacerH(12)
                PButton(
                    "Подтвердить прочтение",
                    { vm.markRead(book) },
                    Modifier.fillMaxWidth(),
                    secondary = true,
                )
                SpacerH(5)
                T(
                    "Для отправки на модерацию нужна отметка о прочтении.",
                    12,
                    false,
                    P.Muted,
                    lineHeight = 17,
                )
            }
            SpacerH(23)
            T("Твоя оценка", 16, true, lineHeight = 22)
            SpacerH(8)
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Box(Modifier.clip(RoundedCornerShape(11.dp)).background(P.Raised)) {
                    IconAction(
                        R.drawable.ic_minus,
                        "Уменьшить оценку",
                        { score = (score - 1).coerceAtLeast(0) },
                        box = 46,
                    )
                }
                T(formatRating(score), 64, true, P.Accent, lineHeight = 72, spacing = -3f)
                Box(Modifier.clip(RoundedCornerShape(11.dp)).background(P.Raised)) {
                    IconAction(
                        R.drawable.ic_plus,
                        "Увеличить оценку",
                        { score = (score + 1).coerceAtMost(100) },
                        box = 46,
                    )
                }
            }
            Slider(
                value = score.toFloat(),
                onValueChange = { score = it.roundToInt() },
                valueRange = 0f..100f,
                colors =
                    SliderDefaults.colors(
                        thumbColor = P.Accent,
                        activeTrackColor = P.Accent,
                        inactiveTrackColor = P.Line,
                    ),
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                T("0", 12, false, P.Muted)
                T("Шаг оценки 0,1", 12, false, P.Muted)
                T("10", 12, false, P.Muted)
            }
            SpacerH(24)
            T("Заголовок", 14, true, lineHeight = 20)
            SpacerH(8)
            InputField(title, { title = it }, "Название рецензии", maxLength = 120)
            SpacerH(18)
            T("Рецензия", 14, true, lineHeight = 20)
            SpacerH(8)
            Column(Modifier.clip(RoundedCornerShape(12.dp)).background(P.Surface)) {
                InputField(
                    body,
                    { body = it },
                    "Расскажи о своих впечатлениях",
                    singleLine = false,
                    height = 142.dp,
                )
                T(
                    "${body.length} / 2 000",
                    12,
                    false,
                    P.Muted,
                    Modifier.align(Alignment.End).padding(end = 14.dp, bottom = 11.dp),
                )
            }
            SpacerH(16)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    T("Содержит спойлеры", 14, true, lineHeight = 20)
                    T("Скрыть сюжетные повороты", 12, false, P.Muted, lineHeight = 18)
                }
                Switch(
                    spoiler,
                    { spoiler = it },
                    colors =
                        SwitchDefaults.colors(
                            checkedThumbColor = P.Inverse,
                            checkedTrackColor = P.Accent,
                            uncheckedTrackColor = P.Raised,
                            uncheckedThumbColor = P.Muted,
                            uncheckedBorderColor = P.Line,
                        ),
                )
            }
            SpacerH(8)
        }
        Column(
            Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val ratingOnly = title.isBlank() && body.isBlank()
            PButton(
                if (locked) "Опубликовано"
                else if (s.reviewBusy) "Отправка…"
                else if (ratingOnly) "Сохранить оценку" else "Отправить на модерацию",
                { vm.submit(score, title, body, spoiler) },
                Modifier.fillMaxWidth(),
                height = 53,
                enabled = !locked && !s.reviewBusy,
            )
            SpacerH(7)
            T(
                if (ratingOnly)
                    "Оценка сразу учитывается в рейтинге книги. Текст рецензии можно добавить позже."
                else "После публикации оценку изменить нельзя.",
                12,
                false,
                P.Muted,
                lineHeight = 17,
            )
        }
    }
}

@Composable
fun Profile(s: AppState, vm: PolyaViewModel) {
    LaunchedEffect(s.dictionarySettings) {
        vm.refreshReviews()
        vm.loadOwnProfile()
    }
    val profile = s.ownProfile
    Column(Modifier.fillMaxSize()) {
        Header("Профиль", vm::back)
        Column(Modifier.verticalScroll(rememberScrollState()).padding(24.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Avatar(profile?.initials ?: "Я", 64)
                SpacerW(14)
                Column(Modifier.weight(1f)) {
                    T(profile?.displayName?.ifBlank { "Мой профиль" } ?: "Мой профиль", 23, true)
                    T(
                        if (profile?.handle?.isNotBlank() == true) "@" + profile.handle
                        else if (s.dictionarySettings.accountId.isBlank()) "Локальный профиль"
                        else "Настрой имя и ник",
                        14,
                        false,
                        P.Muted,
                    )
                }
            }
            SpacerH(18)
            if (s.dictionarySettings.accountId.isNotBlank()) {
                if (profile?.isPublic == true) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PButton(
                            "Редактировать",
                            { vm.go(Screen.PROFILE_EDIT) },
                            Modifier.weight(1f),
                            secondary = true,
                        )
                        PButton(
                            "Мой профиль",
                            { vm.openPublicProfile(profile.id) },
                            Modifier.weight(1f),
                        )
                    }
                } else
                    PButton(
                        "Настроить публичный профиль",
                        { vm.go(Screen.PROFILE_EDIT) },
                        Modifier.fillMaxWidth(),
                    )
            } else PButton("Войти в аккаунт", { vm.go(Screen.ACCOUNT) }, Modifier.fillMaxWidth())
            SpacerH(20)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ProfileStat(
                    s.local.finished.size.toString(),
                    "Прочитано здесь",
                    Modifier.weight(1f),
                )
                ProfileStat(s.vocabulary.size.toString(), "Слов в словаре", Modifier.weight(1f))
            }
            SpacerH(12)
            T(
                if (s.syncing) "Синхронизация…"
                else if (s.online) "Онлайн · синхронизация включена"
                else "Офлайн-режим · данные на устройстве",
                13,
                true,
                if (s.online) P.Accent else P.Muted,
                lineHeight = 19,
            )
            SpacerH(6)
            val synced =
                if (s.local.syncedAt > 0L) {
                    java.time.format.DateTimeFormatter.ofPattern("dd.MM, HH:mm")
                        .format(
                            java.time.Instant.ofEpochMilli(s.local.syncedAt)
                                .atZone(java.time.ZoneId.systemDefault())
                        )
                } else "ещё не выполнялась"
            T("Последняя синхронизация: $synced", 12, false, P.Muted, lineHeight = 17)
            SpacerH(20)
            Rule()
            SpacerH(16)
            PButton(
                if (s.syncing) "Синхронизация…" else "Синхронизировать",
                { vm.syncNow() },
                Modifier.fillMaxWidth(),
                enabled = !s.syncing,
            )
            SpacerH(10)
            PButton(
                "Подробная статистика чтения",
                { vm.go(Screen.STATS) },
                Modifier.fillMaxWidth(),
                secondary = true,
            )
            SpacerH(10)
            PButton(
                if (s.local.follows.isEmpty()) "Подписки и лента"
                else "Подписки и лента · ${s.local.follows.size}",
                { vm.go(Screen.SUBSCRIPTIONS) },
                Modifier.fillMaxWidth(),
                secondary = true,
            )
            SpacerH(10)
            PButton(
                "Мои рецензии · ${s.myDrafts.count{it.status==ReviewStatus.PENDING}} на проверке",
                { vm.go(Screen.DRAFTS) },
                Modifier.fillMaxWidth(),
                secondary = true,
            )
            SpacerH(10)
            PButton(
                "Мой словарь",
                { vm.go(Screen.WORDS) },
                Modifier.fillMaxWidth(),
                secondary = true,
            )
            SpacerH(10)
            PButton(
                "Найти читателей",
                { vm.go(Screen.READERS) },
                Modifier.fillMaxWidth(),
                secondary = true,
            )
            SpacerH(10)
            PButton(
                "Админ-панель модерации",
                { vm.go(Screen.ADMIN) },
                Modifier.fillMaxWidth(),
                secondary = true,
            )
            SpacerH(10)
            PButton(
                "Настройки чтения",
                { vm.go(Screen.SETTINGS) },
                Modifier.fillMaxWidth(),
                secondary = true,
            )
            SpacerH(10)
            PButton("Аккаунт", { vm.go(Screen.ACCOUNT) }, Modifier.fillMaxWidth(), secondary = true)
            SpacerH(22)
            Rule()
            SpacerH(18)
            T("Подключение к серверу", 17, true, lineHeight = 23)
            SpacerH(6)
            T(
                "Прогресс, библиотека, оценки и рецензии сохраняются офлайн и синхронизируются, когда сервер доступен.",
                13,
                false,
                P.Muted,
                lineHeight = 19,
            )
            SpacerH(14)
            T("Адрес API", 13, true, lineHeight = 19)
            SpacerH(6)
            InputField(
                s.local.serverUrl,
                { vm.setServerUrl(it) },
                "http://10.0.2.2:8080",
                maxLength = 300,
            )
            SpacerH(12)
            T("Токен администратора", 13, true, lineHeight = 19)
            SpacerH(6)
            InputField(
                s.local.adminToken,
                { vm.setAdminToken(it) },
                "Нужен только для модерации",
                maxLength = 200,
            )
            SpacerH(12)
            T("ID пользователя", 13, true, lineHeight = 19)
            SpacerH(6)
            InputField(s.local.userId, { vm.setUserId(it) }, "user-…", maxLength = 80)
            SpacerH(6)
            T(
                "Одинаковый ID на двух устройствах включает общую синхронизацию библиотеки, прогресса и оценок.",
                11,
                false,
                P.Muted,
                lineHeight = 16,
            )
            SpacerH(8)
            T("ID устройства: ${s.local.deviceId.take(8)}…", 11, false, P.Muted, lineHeight = 16)
            SpacerH(24)
        }
    }
}

@Composable
fun ReviewStatusPill(status: ReviewStatus) {
    val (bg, fg) =
        when (status) {
            ReviewStatus.DRAFT -> Color(0xFF2B3038) to P.Muted
            ReviewStatus.PENDING -> Color(0xFF29394B) to Color(0xFFB4C7E4)
            ReviewStatus.APPROVED -> Color(0xFF20392F) to Color(0xFFA8D7BC)
            ReviewStatus.REJECTED -> Color(0xFF422F35) to Color(0xFFE6AAB5)
        }
    Row(
        Modifier.clip(RoundedCornerShape(8.dp))
            .background(bg)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(6.dp).clip(RoundedCornerShape(3.dp)).background(fg))
        SpacerW(6)
        T(status.label, 12, true, fg, lineHeight = 16)
    }
}

@Composable
fun Drafts(s: AppState, vm: PolyaViewModel) {
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    LaunchedEffect(s.dictionarySettings, owner) {
        if (s.dictionarySettings.accountId.isNotBlank())
            owner.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
                while (true) {
                    vm.refreshReviews()
                    kotlinx.coroutines.delay(30_000)
                }
            }
    }
    Column(Modifier.fillMaxSize()) {
        Header(
            "Мои рецензии",
            vm::back,
            R.drawable.ic_more,
            "Обновить статус",
            {
                if (s.dictionarySettings.accountId.isNotBlank()) vm.refreshReviews()
                else vm.syncNow(manual = false)
            },
        )
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                T("${s.myDrafts.size} рецензий", 16, true)
                T("Одна рецензия на книгу", 12, false, P.Muted, lineHeight = 17)
            }
            if (s.dictionarySettings.accountId.isNotBlank())
                PButton(
                    if (s.reviewBusy) "Обновляем…" else "Обновить",
                    { vm.refreshReviews() },
                    height = 38,
                    secondary = true,
                    enabled = !s.reviewBusy,
                )
            else
                PButton(
                    if (s.syncing) "Синхронизация…" else "Синхронизировать",
                    { vm.syncNow() },
                    height = 38,
                    secondary = true,
                    enabled = !s.syncing,
                )
        }
        androidx.compose.foundation.lazy.LazyColumn(
            contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (s.myDrafts.isEmpty()) item { Empty("У тебя ещё нет рецензий.") }
            items(s.myDrafts, key = { it.id }) { d ->
                val book =
                    s.books.firstOrNull { it.id == d.bookId }
                        ?: Book(
                            d.bookId,
                            d.bookTitle.ifBlank { "Книга" },
                            d.bookAuthor,
                            d.bookAuthor,
                        )
                Column(
                    Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(P.Surface)
                        .border(1.dp, P.Line, RoundedCornerShape(16.dp))
                        .padding(15.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Cover(book, 39.dp, 54.dp)
                        SpacerW(11)
                        Column(Modifier.weight(1f)) {
                            T(book.title, 14, true, lineHeight = 19, maxLines = 2)
                            if (book.author.isNotBlank())
                                T(book.author, 12, false, P.Muted, lineHeight = 17, maxLines = 1)
                        }
                        Box(
                            Modifier.clip(RoundedCornerShape(10.dp))
                                .background(P.Dim)
                                .padding(horizontal = 10.dp, vertical = 7.dp)
                        ) {
                            T(
                                formatRating(d.rating),
                                27,
                                true,
                                P.Accent,
                                lineHeight = 32,
                                spacing = -.7f,
                            )
                        }
                    }
                    SpacerH(13)
                    T(d.title, 19, true, lineHeight = 24)
                    SpacerH(6)
                    T(d.body, 14, false, P.Muted, lineHeight = 21, maxLines = 4)
                    SpacerH(13)
                    ReviewStatusPill(d.status)
                    when (d.status) {
                        ReviewStatus.DRAFT -> {
                            SpacerH(7)
                            T("Не отправлена на модерацию.", 12, false, P.Muted, lineHeight = 17)
                        }
                        ReviewStatus.PENDING -> {
                            SpacerH(7)
                            T(
                                "Можно изменить до завершения проверки.",
                                12,
                                false,
                                P.Muted,
                                lineHeight = 17,
                            )
                        }
                        ReviewStatus.APPROVED -> {
                            SpacerH(7)
                            T("Оценка и текст зафиксированы.", 12, false, P.Muted, lineHeight = 17)
                        }
                        ReviewStatus.REJECTED -> {
                            val note = d.reason.ifBlank { d.moderationNote }
                            if (note.isNotBlank()) {
                                SpacerH(7)
                                T(note, 13, false, Color(0xFFE6AAB5), lineHeight = 19)
                            }
                        }
                    }
                    SpacerH(13)
                    PButton(
                        if (d.status == ReviewStatus.APPROVED) "Посмотреть" else "Редактировать",
                        {
                            if (d.status == ReviewStatus.APPROVED) vm.viewReview(book, d)
                            else vm.startReview(book)
                        },
                        Modifier.fillMaxWidth(),
                        height = 42,
                        secondary = true,
                        enabled = !s.reviewBusy,
                    )
                }
            }
        }
    }
}
