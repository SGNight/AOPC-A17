package com.aopc.help

/*
 * The app's front door.
 *
 * The activity is the composition root and does two things: it applies the theme, and
 * it hands the tree to HelpApp.kt. It reads no Material token of its own -- the tree
 * below it draws from the theme that is applied here.
 */

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            AopcHelpTheme {
                HelpApp()
            }
        }
    }
}
