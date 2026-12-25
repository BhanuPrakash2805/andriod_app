package com.aura.ai.assistant

import org.json.JSONObject
import java.util.Locale

data class WeatherData(
    val city: String,
    val tempC: Double,
    val feelsC: Double,
    val code: Int,
    val rainProbability: Int,
    val maxC: Double,
    val minC: Double,
)

object WeatherFormat {
    private val conditions = mapOf(
        0 to "clear sky", 1 to "mainly clear", 2 to "partly cloudy", 3 to "overcast",
        45 to "foggy", 48 to "foggy with frost",
        51 to "light drizzle", 53 to "drizzle", 55 to "heavy drizzle",
        56 to "freezing drizzle", 57 to "freezing drizzle",
        61 to "light rain", 63 to "rain", 65 to "heavy rain",
        66 to "freezing rain", 67 to "freezing rain",
        71 to "light snow", 73 to "snow", 75 to "heavy snow", 77 to "snow grains",
        80 to "light rain showers", 81 to "rain showers", 82 to "heavy rain showers",
        85 to "snow showers", 86 to "heavy snow showers",
        95 to "thunderstorm", 96 to "thunderstorm with hail", 99 to "thunderstorm with heavy hail",
    )

    fun condition(code: Int): String = conditions[code] ?: "unclear weather"

    fun parse(json: String, city: String): WeatherData? {
        return try {
            val root = JSONObject(json)
            val current = root.getJSONObject("current")
            val daily = root.getJSONObject("daily")
            val temp = current.getDouble("temperature_2m")
            val feels = current.optDouble("apparent_temperature", temp)
            val code = current.optInt("weather_code", -1)
            val rain = daily.optJSONArray("precipitation_probability_max")?.optDouble(0, 0.0)?.toInt() ?: 0
            val max = daily.getJSONArray("temperature_2m_max").getDouble(0)
            val min = daily.getJSONArray("temperature_2m_min").getDouble(0)
            WeatherData(city, temp, feels, code, rain.coerceIn(0, 100), max, min)
        } catch (e: Exception) {
            null
        }
    }

    fun parseGeocode(json: String): Triple<String, Double, Double>? {
        return try {
            val list = JSONObject(json).getJSONArray("results")
            if (list.length() == 0) return null
            val first = list.getJSONObject(0)
            val name = first.optString("name")
            val admin = first.optString("admin1")
            val label = if (admin.isNotBlank() && !name.equals(admin, true)) "$name, $admin" else name
            Triple(label, first.getDouble("latitude"), first.getDouble("longitude"))
        } catch (e: Exception) {
            null
        }
    }

    fun describe(d: WeatherData): String {
        val heat = if (d.code in 51..67 || d.code in 80..82 || d.code >= 95) " Rain is likely right now." else ""
        val rainLine = when {
            d.rainProbability >= 40 -> "Rain is likely today, with a ${d.rainProbability} percent chance."
            d.rainProbability >= 15 -> "There is a small chance of rain today, ${d.rainProbability} percent."
            else -> "Rain is unlikely today."
        }
        return String.format(
            Locale.US,
            "Right now in %s it is %.0f degrees Celsius, feels like %.0f, with %s.%s Today's forecast: high of %.0f and low of %.0f degrees. %s Source Open-Meteo.",
            d.city, d.tempC, d.feelsC, condition(d.code), heat, d.maxC, d.minC, rainLine,
        )
    }

    /** Extracts a city from weather questions like "weather in Vijayawada" / "temperature of Hyderabad". */
    fun cityFrom(text: String): String? {
        val cleaned = text.lowercase().replace(Regex("[?.!,]"), " ")
            .replace(Regex("\\b(what is|what s|whats|tell me|check|how is|how s|the)\b"), " ")
            .replace(Regex("\\s+"), " ").trim()
        val m = Regex("\\b(?:in|at|for|of)\\s+([a-z][a-z .]{1,28}?)(?:\\s+(?:today|now|tomorrow|right now|please))?$").find(cleaned)
        if (m != null) {
            val city = m.groupValues[1].trim()
            if (city.isNotEmpty() && city !in setOf("my area", "my city", "here", "my location", "the city", "current location", "india")) return city
        }
        return null
    }

    fun looksLikeWeather(text: String): Boolean {
        val t = text.lowercase()
        return t.contains("weather") || t.contains("temperature") || t.contains("will it rain") ||
            t.contains("is it going to rain") || t.contains("raining") || t.contains("how hot") || t.contains("how cold") ||
            t.contains("vaanam") || t.contains("varsham") || t.contains("weather report") || t.contains("forecast")
    }
}
