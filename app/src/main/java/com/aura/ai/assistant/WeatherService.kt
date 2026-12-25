package com.aura.ai.assistant

/** Open-Meteo weather (no API key). Geocoding and forecast are separate calls. */
class WeatherService {
    suspend fun resolveCity(city: String): Triple<String, Double, Double>? {
        val url = "https://geocoding-api.open-meteo.com/v1/search?name=${Web.encode(city)}&count=1&language=en&format=json"
        val json = Web.get(url) ?: return null
        return WeatherFormat.parseGeocode(json)
    }

    suspend fun forecast(lat: Double, lon: Double, city: String): WeatherData? {
        val url = "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon" +
            "&current=temperature_2m,apparent_temperature,weather_code" +
            "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max" +
            "&timezone=auto&forecast_days=1"
        val json = Web.get(url) ?: return null
        return WeatherFormat.parse(json, city)
    }
}
