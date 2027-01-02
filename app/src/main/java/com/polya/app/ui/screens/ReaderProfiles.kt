package com.polya.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Switch
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.polya.app.R
import com.polya.app.data.*
import com.polya.app.ui.*
import com.polya.app.ui.theme.P
import kotlinx.coroutines.delay

@Composable
fun ProfileEdit(s: AppState, vm: PolyaViewModel) {
    val profile = s.ownProfile
    LaunchedEffect(s.dictionarySettings) { vm.loadOwnProfile() }
    Column(Modifier.fillMaxSize()) {
        Header("Профиль читателя", vm::back)
        if (profile == null) {
            Column(Modifier.padding(24.dp)) {
                if (s.ownProfileBusy) CircularProgressIndicator(color = P.Accent)
                else {
                    T(
                        s.ownProfileError ?: "Войди в аккаунт, чтобы создать профиль.",
                        15,
                        false,
                        P.Muted,
                    )
                    SpacerH(14)
                    PButton(
                        if (s.dictionarySettings.accountId.isBlank()) "Войти" else "Повторить",
                        {
                            if (s.dictionarySettings.accountId.isBlank()) vm.go(Screen.ACCOUNT)
                            else vm.loadOwnProfile()
                        },
                        Modifier.fillMaxWidth(),
                    )
                }
            }
            return@Column
        }
        var name by
            rememberSaveable(
                profile.id,
                profile.handle,
                profile.displayName,
                profile.bio,
                profile.isPublic,
            ) {
                mutableStateOf(profile.displayName)
            }
        var handle by
            rememberSaveable(
                profile.id,
                profile.handle,
                profile.displayName,
                profile.bio,
                profile.isPublic,
            ) {
                mutableStateOf(profile.handle)
            }
        var bio by
            rememberSaveable(
                profile.id,
                profile.handle,
                profile.displayName,
                profile.bio,
                profile.isPublic,
            ) {
                mutableStateOf(profile.bio)
            }
        var visible by
            rememberSaveable(
                profile.id,
                profile.handle,
                profile.displayName,
                profile.bio,
                profile.isPublic,
            ) {
                mutableStateOf(profile.isPublic)
            }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(24.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Avatar(name.trim().take(2).uppercase().ifBlank { "Я" }, 64)
                SpacerW(15)
                Column {
                    T(name.ifBlank { "Твоё имя" }, 22, true)
                    T("@" + handle.ifBlank { "username" }, 14, false, P.Muted)
                }
            }
            SpacerH(24)
            T("Имя", 14, true)
            SpacerH(8)
            InputField(name, { name = it }, "Как тебя называть", maxLength = 40)
            SpacerH(16)
            T("Ник", 14, true)
            SpacerH(8)
            InputField(
                handle,
                {
                    handle =
                        it.lowercase(java.util.Locale.ROOT).filter { c ->
                            c in 'a'..'z' || c in '0'..'9' || c == '_'
                        }
                },
                "username",
                maxLength = 24,
            )
            SpacerH(6)
            T("3–24 символа: латиница, цифры, подчёркивание.", 12, false, P.Muted)
            SpacerH(16)
            T("О себе", 14, true)
            SpacerH(8)
            InputField(bio, { bio = it }, "Расскажи о любимых книгах", false, 180, height = 100.dp)
            SpacerH(6)
            T("${bio.length}/180", 12, false, P.Muted)
            SpacerH(22)
            Rule()
            SpacerH(16)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    T("Публичный профиль", 16, true)
                    SpacerH(4)
                    T(
                        "Другие читатели смогут найти тебя и увидеть опубликованные рецензии.",
                        13,
                        false,
                        P.Muted,
                        lineHeight = 19,
                    )
                }
                Switch(visible, { visible = it })
            }
            SpacerH(10)
            T(
                "Почта, личный словарь и библиотека не публикуются. При закрытии профиля одобренные рецензии остаются в ленте без ссылки на профиль.",
                12,
                false,
                P.Muted,
                lineHeight = 18,
            )
            if (s.ownProfileError != null) {
                SpacerH(12)
                T(s.ownProfileError, 13, false, P.Accent)
            }
        }
        Box(Modifier.padding(24.dp)) {
            PButton(
                if (s.ownProfileBusy) "Сохраняем…" else "Сохранить",
                { vm.saveProfile(ProfileInput(handle, name, bio, visible)) },
                Modifier.fillMaxWidth(),
                height = 54,
                enabled = !s.ownProfileBusy && validHandle(handle) && name.trim().length in 2..40,
            )
        }
    }
}

@Composable
fun ReadersScreen(s: AppState, vm: PolyaViewModel) {
    var query by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(query, s.dictionarySettings) {
        delay(280)
        vm.searchReaders(query)
    }
    Column(Modifier.fillMaxSize()) {
        Header("Читатели", vm::back)
        Box(Modifier.padding(horizontal = 24.dp)) {
            InputField(query, { query = it }, "Имя или @ник", maxLength = 60)
        }
        LazyColumn(
            Modifier.weight(1f),
            contentPadding = PaddingValues(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (s.readersBusy)
                item {
                    CircularProgressIndicator(color = P.Accent, modifier = Modifier.size(26.dp))
                }
            else if (s.readersError != null)
                item {
                    T(s.readersError, 14, false, P.Muted)
                    SpacerH(12)
                    PButton(
                        "Повторить",
                        { vm.searchReaders(query) },
                        Modifier.fillMaxWidth(),
                        secondary = true,
                    )
                }
            else if (s.readers.isEmpty())
                item {
                    Empty(
                        if (query.isBlank()) "Пока нет публичных профилей."
                        else "Читатели не найдены."
                    )
                }
            items(s.readers, key = { it.id }) { profile ->
                Row(
                    Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(P.Surface)
                        .clickable { vm.openPublicProfile(profile.id) }
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Avatar(profile.initials, 48)
                    SpacerW(12)
                    Column(Modifier.weight(1f)) {
                        T(profile.name, 17, true, maxLines = 1)
                        T("@" + profile.handle, 13, false, P.Muted, maxLines = 1)
                        if (profile.reviewCount > 0) {
                            SpacerH(4)
                            T("${profile.reviewCount} рецензий", 12, false, P.Accent)
                        }
                    }
                    Glyph(R.drawable.ic_right, null, 18, P.Muted)
                }
            }
        }
    }
}

@Composable
fun PublicProfileScreen(s: AppState, vm: PolyaViewModel) {
    val reader = s.publicReader
    Column(Modifier.fillMaxSize()) {
        Header("Читатель", vm::back)
        if (reader == null) {
            Column(Modifier.padding(24.dp)) {
                if (s.publicReaderBusy) CircularProgressIndicator(color = P.Accent)
                else {
                    T(s.publicReaderError ?: "Профиль недоступен.", 15, false, P.Muted)
                    SpacerH(12)
                    PButton(
                        "Повторить",
                        { vm.openPublicProfile(s.publicReaderId) },
                        Modifier.fillMaxWidth(),
                        secondary = true,
                    )
                }
            }
            return@Column
        }
        val p = reader.profile
        LazyColumn(
            Modifier.weight(1f),
            contentPadding = PaddingValues(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Avatar(p.initials, 72)
                    SpacerW(16)
                    Column(Modifier.weight(1f)) {
                        T(p.name, 26, true, lineHeight = 32)
                        T("@" + p.handle, 15, false, P.Muted)
                    }
                }
                if (p.bio.isNotBlank()) {
                    SpacerH(16)
                    T(p.bio, 15, false, P.Text, lineHeight = 22)
                }
                SpacerH(22)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    ProfileStat(p.reviewCount.toString(), "Рецензии", Modifier.weight(1f))
                    ProfileStat(
                        if (p.reviewCount == 0) "—" else formatRating(p.averageRating),
                        "Средняя оценка",
                        Modifier.weight(1f),
                    )
                }
                SpacerH(24)
                Section("Рецензии")
                if (p.reviewCount > reader.reviews.size) {
                    T("Последние ${reader.reviews.size}", 12, false, P.Muted)
                }
            }
            if (reader.reviews.isEmpty()) item { Empty("Пока нет опубликованных рецензий.") }
            items(reader.reviews, key = { it.id }) { review ->
                Column(
                    Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(15.dp))
                        .background(P.Surface)
                        .padding(16.dp)
                ) {
                    T(review.bookTitle, 14, true, P.Muted)
                    if (review.bookAuthor.isNotBlank()) T(review.bookAuthor, 12, false, P.Muted)
                    SpacerH(10)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        T(review.title, 18, true, modifier = Modifier.weight(1f))
                        SpacerW(8)
                        T(formatRating(review.rating), 28, true, P.Accent)
                    }
                    SpacerH(7)
                    if (review.spoilers) {
                        var reveal by rememberSaveable(review.id) { mutableStateOf(false) }
                        if (reveal) T(review.body, 15, false, P.Text, lineHeight = 22)
                        else
                            PButton(
                                "Показать спойлер",
                                { reveal = true },
                                Modifier.fillMaxWidth(),
                                secondary = true,
                            )
                    } else T(review.body, 15, false, P.Text, lineHeight = 22)
                }
            }
        }
    }
}

@Composable
fun ProfileStat(value: String, label: String, modifier: Modifier = Modifier) {
    Column(
        modifier
            .clip(RoundedCornerShape(14.dp))
            .background(P.Surface)
            .border(1.dp, P.Line, RoundedCornerShape(14.dp))
            .padding(16.dp)
    ) {
        T(value, 29, true, P.Accent, lineHeight = 36)
        T(label, 12, false, P.Muted, lineHeight = 17)
    }
}

@Composable
fun PublishedReaderLink(review: ReviewDraft, vm: PolyaViewModel) {
    if (review.authorId.isBlank()) {
        T("Читатель", 12, false, P.Muted)
        return
    }
    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .clickable { vm.openPublicProfile(review.authorId) }
            .padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Avatar(review.authorName.trim().take(2).uppercase().ifBlank { "Ч" }, 34)
        SpacerW(9)
        Column(Modifier.weight(1f)) {
            T(review.authorName.ifBlank { "Читатель" }, 14, true, maxLines = 1)
            T("@" + review.authorHandle, 12, false, P.Muted)
        }
        Glyph(R.drawable.ic_right, null, 16, P.Muted)
    }
}
