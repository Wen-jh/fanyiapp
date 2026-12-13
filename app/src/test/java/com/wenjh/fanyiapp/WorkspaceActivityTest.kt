package com.wenjh.fanyiapp

import android.os.Looper
import android.view.View
import android.widget.EditText
import android.widget.TextView
import com.google.android.material.bottomnavigation.BottomNavigationView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "zh-rCN-w360dp-h800dp")
class WorkspaceActivityTest {
    @Test fun clearingRecognizedTextKeepsPhotoForAnotherAttempt() {
        val photo = android.graphics.Bitmap.createBitmap(4, 4, android.graphics.Bitmap.Config.ARGB_8888)
        val cleared = Panel(input = "おはよう", output = "早上好", photo = photo).clearInput()
        assertSame(photo, cleared.photo)
        assertEquals("", cleared.input)
        assertEquals("", cleared.output)
    }

    @Test fun navigationPreservesDraftAndUsesOneLanguagePair() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val app = controller.get()
        try {
            fun idle() { shadowOf(Looper.getMainLooper()).idle() }
            fun view(id: Int): View = app.findViewById(id)
            val nav = app.findViewById<BottomNavigationView>(R.id.navigation)
            val input = app.findViewById<EditText>(R.id.input)
            idle()
            input.setText("おはよう")
            idle()
            assertTrue(view(R.id.translate).isEnabled)
            view(R.id.swap).performClick()
            idle()
            assertEquals("日语", app.findViewById<TextView>(R.id.target).text.toString())
            nav.selectedItemId = R.id.nav_photo
            idle()
            assertTrue(view(R.id.camera).isShown)
            assertEquals("", input.text.toString())
            nav.selectedItemId = R.id.nav_document
            idle()
            assertTrue(view(R.id.pickFile).isShown)
            assertEquals("日语", app.findViewById<TextView>(R.id.target).text.toString())
            nav.selectedItemId = R.id.nav_subtitles
            idle()
            assertTrue(view(R.id.start).isShown)
            assertFalse(view(R.id.languages).isShown)
            nav.selectedItemId = R.id.nav_text
            idle()
            assertEquals("おはよう", input.text.toString())
            view(R.id.clear).performClick()
            idle()
            assertFalse(view(R.id.translate).isEnabled)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    @Config(sdk = [34], qualifiers = "zh-rCN-w320dp-h640dp-night")
    fun nightModeRecreationPreservesDraft() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            shadowOf(Looper.getMainLooper()).idle()
            controller.get().findViewById<EditText>(R.id.input).setText("再见")
            controller.recreate()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("再见", controller.get().findViewById<EditText>(R.id.input).text.toString())
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
