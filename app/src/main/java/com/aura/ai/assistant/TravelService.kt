package com.aura.ai.assistant

import kotlinx.coroutines.delay
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Maps/places/routes. Uses Google Maps Platform only when the user saved a Maps API key in
 * Settings; otherwise OpenStreetMap Nominatim/Overpass and OSRM/FOSSGIS (no live traffic, no
 * toll or opening-hours claims). Straight-line distance is computed locally (Haversine).
 */
class TravelService(private val mapsKeyProvider: () -> String) {
    private val cache = ConcurrentHashMap<String, Place>()
    private val lastNominatim = AtomicLong(0)

    suspend fun geocode(name: String, homeCity: String? = null): Place? {
        val q = name.trim()
        if (q.isEmpty()) return null
        cache[q.lowercase()]?.let { return it }
        val key = mapsKeyProvider().trim()
        val query = if ((q.equals("airport", true) || q.contains("airport", true)) &&
            !homeCity.isNullOrBlank() && !q.contains(homeCity, true)
        ) "$q $homeCity" else q
        val place = if (key.isNotBlank()) googleGeocode(query, key) else nominatim(query)
        if (place != null) cache[q.lowercase()] = place
        return place
    }

    private suspend fun nominatim(query: String): Place? {
        val wait = 1100 - (System.currentTimeMillis() - lastNominatim.get())
        if (wait > 0) delay(wait)
        lastNominatim.set(System.currentTimeMillis())
        val url = "https://nominatim.openstreetmap.org/search?format=json&limit=1&q=${Web.encode(query)}"
        val json = Web.get(url, mapOf("User-Agent" to "AuraAI/3.0 (personal Android assistant)")) ?: return null
        return TravelMath.parseNominatim(json)
    }

    private suspend fun googleGeocode(query: String, key: String): Place? {
        val url = "https://maps.googleapis.com/maps/api/geocode/json?address=${Web.encode(query)}&key=$key"
        val json = Web.get(url) ?: return null
        return TravelMath.parseGoogleGeocode(json)
    }

    /** Driving routes (Google Directions with traffic if key present, else OSRM) or walking. */
    suspend fun routes(from: Place, to: Place, mode: String): List<RouteLeg> {
        if (mode == "walk") {
            val url = "https://routing.openstreetmap.de/routed-foot/route/v1/foot/" +
                "${from.lon},${from.lat};${to.lon},${to.lat}?overview=false"
            return Web.get(url)?.let(TravelMath::parseOsrm) ?: emptyList()
        }
        val key = mapsKeyProvider().trim()
        if (key.isNotBlank()) {
            val url = "https://maps.googleapis.com/maps/api/directions/json?origin=${from.lat},${from.lon}" +
                "&destination=${to.lat},${to.lon}&mode=driving&departure_time=now&alternatives=true" +
                "&traffic_model=best_guess&key=$key"
            val legs = Web.get(url)?.let(TravelMath::parseGoogleDirections) ?: emptyList()
            if (legs.isNotEmpty()) return legs
        }
        val url = "https://router.project-osrm.org/route/v1/driving/${from.lon},${from.lat};${to.lon},${to.lat}?overview=false&alternatives=3"
        return Web.get(url)?.let(TravelMath::parseOsrm) ?: emptyList()
    }

    /** Nearby places around [origin]. Returns name and straight-line km, sorted nearest first. */
    suspend fun nearby(origin: Place, category: String): List<Pair<String, Double>> {
        val key = mapsKeyProvider().trim()
        if (key.isNotBlank()) {
            val type = googleType(category)
            val body = "{\"includedTypes\":[\"$type\"],\"maxResultCount\":6,\"locationRestriction\":{\"circle\":" +
                "{\"center\":{\"latitude\":${origin.lat},\"longitude\":${origin.lon}},\"radius\":5000.0}}}"
            val json = Web.postJson(
                "https://places.googleapis.com/v1/places:searchNearby", body,
                mapOf("X-Goog-Api-Key" to key, "X-Goog-FieldMask" to "places.displayName,places.location"),
            )
            val places = if (json != null) TravelMath.parseGooglePlaces(json, origin) else emptyList()
            if (places.isNotEmpty()) return places.take(5)
        }
        val (k, v) = overpassTag(category)
        val query = "[out:json][timeout:12];node[\"$k\"=\"$v\"](around:4000,${origin.lat},${origin.lon});out 12;"
        val json = Web.get("https://overpass-api.de/api/interpreter?data=${Web.encode(query)}")
        return if (json != null) TravelMath.parseOverpass(json, origin).take(5) else emptyList()
    }

    private fun googleType(category: String): String = when (category) {
        "hospital" -> "hospital"
        "fuel" -> "gas_station"
        "railway_station" -> "train_station"
        "bus_stop" -> "bus_station"
        "pharmacy" -> "pharmacy"
        "atm" -> "atm"
        "police" -> "police_station"
        "restaurant" -> "restaurant"
        "hotel" -> "lodging"
        "bank" -> "bank"
        "supermarket" -> "supermarket"
        "charging_station" -> "electric_vehicle_charging_station"
        else -> "hospital"
    }

    private fun overpassTag(category: String): Pair<String, String> = when (category) {
        "hospital" -> "amenity" to "hospital"
        "fuel" -> "amenity" to "fuel"
        "railway_station" -> "railway" to "station"
        "bus_stop" -> "highway" to "bus_stop"
        "pharmacy" -> "amenity" to "pharmacy"
        "atm" -> "amenity" to "atm"
        "police" -> "amenity" to "police"
        "restaurant" -> "amenity" to "restaurant"
        "hotel" -> "tourism" to "hotel"
        "bank" -> "amenity" to "bank"
        "supermarket" -> "shop" to "supermarket"
        "charging_station" -> "amenity" to "charging_station"
        else -> "amenity" to "hospital"
    }
}
