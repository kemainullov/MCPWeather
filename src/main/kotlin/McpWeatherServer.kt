import kotlinx.serialization.json.*
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse

/**
 * MCP сервер с инструментом для получения погоды
 * Использует Open-Meteo API (бесплатный, без регистрации)
 */

class McpWeatherServer {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val httpClient = HttpClient.newHttpClient()

    private val weatherTool = buildJsonObject {
        put("name", "get_weather")
        put("description", "Получить текущую погоду по координатам. Возвращает температуру и скорость ветра.")
        putJsonObject("inputSchema") {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("latitude") {
                    put("type", "number")
                    put("description", "Широта (например: 55.75 для Москвы, 59.93 для Санкт-Петербурга)")
                }
                putJsonObject("longitude") {
                    put("type", "number")
                    put("description", "Долгота (например: 37.62 для Москвы, 30.31 для Санкт-Петербурга)")
                }
            }
            putJsonArray("required") {
                add("latitude")
                add("longitude")
            }
        }
    }

    fun run() {
        val reader = System.`in`.bufferedReader()
        val writer = System.out.bufferedWriter()

        while (true) {
            val line = reader.readLine() ?: break

            try {
                val request = json.decodeFromString<JsonObject>(line)
                val method = request["method"]?.jsonPrimitive?.content
                val id = request["id"]

                val response = when (method) {
                    "initialize" -> handleInitialize(id)
                    "notifications/initialized" -> null
                    "tools/list" -> handleToolsList(id)
                    "tools/call" -> handleToolsCall(id, request["params"]?.jsonObject)
                    else -> buildErrorResponse(id, -32601, "Method not found: $method")
                }

                if (response != null) {
                    writer.write(json.encodeToString(JsonObject.serializer(), response))
                    writer.newLine()
                    writer.flush()
                }
            } catch (e: Exception) {
                val errorResponse = buildErrorResponse(null, -32700, "Parse error: ${e.message}")
                writer.write(json.encodeToString(JsonObject.serializer(), errorResponse))
                writer.newLine()
                writer.flush()
            }
        }
    }

    private fun handleInitialize(id: JsonElement?): JsonObject {
        return buildJsonObject {
            put("jsonrpc", "2.0")
            id?.let { put("id", it) }
            putJsonObject("result") {
                put("protocolVersion", "2024-11-05")
                putJsonObject("capabilities") {
                    putJsonObject("tools") {}
                }
                putJsonObject("serverInfo") {
                    put("name", "weather-mcp-server")
                    put("version", "1.0.0")
                }
            }
        }
    }

    private fun handleToolsList(id: JsonElement?): JsonObject {
        return buildJsonObject {
            put("jsonrpc", "2.0")
            id?.let { put("id", it) }
            putJsonObject("result") {
                putJsonArray("tools") {
                    add(weatherTool)
                }
            }
        }
    }

    private fun handleToolsCall(id: JsonElement?, params: JsonObject?): JsonObject {
        val toolName = params?.get("name")?.jsonPrimitive?.content
        val arguments = params?.get("arguments")?.jsonObject

        val (content, isError) = when (toolName) {
            "get_weather" -> callWeatherApi(arguments)
            else -> "Unknown tool: $toolName" to true
        }

        return buildJsonObject {
            put("jsonrpc", "2.0")
            id?.let { put("id", it) }
            putJsonObject("result") {
                putJsonArray("content") {
                    addJsonObject {
                        put("type", "text")
                        put("text", content)
                    }
                }
                if (isError) {
                    put("isError", true)
                }
            }
        }
    }

    private fun callWeatherApi(arguments: JsonObject?): Pair<String, Boolean> {
        try {
            val latitude = arguments?.get("latitude")?.jsonPrimitive?.double
                ?: return "Missing required parameter: latitude" to true

            val longitude = arguments?.get("longitude")?.jsonPrimitive?.double
                ?: return "Missing required parameter: longitude" to true

            val url = "https://api.open-meteo.com/v1/forecast?" +
                "latitude=$latitude&longitude=$longitude&current=temperature_2m,wind_speed_10m"

            val request = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .GET()
                .build()

            val response = httpClient.send(request, HttpResponse.BodyHandlers.ofString())

            if (response.statusCode() != 200) {
                return "API error: HTTP ${response.statusCode()}" to true
            }

            val apiResponse = json.decodeFromString<JsonObject>(response.body())
            val current = apiResponse["current"]?.jsonObject

            val temperature = current?.get("temperature_2m")?.jsonPrimitive?.double
            val windSpeed = current?.get("wind_speed_10m")?.jsonPrimitive?.double

            val resultText = buildString {
                appendLine("Погода в точке ($latitude, $longitude):")
                appendLine("  Температура: ${temperature}°C")
                appendLine("  Скорость ветра: ${windSpeed} км/ч")
            }

            return resultText to false

        } catch (e: Exception) {
            return "Error: ${e.message}" to true
        }
    }

    private fun buildErrorResponse(id: JsonElement?, code: Int, message: String): JsonObject {
        return buildJsonObject {
            put("jsonrpc", "2.0")
            id?.let { put("id", it) }
            putJsonObject("error") {
                put("code", code)
                put("message", message)
            }
        }
    }
}

fun main() {
    McpWeatherServer().run()
}
