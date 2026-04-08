package com.seedcarrier

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.fragment.app.FragmentActivity
import com.seedcarrier.navigation.NavGraph
import com.seedcarrier.ui.theme.SeedCarrierTheme

class MainActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            SeedCarrierTheme {
                NavGraph()
            }
        }
    }
}
