import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID

/**
 * Модель данных для напоминания
 */
@Serializable
data class Reminder(
    val id: String,
    val text: String,
    val createdAt: String,
    val dueAt: String? = null,
    val priority: String = "normal",  // low, normal, high
    val status: String = "pending",    // pending, completed
    val notifiedAt: String? = null
)

@Serializable
data class RemindersData(
    val reminders: MutableList<Reminder> = mutableListOf()
)

/**
 * Хранилище напоминаний в JSON файле
 */
class ReminderStorage {
    private val storageDir = File(System.getProperty("user.home"), ".mcp-reminders")
    private val storageFile = File(storageDir, "reminders.json")
    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    init {
        if (!storageDir.exists()) {
            storageDir.mkdirs()
        }
        if (!storageFile.exists()) {
            storageFile.writeText(json.encodeToString(RemindersData.serializer(), RemindersData()))
        }
    }

    fun loadReminders(): RemindersData {
        return try {
            json.decodeFromString(RemindersData.serializer(), storageFile.readText())
        } catch (e: Exception) {
            RemindersData()
        }
    }

    fun saveReminders(data: RemindersData) {
        storageFile.writeText(json.encodeToString(RemindersData.serializer(), data))
    }

    fun addReminder(text: String, dueAt: String?, priority: String): Reminder {
        val data = loadReminders()
        val reminder = Reminder(
            id = UUID.randomUUID().toString().take(8),
            text = text,
            createdAt = LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME),
            dueAt = dueAt,
            priority = priority.lowercase().takeIf { it in listOf("low", "normal", "high") } ?: "normal",
            status = "pending"
        )
        data.reminders.add(reminder)
        saveReminders(data)
        return reminder
    }

    fun listReminders(status: String? = null): List<Reminder> {
        val data = loadReminders()
        return if (status != null) {
            data.reminders.filter { it.status == status }
        } else {
            data.reminders.toList()
        }
    }

    fun completeReminder(id: String): Reminder? {
        val data = loadReminders()
        val index = data.reminders.indexOfFirst { it.id == id }
        if (index == -1) return null

        val updated = data.reminders[index].copy(status = "completed")
        data.reminders[index] = updated
        saveReminders(data)
        return updated
    }

    fun deleteReminder(id: String): Boolean {
        val data = loadReminders()
        val removed = data.reminders.removeIf { it.id == id }
        if (removed) saveReminders(data)
        return removed
    }

    fun getSummary(): String {
        val data = loadReminders()
        val pending = data.reminders.filter { it.status == "pending" }
        val completed = data.reminders.filter { it.status == "completed" }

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
            appendLine("📋 Сводка напоминаний:")
            appendLine("  Всего: ${data.reminders.size}")
            appendLine("  Ожидают: ${pending.size}")
            appendLine("  Выполнено: ${completed.size}")
            if (overdue.isNotEmpty()) {
                appendLine("  ⚠️ Просрочено: ${overdue.size}")
                overdue.forEach { appendLine("    - ${it.text}") }
            }
            if (highPriority.isNotEmpty()) {
                appendLine("  🔴 Высокий приоритет: ${highPriority.size}")
                highPriority.forEach { appendLine("    - ${it.text}") }
            }
        }
    }

    fun markNotified(id: String) {
        val data = loadReminders()
        val index = data.reminders.indexOfFirst { it.id == id }
        if (index != -1) {
            val updated = data.reminders[index].copy(
                notifiedAt = LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME)
            )
            data.reminders[index] = updated
            saveReminders(data)
        }
    }
}

/**
 * MCP сервер с инструментом для получения погоды и управления напоминаниями
 * Использует Open-Meteo API (бесплатный, без регистрации)
 */

class McpWeatherServer {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val httpClient = HttpClient.newHttpClient()
    private val reminderStorage = ReminderStorage()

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

    private val addReminderTool = buildJsonObject {
        put("name", "add_reminder")
        put("description", "Создать новое напоминание. Можно указать срок выполнения и приоритет.")
        putJsonObject("inputSchema") {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("text") {
                    put("type", "string")
                    put("description", "Текст напоминания")
                }
                putJsonObject("due_at") {
                    put("type", "string")
                    put("description", "Срок выполнения в формате ISO (например: 2024-12-25T15:00:00)")
                }
                putJsonObject("priority") {
                    put("type", "string")
                    put("enum", JsonArray(listOf("low", "normal", "high").map { JsonPrimitive(it) }))
                    put("description", "Приоритет: low, normal, high (по умолчанию normal)")
                }
            }
            putJsonArray("required") {
                add("text")
            }
        }
    }

    private val listRemindersTool = buildJsonObject {
        put("name", "list_reminders")
        put("description", "Получить список напоминаний. Можно фильтровать по статусу.")
        putJsonObject("inputSchema") {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("status") {
                    put("type", "string")
                    put("enum", JsonArray(listOf("pending", "completed").map { JsonPrimitive(it) }))
                    put("description", "Фильтр по статусу: pending (ожидает) или completed (выполнено)")
                }
            }
        }
    }

    private val completeReminderTool = buildJsonObject {
        put("name", "complete_reminder")
        put("description", "Отметить напоминание как выполненное.")
        putJsonObject("inputSchema") {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("id") {
                    put("type", "string")
                    put("description", "ID напоминания для завершения")
                }
            }
            putJsonArray("required") {
                add("id")
            }
        }
    }

    private val deleteReminderTool = buildJsonObject {
        put("name", "delete_reminder")
        put("description", "Удалить напоминание.")
        putJsonObject("inputSchema") {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("id") {
                    put("type", "string")
                    put("description", "ID напоминания для удаления")
                }
            }
            putJsonArray("required") {
                add("id")
            }
        }
    }

    private val getSummaryTool = buildJsonObject {
        put("name", "get_summary")
        put("description", "Получить сводку всех напоминаний: общее количество, просроченные, высокий приоритет.")
        putJsonObject("inputSchema") {
            put("type", "object")
            putJsonObject("properties") {}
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
                    add(addReminderTool)
                    add(listRemindersTool)
                    add(completeReminderTool)
                    add(deleteReminderTool)
                    add(getSummaryTool)
                }
            }
        }
    }

    private fun handleToolsCall(id: JsonElement?, params: JsonObject?): JsonObject {
        val toolName = params?.get("name")?.jsonPrimitive?.content
        val arguments = params?.get("arguments")?.jsonObject

        val (content, isError) = when (toolName) {
            "get_weather" -> callWeatherApi(arguments)
            "add_reminder" -> handleAddReminder(arguments)
            "list_reminders" -> handleListReminders(arguments)
            "complete_reminder" -> handleCompleteReminder(arguments)
            "delete_reminder" -> handleDeleteReminder(arguments)
            "get_summary" -> handleGetSummary()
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

    private fun handleAddReminder(arguments: JsonObject?): Pair<String, Boolean> {
        val text = arguments?.get("text")?.jsonPrimitive?.content
            ?: return "Missing required parameter: text" to true
        val dueAt = arguments["due_at"]?.jsonPrimitive?.contentOrNull
        val priority = arguments["priority"]?.jsonPrimitive?.contentOrNull ?: "normal"

        return try {
            val reminder = reminderStorage.addReminder(text, dueAt, priority)
            buildString {
                appendLine("✅ Напоминание создано:")
                appendLine("  ID: ${reminder.id}")
                appendLine("  Текст: ${reminder.text}")
                appendLine("  Приоритет: ${reminder.priority}")
                reminder.dueAt?.let { appendLine("  Срок: $it") }
            } to false
        } catch (e: Exception) {
            "Error creating reminder: ${e.message}" to true
        }
    }

    private fun handleListReminders(arguments: JsonObject?): Pair<String, Boolean> {
        val status = arguments?.get("status")?.jsonPrimitive?.contentOrNull

        return try {
            val reminders = reminderStorage.listReminders(status)
            if (reminders.isEmpty()) {
                "📭 Напоминаний нет" + (status?.let { " со статусом '$it'" } ?: "") to false
            } else {
                buildString {
                    appendLine("📋 Напоминания" + (status?.let { " (статус: $it)" } ?: "") + ":")
                    reminders.forEach { r ->
                        val priorityIcon = when (r.priority) {
                            "high" -> "🔴"
                            "low" -> "⚪"
                            else -> "🔵"
                        }
                        val statusIcon = if (r.status == "completed") "✅" else "⏳"
                        appendLine("  $statusIcon $priorityIcon [${r.id}] ${r.text}")
                        r.dueAt?.let { appendLine("     Срок: $it") }
                    }
                } to false
            }
        } catch (e: Exception) {
            "Error listing reminders: ${e.message}" to true
        }
    }

    private fun handleCompleteReminder(arguments: JsonObject?): Pair<String, Boolean> {
        val id = arguments?.get("id")?.jsonPrimitive?.content
            ?: return "Missing required parameter: id" to true

        return try {
            val reminder = reminderStorage.completeReminder(id)
            if (reminder != null) {
                "✅ Напоминание '${reminder.text}' отмечено как выполненное" to false
            } else {
                "❌ Напоминание с ID '$id' не найдено" to true
            }
        } catch (e: Exception) {
            "Error completing reminder: ${e.message}" to true
        }
    }

    private fun handleDeleteReminder(arguments: JsonObject?): Pair<String, Boolean> {
        val id = arguments?.get("id")?.jsonPrimitive?.content
            ?: return "Missing required parameter: id" to true

        return try {
            if (reminderStorage.deleteReminder(id)) {
                "🗑️ Напоминание с ID '$id' удалено" to false
            } else {
                "❌ Напоминание с ID '$id' не найдено" to true
            }
        } catch (e: Exception) {
            "Error deleting reminder: ${e.message}" to true
        }
    }

    private fun handleGetSummary(): Pair<String, Boolean> {
        return try {
            reminderStorage.getSummary() to false
        } catch (e: Exception) {
            "Error getting summary: ${e.message}" to true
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

