package com.hebi.quickcut

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import com.hebi.quickcut.ui.QuickCutApp
import com.hebi.quickcut.ui.QuickCutTheme
import com.hebi.quickcut.update.LocalQuickCutPlayUpdates
import com.hebi.quickcut.update.QuickCutPlayUpdates

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val playUpdates = QuickCutPlayUpdates(this)
        lifecycle.addObserver(playUpdates)
        setContent {
            CompositionLocalProvider(LocalQuickCutPlayUpdates provides playUpdates) {
                QuickCutTheme {
                    QuickCutApp()
                }
            }
        }
    }
}
