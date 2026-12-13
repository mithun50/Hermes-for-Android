package io.github.mithun50.hermes

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import io.github.mithun50.hermes.ui.HermesNav
import io.github.mithun50.hermes.ui.theme.HermesTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as HermesApp
        setContent {
            HermesTheme {
                HermesNav(app)
            }
        }
    }
}
