package com.polya.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.polya.app.data.LocalRepository
import com.polya.app.data.Screen
import com.polya.app.ui.*
import com.polya.app.ui.screens.*
import com.polya.app.ui.theme.*

class MainActivity:ComponentActivity(){
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent{
            PolyaTheme{
                val vm:PolyaViewModel=viewModel(factory=remember{PolyaViewModel.factory{LocalRepository(applicationContext)}})
                val s by vm.state.collectAsStateWithLifecycle()
                val snackbar=remember{SnackbarHostState()}
                val holder=rememberSaveableStateHolder()
                val reading=s.screen in setOf(Screen.READER,Screen.PDF_READER)
                val palette=readerPalette(s.local.reader.theme)
                val light=(reading&&palette.light)||s.screen==Screen.WORD_DETAIL
                SideEffect{
                    WindowCompat.getInsetsController(window,window.decorView).apply{
                        isAppearanceLightStatusBars=light
                        isAppearanceLightNavigationBars=light
                    }
                }
                BackHandler(enabled=s.screen!=Screen.HOME||s.word!=null){vm.back()}
                LaunchedEffect(s.message){
                    s.message?.let{snackbar.showSnackbar(it);if(vm.state.value.message==it)vm.dismissNote()}
                }
                Box(Modifier.fillMaxSize().background(if(reading)palette.bg else if(light)P.Paper else P.Bg)
                    .statusBarsPadding().navigationBarsPadding().imePadding()){
                    if(!s.ready)Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center){CircularProgressIndicator(color=P.Accent,modifier=Modifier.size(30.dp))}
                    else holder.SaveableStateProvider(s.screen.name){
                        when(s.screen){
                            Screen.HOME -> Home(s,vm)
                            Screen.SEARCH -> Search(s,vm)
                            Screen.REVIEWS -> Reviews(s,vm)
                            Screen.LIBRARY -> Library(s,vm)
                            Screen.DETAIL -> Detail(s,vm)
                            Screen.EDITOR -> Editor(s,vm)
                            Screen.READER -> Reader(s,vm)
                            Screen.WORDS -> Words(s,vm)
                            Screen.WORD_DETAIL -> SavedWordDetail(s,vm)
                            Screen.PROFILE -> Profile(s,vm)
                            Screen.DRAFTS -> Drafts(s,vm)
                            Screen.SETTINGS -> Settings(s,vm)
                            Screen.PDF_READER -> PdfReader(s,vm)
                            Screen.ACCOUNT -> AccountScreen(s,vm)
                        }
                    }
                    SnackbarHost(snackbar,Modifier.align(Alignment.BottomCenter).padding(12.dp))
                    if(s.busy)Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha=.20f)),contentAlignment=Alignment.Center){
                        CircularProgressIndicator(color=P.Accent,modifier=Modifier.size(32.dp))
                    }
                }
            }
        }
    }
}
