import kotlinx.serialization.json.*
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Properties

/**
 * ИИ-агент для периодической сводки
 * Собирает данные о погоде и напоминаниях, отправляет в DeepSeek API,
 * показывает умную сводку через системные уведомления macOS
 */
class AIAgent {
    private val httpClient = HttpClient.newHttpClient()
    private val json = Json { ignoreUnknownKeys = true }
    private val storage = ReminderStorage()
    private val projectDir = File(System.getProperty("user.dir"))

    // Координаты по умолчанию (Москва)
    private val defaultLatitude = 55.75
    private val defaultLongitude = 37.62

    fun run() {
        val apiKey = loadApiKey()
        if (apiKey.isNullOrBlank()) {
            showNotification("Ошибка AIAgent", "API ключ не найден в local.properties")
            println("Error: DEEPSEEK_API_KEY not found in local.properties")
            return
        }

        try {
            // 1. Получаем погоду
            val weather = fetchWeather()

            // 2. Получаем напоминания
            val reminders = storage.loadReminders()
            val pending = reminders.reminders.filter { it.status == "pending" }

            // 3. Формируем контекст для ИИ
            val context = buildContext(weather, pending)

            // 4. Отправляем в DeepSeek
            val aiResponse = callDeepSeek(apiKey, context)

            // 5. Показываем уведомление
            showNotification("🤖 Сводка от ИИ-агента", aiResponse)

            println("[${LocalDateTime.now()}] AI summary sent: ${aiResponse.take(50)}...")

        } catch (e: Exception) {
            val error = "Error: ${e.message}"
            showNotification("Ошибка AIAgent", error)
            System.err.println(error)
        }
    }

    private fun fetchWeather(): String {
        return try {
            val url = "https://api.open-meteo.com/v1/forecast?" +
                "latitude=$defaultLatitude&longitude=$defaultLongitude&current=temperature_2m,wind_speed_10m"

            val request = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .GET()
                .build()

            val response = httpClient.send(request, HttpResponse.BodyHandlers.ofString())

            if (response.statusCode() == 200) {
                val apiResponse = json.decodeFromString<JsonObject>(response.body())
                val current = apiResponse["current"]?.jsonObject
                val temp = current?.get("temperature_2m")?.jsonPrimitive?.double
                val wind = current?.get("wind_speed_10m")?.jsonPrimitive?.double
                "Температура: ${temp}°C, ветер: ${wind} км/ч"
            } else {
                "Погода недоступна"
            }
        } catch (e: Exception) {
            "Погода недоступна: ${e.message}"
        }
    }

    private fun buildContext(weather: String, pending: List<Reminder>): String {
        val now = LocalDateTime.now()

        val overdue = pending.filter { reminder ->
            reminder.dueAt?.let {
                try {
                    LocalDateTime.parse(it, DateTimeFormatter.ISO_LOCAL_DATE_TIME).isBefore(now)
                } catch (e: Exception) { false }
            } ?: false
        }

        val highPriority = pending.filter { it.priority == "high" }

        return buildString {
            appendLine("Текущее время: ${now.format(DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm"))}")
            appendLine("Погода в Москве: $weather")
            appendLine()
            appendLine("Напоминания (ожидают): ${pending.size}")
            if (overdue.isNotEmpty()) {
                appendLine("ПРОСРОЧЕНО: ${overdue.size}")
                overdue.forEach { appendLine("  - ${it.text}") }
            }
            if (highPriority.isNotEmpty()) {
                appendLine("Высокий приоритет: ${highPriority.size}")
                highPriority.forEach { appendLine("  - ${it.text}") }
            }
            if (pending.isNotEmpty() && overdue.isEmpty() && highPriority.isEmpty()) {
                pending.take(3).forEach { appendLine("  - ${it.text}") }
                if (pending.size > 3) appendLine("  ... и ещё ${pending.size - 3}")
            }
        }
    }

    private fun callDeepSeek(apiKey: String, context: String): String {
        val requestBody = buildJsonObject {
            put("model", "deepseek-chat")
            putJsonArray("messages") {
                addJsonObject {
                    put("role", "system")
                    put("content", """
                        Ты — персональный ассистент. Твоя задача — дать краткую (2-3 предложения)
                        полезную сводку на основе данных о погоде и напоминаниях пользователя.
                        Будь дружелюбным, но лаконичным. Если есть просроченные дела — обрати внимание.
                        Если холодно — напомни одеться теплее. Отвечай на русском.
                    """.trimIndent())
                }
                addJsonObject {
                    put("role", "user")
                    put("content", context)
                }
            }
            put("max_tokens", 150)
            put("temperature", 0.7)
        }

        val request = HttpRequest.newBuilder()
            .uri(URI.create("https://api.deepseek.com/v1/chat/completions"))
            .header("Content-Type", "application/json")
            .header("Authorization", "Bearer $apiKey")
            .POST(HttpRequest.BodyPublishers.ofString(json.encodeToString(JsonObject.serializer(), requestBody)))
            .build()

        val response = httpClient.send(request, HttpResponse.BodyHandlers.ofString())

        if (response.statusCode() != 200) {
            throw RuntimeException("DeepSeek API error: ${response.statusCode()} - ${response.body()}")
        }

        val responseJson = json.decodeFromString<JsonObject>(response.body())
        return responseJson["choices"]?.jsonArray
            ?.firstOrNull()?.jsonObject
            ?.get("message")?.jsonObject
            ?.get("content")?.jsonPrimitive?.content
            ?: "Не удалось получить ответ от ИИ"
    }

    private fun loadApiKey(): String? {
        val propsFile = File(projectDir, "local.properties")
        if (!propsFile.exists()) {
            System.err.println("local.properties not found at: ${propsFile.absolutePath}")
            return null
        }
        return try {
            val props = Properties()
            propsFile.inputStream().use { props.load(it) }
            props.getProperty("DEEPSEEK_API_KEY")
        } catch (e: Exception) {
            System.err.println("Failed to read local.properties: ${e.message}")
            null
        }
    }

    private fun showNotification(title: String, message: String) {
        try {
            // Экранируем кавычки и переносы строк
            val safeMessage = message
                .replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", " ")
                .take(200)

            val safeTitle = title
                .replace("\\", "\\\\")
                .replace("\"", "\\\"")

            val script = "display notification \"$safeMessage\" with title \"$safeTitle\" sound name \"Glass\""

            ProcessBuilder("osascript", "-e", script)
                .inheritIO()
                .start()
                .waitFor()
        } catch (e: Exception) {
            System.err.println("Failed to show notification: ${e.message}")
        }
    }
}

fun main() {
    AIAgent().run()
}
