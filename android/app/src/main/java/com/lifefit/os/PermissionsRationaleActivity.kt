package com.lifefit.os

import android.os.Bundle
import android.widget.TextView
import androidx.activity.ComponentActivity

class PermissionsRationaleActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val text = TextView(this).apply {
            text = """
                LifeFit Health Bridge reads only the selected Health Connect measurements.
                A local audit sends nothing over the internet. Pairing and Sync Now send selected records to your private Training & Nutrition platform over HTTPS for your own health reviews. No workout records are imported from Health Connect.
                Background sync and older history are optional and depend on Android's permissions. No Health Connect data is changed or deleted. You can pause, unpair or revoke permissions at any time. Existing records remain preserved.
            """.trimIndent()

            textSize = 18f
            setPadding(40, 60, 40, 40)
        }

        setContentView(text)
    }
}