package de.kontoklar.app

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate

@RunWith(AndroidJUnit4::class)
class DateFieldTest {
    @get:Rule val compose = createComposeRule()

    /** The date used to be typed by hand, so stored years can lie outside the calendar. */
    @Test fun mistypedYearCanBeCorrected() {
        var date = "0206-12-24"
        compose.setContent { DateField(date, { date = it }, "Datum") }

        compose.onNodeWithText("Datum").performClick()
        compose.onNodeWithText("Übernehmen").performClick()

        assertEquals(LocalDate.now().toString(), date)
    }
}
