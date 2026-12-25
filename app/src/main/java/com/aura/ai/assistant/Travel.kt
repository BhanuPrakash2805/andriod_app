package com.aura.ai.assistant

import org.json.JSONObject
import java.util.Locale
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt

data class Place(val name: String, val lat: Double, val lon: Double)

data class RouteLeg(
    val distanceMeters: Double,
    val durationSeconds: Double,
    val summary: String = "",
    val trafficDurationSeconds: Double? = null,
)

sealed interface TravelQuery {
    data class Between(val from: String, val to: String, val mode: String? = null) : TravelQuery
    data class FromHere(val to: String, val mode: String? = null) : TravelQuery
    data class Nearby(val category: String) : TravelQuery
    data class FollowUp(val mode: String?) : TravelQuery
    data object Compare : TravelQuery
    data object TrafficRoute : TravelQuery
}

object TravelMath {
    fun haversineKm(a: Place, b: Place): Double {
        val r = 6371.0088
        val dLat = Math.toRadians(b.lat - a.lat)
        val dLon = Math.toRadians(b.lon - a.lon)
        val lat1 = Math.toRadians(a.lat)
        val lat2 = Math.toRadians(b.lat)
        val h = sin(dLat / 2) * sin(dLat / 2) + cos(lat1) * cos(lat2) * sin(dLon / 2) * sin(dLon / 2)
        return 2 * r * asin(sqrt(h.coerceIn(0.0, 1.0)))
    }

    fun parseNominatim(json: String): Place? = try {
        val arr = org.json.JSONArray(json)
        if (arr.length() == 0) null else {
            val o = arr.getJSONObject(0)
            Place(o.optString("display_name").substringBefore(","), o.getDouble("lat"), o.getDouble("lon"))
        }
    } catch (e: Exception) { null }

    fun parseGoogleGeocode(json: String): Place? = try {
        val results = JSONObject(json).getJSONArray("results")
        if (results.length() == 0) null else {
            val r = results.getJSONObject(0)
            val loc = r.getJSONObject("geometry").getJSONObject("location")
            Place(r.optString("formatted_address"), loc.getDouble("lat"), loc.getDouble("lng"))
        }
    } catch (e: Exception) { null }

    fun parseOsrm(json: String): List<RouteLeg> = try {
        val root = JSONObject(json)
        if (root.optString("code") != "Ok") emptyList() else {
            val routes = root.getJSONArray("routes")
            (0 until routes.length()).map { i ->
                val r = routes.getJSONObject(i)
                RouteLeg(r.getDouble("distance"), r.getDouble("duration"), r.optString("summary"))
            }
        }
    } catch (e: Exception) { emptyList() }

    fun parseGoogleDirections(json: String): List<RouteLeg> = try {
        val root = JSONObject(json)
        if (root.optString("status") != "OK") emptyList() else {
            val routes = root.getJSONArray("routes")
            (0 until routes.length()).map { i ->
                val r = routes.getJSONObject(i)
                val leg = r.getJSONArray("legs").getJSONObject(0)
                val traffic = if (leg.has("duration_in_traffic")) leg.getJSONObject("duration_in_traffic").getDouble("value") else null
                RouteLeg(leg.getJSONObject("distance").getDouble("value"), leg.getJSONObject("duration").getDouble("value"), r.optString("summary"), traffic)
            }
        }
    } catch (e: Exception) { emptyList() }

    fun parseOverpass(json: String, origin: Place): List<Pair<String, Double>> = try {
        val elements = JSONObject(json).getJSONArray("elements")
        (0 until elements.length()).mapNotNull { i ->
            val e = elements.getJSONObject(i)
            val name = e.optJSONObject("tags")?.optString("name").orEmpty()
            if (name.isBlank() || !e.has("lat") || !e.has("lon")) return@mapNotNull null
            val p = Place(name, e.getDouble("lat"), e.getDouble("lon"))
            name to haversineKm(origin, p)
        }.sortedBy { it.second }.distinctBy { it.first.lowercase() }
    } catch (e: Exception) { emptyList() }

    fun parseGooglePlaces(json: String, origin: Place): List<Pair<String, Double>> = try {
        val places = JSONObject(json).getJSONArray("places")
        (0 until places.length()).mapNotNull { i ->
            val p = places.getJSONObject(i)
            val loc = p.optJSONObject("location") ?: return@mapNotNull null
            val name = p.optJSONObject("displayName")?.optString("text").orEmpty()
            if (name.isBlank()) return@mapNotNull null
            name to haversineKm(origin, Place(name, loc.getDouble("latitude"), loc.getDouble("longitude")))
        }.sortedBy { it.second }
    } catch (e: Exception) { emptyList() }

    fun formatKm(meters: Double): String {
        val km = meters / 1000.0
        val rounded = km.roundToLong()
        return when {
            km >= 10.0 -> "$rounded kilometres"
            kotlin.math.abs(km - rounded) < 0.05 -> "$rounded ${if (rounded == 1L) "kilometre" else "kilometres"}"
            else -> String.format(Locale.US, "%.1f kilometres", km)
        }
    }

    fun formatDuration(seconds: Double): String {
        val totalMin = (seconds / 60.0).roundToLong().coerceAtLeast(1)
        val h = totalMin / 60
        val m = totalMin % 60
        return when {
            h > 0 && m > 0 -> "$h ${if (h == 1L) "hour" else "hours"} $m minutes"
            h > 0 -> "$h ${if (h == 1L) "hour" else "hours"}"
            else -> "$totalMin minutes"
        }
    }

    fun minutes(seconds: Double): Long = (seconds / 60.0).roundToLong()
}

object TravelQueryParser {
    private val categories = mapOf(
        "hospital" to "hospital", "hospitals" to "hospital", "clinic" to "hospital", "doctor" to "hospital",
        "petrol station" to "fuel", "petrol pump" to "fuel", "petrol bunk" to "fuel", "petrol" to "fuel",
        "fuel" to "fuel", "gas station" to "fuel",
        "railway station" to "railway_station", "train station" to "railway_station", "station" to "railway_station",
        "bus stop" to "bus_stop", "bus station" to "bus_stop",
        "pharmacy" to "pharmacy", "medical shop" to "pharmacy", "medicine shop" to "pharmacy",
        "atm" to "atm", "police station" to "police", "police" to "police",
        "restaurant" to "restaurant", "hotel" to "hotel", "bank" to "bank", "supermarket" to "supermarket",
        "ev charging" to "charging_station", "charging station" to "charging_station", "charging point" to "charging_station",
    )

    fun categoryOf(text: String): String? = categories.entries
        .filter { text.contains(it.key) }.maxByOrNull { it.key.length }?.value

    fun parse(raw: String): TravelQuery? {
        val t = raw.lowercase().replace(Regex("[?,!]"), " ").replace(Regex("\\s+"), " ").trim()
        if (t.isEmpty()) return null

        if (t.contains("compare") && (t.contains("bus") || t.contains("train") || t.contains("car") || t.contains("drive"))) {
            return TravelQuery.Compare
        }
        if ((t.contains("route") || t.contains("way")) && (t.contains("less traffic") || t.contains("less congest") || t.contains("fastest") || t.contains("best route"))) {
            return TravelQuery.TrafficRoute
        }
        if (Regex("\\bhow long\\b|\\bhow much time\\b|\\btime to reach\\b|\\bhow many hours\\b").containsMatchIn(t) &&
            !t.contains(" from ") && !t.contains(" to ") && Regex("\\b(by car|by bus|by train|by walk|walking|by bike|drive)\\b").containsMatchIn(t)
        ) {
            val mode = modeOf(t)
            return TravelQuery.FollowUp(mode)
        }

        // Nearest / nearby places.
        if (t.contains("nearest") || t.contains("nearby") || t.contains("closest") || t.contains("close by")) {
            val category = categoryOf(t)
            if (category != null) return TravelQuery.Nearby(category)
        }
        if ((t.contains("find") || t.contains("where is") || t.contains("where s")) && categoryOf(t) != null && !t.contains(" from ")) {
            return TravelQuery.Nearby(categoryOf(t)!!)
        }

        // "how far am I from X" / "distance to X from here"
        Regex("\\b(?:how far am i|distance) (?:away )?from (?:here|my location|my current location)\\b").find(t)?.let { return null }
        Regex("\\bhow far am i from (.+)$").find(t)?.let { m ->
            val place = cleanPlace(m.groupValues[1])
            return TravelQuery.FromHere(if (place.contains("my destination") || place == "destination") "destination" else place)
        }
        Regex("\\bhow far is (.+?) from here\\b").find(t)?.let { return TravelQuery.FromHere(cleanPlace(it.groupValues[1]), modeOf(t)) }
        Regex("\\bhow do i (?:go|get) to (.+)$").find(t)?.let { return TravelQuery.FromHere(cleanPlace(it.groupValues[1]), modeOf(t)) }

        // "how far is X from Y"
        Regex("\\bhow far is (.+?) from (.+)$").find(t)?.let { m ->
            return TravelQuery.Between(cleanPlace(m.groupValues[2]), cleanPlace(m.groupValues[1]), modeOf(t))
        }
        // "distance from X to Y" / "distance between X and Y"
        Regex("\\b(?:road |driving |walking )?distance (?:from|between) (.+?) (?:to|and) (.+)$").find(t)?.let { m ->
            return TravelQuery.Between(cleanPlace(m.groupValues[1]), cleanPlace(m.groupValues[2]), modeOf(t))
        }
        // "how long from X to Y" / "how long does it take from X to Y by car"
        Regex("\\bhow long (?:does it take |will it take |to go )?(?:to go )?from (.+?) to (.+)$").find(t)?.let { m ->
            return TravelQuery.Between(cleanPlace(m.groupValues[1]), cleanPlace(m.groupValues[2]), modeOf(t))
        }
        // "how long does it take to go to X" / "travel time to X"
        Regex("\\b(?:how long (?:does it take|will it take) to (?:go |reach |travel )?to|travel time to|time to reach) (.+)$").find(t)?.let { m ->
            return TravelQuery.FromHere(cleanPlace(m.groupValues[1]), modeOf(t))
        }
        return null
    }

    private fun cleanPlace(s: String): String =
        s.trim().replace(Regex("\\b(by car|by bus|by train|by walk|walking|by bike|today|now|please|right now)\\b"), " ")
            .replace(Regex("^(?:the|a|an) "), "")
            .replace(Regex("\\s+"), " ").trim()

    private fun modeOf(t: String): String? = when {
        t.contains("walk") -> "walk"
        t.contains("car") || t.contains("drive") || t.contains("driving") || t.contains("bike") || t.contains("cab") || t.contains("taxi") -> "car"
        t.contains("bus") -> "bus"
        t.contains("train") -> "train"
        else -> null
    }
}
