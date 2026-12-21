package app.scelesync.ui

import app.scelesync.R
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Test

class HomeGreetingTest {
    @Test
    fun greetingChangesAtLocalMorningNoonAndEvening() {
        assertEquals(R.string.home_good_evening, homeGreeting(LocalTime.of(4, 59)))
        assertEquals(R.string.home_good_morning, homeGreeting(LocalTime.of(5, 0)))
        assertEquals(R.string.home_good_morning, homeGreeting(LocalTime.of(11, 59)))
        assertEquals(R.string.home_good_afternoon, homeGreeting(LocalTime.NOON))
        assertEquals(R.string.home_good_afternoon, homeGreeting(LocalTime.of(17, 59)))
        assertEquals(R.string.home_good_evening, homeGreeting(LocalTime.of(18, 0)))
        assertEquals(R.string.home_good_evening, homeGreeting(LocalTime.of(23, 3)))
    }
}
