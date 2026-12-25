package com.aura.ai

import com.aura.ai.accessibility.ScreenQueries
import com.aura.ai.accessibility.ScreenTask
import com.aura.ai.assistant.DateTimeFacts
import com.aura.ai.assistant.DeviceCommand
import com.aura.ai.assistant.DeviceCommandParser
import com.aura.ai.assistant.NewsRss
import com.aura.ai.assistant.RatesMath
import com.aura.ai.assistant.ReminderParser
import com.aura.ai.assistant.SearchParse
import com.aura.ai.assistant.TravelMath
import com.aura.ai.assistant.TravelQuery
import com.aura.ai.assistant.TravelQueryParser
import com.aura.ai.assistant.WeatherData
import com.aura.ai.assistant.WeatherFormat
import com.aura.ai.assistant.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

/** Offline intent parsing and formatting tests (no network, no device). */
class IntentParsingTest {

    private val zone = ZoneId.of("Asia/Kolkata")
    private val now = ZonedDateTime.of(2026, 12, 24, 10, 30, 0, 0, zone) // Thursday

    @Test fun dateAndTimeFacts() {
        assertTrue(DateTimeFacts.answer("What day is today?", now)!!.contains("Thursday"))
        assertTrue(DateTimeFacts.answer("What is today's date?", now)!!.contains("24 December 2026"))
        assertTrue(DateTimeFacts.answer("What time is it?", now)!!.contains("10:30 AM"))
        assertTrue(DateTimeFacts.answer("What is tomorrow's date?", now)!!.contains("25 December 2026"))
        assertTrue(DateTimeFacts.answer("How many days until Sunday?", now)!!.contains("3 days"))
        assertTrue(DateTimeFacts.answer("How many days until Thursday?", now)!!.contains("Today"))
        // Live-data questions must not be answered as a date.
        assertNull(DateTimeFacts.answer("What is today's weather?", now))
        assertNull(DateTimeFacts.answer("What are today's news stories?", now))
        assertNull(DateTimeFacts.answer("What is today's gold price?", now))
        assertNull(DateTimeFacts.answer("What is on my calendar tomorrow?", now))
    }

    @Test fun reminderParsing() {
        val r = ReminderParser.parse("Remind me tomorrow at 9 AM to call HR", now)!!
        assertEquals(9, r.at.hour)
        assertEquals(0, r.at.minute)
        assertEquals(25, r.at.dayOfMonth)
        assertEquals("call HR", r.text)
        assertFalse(r.repeatDaily)

        val m = ReminderParser.parse("Remind me in 10 minutes to take medicine", now)!!
        assertEquals(now.plusMinutes(10), m.at)
        assertEquals("take medicine", m.text)

        val d = ReminderParser.parse("Remind me every day at 8 pm to take tablets", now)!!
        assertEquals(20, d.at.hour)
        assertTrue(d.repeatDaily)
        assertEquals("take tablets", d.text)

        val p = ReminderParser.parse("Set a reminder at 7:30 pm about dinner", now)!!
        assertEquals(19, p.at.hour)
        assertEquals(30, p.at.minute)
        assertEquals("dinner", p.text)

        assertNull(ReminderParser.parse("Remind me to call HR", now))
        assertNull(ReminderParser.parse("What is the weather?", now))
    }

    @Test fun deviceCommands() {
        assertEquals(DeviceCommand.Volume("up"), DeviceCommandParser.parse("volume up"))
        assertEquals(DeviceCommand.Volume("set", 40), DeviceCommandParser.parse("set volume to 40"))
        assertEquals(DeviceCommand.Brightness("set", 60), DeviceCommandParser.parse("set brightness to 60"))
        assertEquals(DeviceCommand.Brightness("down"), DeviceCommandParser.parse("dim the screen"))
        assertEquals(DeviceCommand.OpenSettings("wifi"), DeviceCommandParser.parse("open WiFi settings"))
        assertEquals(DeviceCommand.OpenSettings("bluetooth"), DeviceCommandParser.parse("open bluetooth settings"))
        assertEquals(DeviceCommand.SetAlarm(6, 0, "Alarm"), DeviceCommandParser.parse("set alarm for 6 am"))
        assertEquals(DeviceCommand.SetAlarm(18, 45, "Alarm"), DeviceCommandParser.parse("set alarm for 6:45 pm"))
        assertEquals(DeviceCommand.SetTimer(600, "Timer 10 minutes"), DeviceCommandParser.parse("set timer for 10 minutes"))
        assertEquals(DeviceCommand.Call("ravi"), DeviceCommandParser.parse("call Ravi"))
        assertEquals(DeviceCommand.Reply("I will call him later"), DeviceCommandParser.parse("Reply that I will call him later"))
        assertEquals(DeviceCommand.ReadLatestMessage, DeviceCommandParser.parse("read my latest message"))
        assertEquals(DeviceCommand.ReadNotifications, DeviceCommandParser.parse("read my notifications"))
        assertEquals(DeviceCommand.EmergencyHelp, DeviceCommandParser.parse("emergency"))
        assertEquals(DeviceCommand.CallEmergencyContact, DeviceCommandParser.parse("call my emergency contact"))
        assertEquals(DeviceCommand.ShareLocationEmergency, DeviceCommandParser.parse("share my location with my emergency contact"))
        assertEquals(DeviceCommand.CallNumber("108", "ambulance"), DeviceCommandParser.parse("call ambulance"))
        assertNull(DeviceCommandParser.parse("open WhatsApp"))
        assertNull(DeviceCommandParser.parse("what is the weather"))
    }

    @Test fun screenCommands() {
        assertEquals(ScreenTask.READ_SCREEN, ScreenQueries.parse("Read my screen"))
        assertEquals(ScreenTask.READ_HEADING, ScreenQueries.parse("Read the heading"))
        assertEquals(ScreenTask.NEXT_PARAGRAPH, ScreenQueries.parse("Read the next paragraph"))
        assertEquals(ScreenTask.BUTTONS, ScreenQueries.parse("What buttons are available?"))
        assertEquals(ScreenTask.OPTIONS, ScreenQueries.parse("Tell me what options I have"))
        assertEquals(ScreenTask.DESCRIBE, ScreenQueries.parse("Describe this screen"))
        assertNull(ScreenQueries.parse("open WhatsApp"))
    }

    @Test fun weatherParsingAndCityExtraction() {
        val json = """
            {"current":{"temperature_2m":28.4,"apparent_temperature":30.1,"weather_code":2},
             "daily":{"precipitation_probability_max":[55],"temperature_2m_max":[31.2],"temperature_2m_min":[21.0]}}
        """.trimIndent()
        val data = WeatherFormat.parse(json, "Vijayawada")!!
        assertEquals(55, data.rainProbability)
        val spoken = WeatherFormat.describe(data)
        assertTrue(spoken.contains("28 degrees"))
        assertTrue(spoken.contains("partly cloudy"))
        assertTrue(spoken.contains("55 percent"))
        assertTrue(spoken.contains("Open-Meteo"))
        assertEquals("vijayawada", WeatherFormat.cityFrom("what is the weather in vijayawada"))
        assertEquals("hyderabad", WeatherFormat.cityFrom("temperature of hyderabad today"))
        assertNull(WeatherFormat.cityFrom("will it rain today"))
        assertNotNull(WeatherFormat.parseGeocode("""{"results":[{"name":"Vijayawada","admin1":"Andhra Pradesh","latitude":16.5,"longitude":80.6}]}"""))
    }

    @Test fun ratesAndGoldFormatting() {
        assertEquals(RatesMath.Query.Gold, RatesMath.parse("what is the current gold price"))
        assertEquals(RatesMath.Query.Convert(100.0, "USD", "INR"), RatesMath.parse("convert 100 dollars to rupees"))
        assertEquals(RatesMath.Query.Rate("USD", "INR"), RatesMath.parse("what is the dollar exchange rate"))
        assertNull(RatesMath.parse("what is the weather"))
        assertEquals(83.25, RatesMath.rateFrom("""{"result":"success","rates":{"INR":83.25}}""", "USD", "INR")!!, 1e-9)
        assertNull(RatesMath.rateFrom("""{"result":"error"}""", "USD", "INR"))
        assertEquals(2400.0, RatesMath.goldUsdPerOunce("""{"price":2400.0}""")!!, 1e-9)
        assertNull(RatesMath.goldUsdPerOunce("not json"))
        assertTrue(RatesMath.formatConvert(100.0, "USD", "INR", 83.25).contains("8325.00"))
        assertTrue(RatesMath.formatGold(2000.0, 83.0).contains("rupees per 10 grams"))
    }

    @Test fun newsRssParsing() {
        val xml = """
            <rss><channel>
            <item><title>Tech story one - Example News</title><link>https://example.com/1</link>
              <source url="https://example.com">Example News</source></item>
            <item><title><![CDATA[Second &amp; best story]]></title><link>https://example.com/2</link></item>
            </channel></rss>
        """.trimIndent()
        val items = NewsRss.parse(xml)
        assertEquals(2, items.size)
        assertEquals("Tech story one", items[0].title)
        assertEquals("Example News", items[0].source)
        assertEquals("Second & best story", items[1].title)
        val spoken = NewsRss.spoke(items + items.map { it.copy(title = it.title + " extra") }, "Top headlines", moreAfter = true)
        assertTrue(spoken.contains("First: Tech story one"))
        assertTrue(spoken.contains("read more news"))
        assertFalse(NewsRss.spoke(items, moreAfter = false).contains("read more news"))
    }

    @Test fun searchParsing() {
        val html = """
            <a class="result__a" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fexample.com%2Fpage%3Fx%3D1">Example &amp; result</a>
            <a class="result__snippet">A <b>useful</b> snippet.</a>
        """.trimIndent()
        val hits = SearchParse.parseDuckDuckGo(html)
        assertEquals(1, hits.size)
        assertEquals("Example & result", hits[0].title)
        assertEquals("https://example.com/page?x=1", hits[0].url)
        assertEquals("example.com", hits[0].source)
        assertEquals("A useful snippet.", hits[0].snippet)
        assertTrue(SearchParse.looksLikeGeneralQuestion("Who is the Chief Minister of Andhra Pradesh?"))
        assertFalse(SearchParse.looksLikeGeneralQuestion("open WhatsApp"))
        assertNull(SearchParse.medicalLegalFinancial("what is photosynthesis"))
        assertTrue(SearchParse.medicalLegalFinancial("what is the dose of this medicine")!!.contains("not medical advice"))
        assertTrue(SearchParse.parseWikipediaSummary("""{"extract":"A short answer.","title":"Topic","type":"standard"}""") != null)
        assertNull(SearchParse.parseWikipediaSummary("""{"extract":"x","type":"disambiguation"}"""))
    }

    @Test fun travelParsingAndMath() {
        assertEquals(TravelQuery.Between("hyderabad", "vijayawada", null), TravelQueryParser.parse("how far is vijayawada from hyderabad"))
        assertEquals(TravelQuery.FromHere("airport", "car"), TravelQueryParser.parse("how far is the airport from here by car"))
        assertEquals(TravelQuery.FollowUp("car"), TravelQueryParser.parse("how long will it take by car"))
        assertEquals(TravelQuery.Compare, TravelQueryParser.parse("compare bus and train"))
        assertEquals(TravelQuery.TrafficRoute, TravelQueryParser.parse("which route has less traffic"))
        assertEquals(TravelQuery.Nearby("hospital"), TravelQueryParser.parse("find the nearest hospital"))
        assertEquals(TravelQuery.Nearby("fuel"), TravelQueryParser.parse("find a petrol station nearby"))
        assertEquals(TravelQuery.FromHere("destination", null), TravelQueryParser.parse("how far am I from my destination"))
        assertNull(TravelQueryParser.parse("what is the weather"))

        val hyd = Place("Hyderabad", 17.385, 78.4867)
        val vja = Place("Vijayawada", 16.5062, 80.6480)
        val km = TravelMath.haversineKm(hyd, vja)
        assertTrue("km=$km", km in 240.0..260.0)
        assertEquals("275 kilometres", TravelMath.formatKm(275_400.0))
        assertEquals("1 kilometre", TravelMath.formatKm(1000.0))
        assertEquals("1.5 kilometres", TravelMath.formatKm(1500.0))
        assertEquals("1 hour 30 minutes", TravelMath.formatDuration(5400.0))
        assertEquals("45 minutes", TravelMath.formatDuration(2700.0))
        val osrm = """{"code":"Ok","routes":[{"distance":275000.0,"duration":15000.0,"summary":"NH16"}]}"""
        assertEquals(275000.0, TravelMath.parseOsrm(osrm)[0].distanceMeters, 1e-9)
        assertTrue(TravelMath.parseOsrm("""{"code":"NoRoute"}""").isEmpty())
        val google = """{"status":"OK","routes":[{"summary":"NH16","legs":[{"distance":{"value":270000},"duration":{"value":14400},"duration_in_traffic":{"value":16200}}]}]}"""
        val g = TravelMath.parseGoogleDirections(google)[0]
        assertEquals(270000.0, g.distanceMeters, 1e-9)
        assertEquals(16200.0, g.trafficDurationSeconds!!, 1e-9)
    }
}
