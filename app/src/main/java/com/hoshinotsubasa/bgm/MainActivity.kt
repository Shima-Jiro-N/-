package com.hoshinotsubasa.bgm

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.hoshinotsubasa.bgm.ui.AppRootScreen
import com.hoshinotsubasa.bgm.ui.theme.HoshinoBgmTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            HoshinoBgmTheme {
                AppRootScreen()
            }
        }
    }
}
