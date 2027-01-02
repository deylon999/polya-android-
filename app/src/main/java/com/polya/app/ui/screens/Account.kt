package com.polya.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.polya.app.ui.*
import com.polya.app.ui.theme.P

@Composable
fun AccountScreen(s: AppState, vm: PolyaViewModel) {
    var endpoint by rememberSaveable { mutableStateOf(s.dictionarySettings.endpoint) }
    var email by rememberSaveable { mutableStateOf("") }
    // Never put passwords in saved-instance state.
    var password by remember { mutableStateOf("") }
    var register by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        Header("Аккаунт", vm::back)
        Column(Modifier.verticalScroll(rememberScrollState()).padding(24.dp)) {
            if (s.dictionarySettings.accountId.isNotBlank()) {
                T(s.dictionarySettings.email, 23, true)
                SpacerH(8)
                T("Аккаунт подключён", 14, false, P.Accent)
                SpacerH(20)
                PButton(
                    "Выйти",
                    { vm.logout() },
                    Modifier.fillMaxWidth(),
                    secondary = true,
                    enabled = !s.savingDictionarySettings && !s.reviewBusy,
                )
            } else {
                Tabs(listOf("Войти", "Регистрация"), if (register) 1 else 0, { register = it == 1 })
                SpacerH(22)
                T("Адрес сервера", 14, true)
                SpacerH(8)
                InputField(endpoint, { endpoint = it }, "https://...", maxLength = 300)
                SpacerH(15)
                T("Email", 14, true)
                SpacerH(8)
                InputField(email, { email = it }, "name@example.com", maxLength = 254)
                SpacerH(15)
                T("Пароль", 14, true)
                SpacerH(8)
                BasicTextField(
                    password,
                    { password = it.take(256) },
                    Modifier.fillMaxWidth()
                        .height(50.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(P.Surface)
                        .padding(14.dp),
                    textStyle = TextStyle(color = P.Text, fontFamily = P.FontUI, fontSize = 15.sp),
                    cursorBrush = SolidColor(P.Accent),
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    decorationBox = { inner ->
                        Box {
                            if (password.isEmpty()) T("Не менее 10 символов", 15, false, P.Muted)
                            inner()
                        }
                    },
                )
                SpacerH(24)
                PButton(
                    if (s.savingDictionarySettings) "Подключаем…"
                    else if (register) "Создать аккаунт" else "Войти",
                    {
                        vm.authenticate(endpoint, email, password, register)
                        password = ""
                    },
                    Modifier.fillMaxWidth(),
                    enabled = !s.savingDictionarySettings,
                )
            }
            SpacerH(18)
            T(
                "Рецензии привязаны к аккаунту. Книги, словарь и прогресс пока хранятся на устройстве.",
                13,
                false,
                P.Muted,
                lineHeight = 20,
            )
        }
    }
}
