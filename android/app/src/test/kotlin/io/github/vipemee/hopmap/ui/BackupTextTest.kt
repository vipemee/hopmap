package io.github.vipemee.hopmap.ui

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.github.vipemee.hopmap.R
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** No phone can read the copy in Murena back (HB1): the texts must not promise it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class BackupTextTest {
    private fun check(says: String, never: String) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        for (id in listOf(R.string.pond_sign_in_why, R.string.tour_account_with_text)) {
            val text = context.getString(id)
            assertTrue(text, says in text)
            assertFalse(text, never in text)
        }
    }

    @Config(qualifiers = "en")
    @Test fun english() = check("a new phone cannot get it back", "survives")

    @Config(qualifiers = "fr")
    @Test fun french() = check("un nouveau téléphone ne peut pas la récupérer", "survit")
}
