package com.olyxit.mellow.shared.ai

import com.olyxit.mellow.shared.connect.HealthMeasures
import com.olyxit.mellow.shared.model.Aggregation
import com.olyxit.mellow.shared.model.DataSource
import com.olyxit.mellow.shared.model.MarkdownEditMode
import com.olyxit.mellow.shared.model.RecurrenceType
import com.olyxit.mellow.shared.model.RollupMode
import com.olyxit.mellow.shared.model.TargetStatus
import com.olyxit.mellow.shared.model.TrackingMode
import kotlinx.datetime.DayOfWeek
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement

/** What every model, on-device or cloud, is asked to return. */
@Serializable
data class AiResponse(
    val reply: String = "",
    val actions: List<AiActionDto> = emptyList(),
    /** Optional: a [com.olyxit.mellow.shared.model.MiloEmotion] name for how Milo looks saying it. */
    val mood: String? = null,
    /** What the model heard the user say, one phrase per thing; used to name what had no task. */
    val mentions: List<String> = emptyList()
)

@Serializable
enum class AiActionType {
    ADD_LOG, EDIT_LOG, DELETE_LOG,
    CREATE_TARGET, UPDATE_TARGET, UPDATE_MARKDOWN,
    RESCHEDULE, SET_STATUS, DELETE_TARGET
}

/** One flat action. Small models fill flat objects far more reliably than nested unions. */
@Serializable
data class AiActionDto(
    val type: AiActionType,
    /** Target alias from the prompt ("t3") or a draft ref created earlier in the same reply ("n1"). */
    val ref: String? = null,
    /** Log alias from a target-scoped prompt ("l1") or "latest". */
    val logRef: String? = null,
    val value: Double? = null,
    /** 0 = today, -1 = yesterday. */
    val dayOffset: Int? = null,
    val slot: String? = null,
    val metrics: List<Metric> = emptyList(),
    val notes: String? = null,
    val markdown: String? = null,
    val markdownMode: MarkdownEditMode? = null,
    val skipDayOffset: Int? = null,
    val moveToDayOffset: Int? = null,
    val status: TargetStatus? = null,
    val draft: TargetDraft? = null
)

@Serializable
data class Metric(val key: String, val value: Double)

@Serializable
data class TargetDraft(
    /** Alias for this new target ("n1") so later drafts can use it as parentRef. */
    val ref: String? = null,
    /** Existing target alias ("t1") or an earlier draft ref ("n1"). */
    val parentRef: String? = null,
    val title: String? = null,
    val tags: List<String> = emptyList(),
    val trackingMode: TrackingMode? = null,
    val aggregation: Aggregation? = null,
    val rollupMode: RollupMode? = null,
    val targetValue: Double? = null,
    val overallTargetValue: Double? = null,
    val unit: String? = null,
    val recurrenceType: RecurrenceType? = null,
    val interval: Int? = null,
    val daysOfWeek: List<DayOfWeek> = emptyList(),
    val daysOfMonth: List<Int> = emptyList(),
    val startDayOffset: Int? = null,
    val durationDays: Int? = null,
    val reminderTimes: List<String> = emptyList(),
    val details: String? = null,
    /**
     * Where the numbers come from: a [com.olyxit.mellow.shared.model.DataSource] name from
     * [com.olyxit.mellow.shared.connect.HealthMeasures], or "MANUAL". A string, not the enum, so an
     * unknown name is rejected instead of quietly read as "not said".
     */
    val dataSource: String? = null
)

data class ParsedResponse(val response: AiResponse, val droppedActions: Int)

/** Tolerant reader for model output: accepts code fences, extra prose, and skips malformed actions. */
object AiResponseParser {

    @OptIn(ExperimentalSerializationApi::class)
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
        explicitNulls = false
        decodeEnumsCaseInsensitive = true
    }

    /**
     * [dropBlanks]: read fields a model filled with nothing as not given (the on-device pipeline,
     * whose JSON is not always constrained). Off for every other caller, so they read as before.
     */
    fun parse(text: String, dropBlanks: Boolean = false): ParsedResponse {
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) return ParsedResponse(AiResponse(reply = text.trim()), 0)

        val root = runCatching { json.parseToJsonElement(text.substring(start, end + 1)) }.getOrNull() as? JsonObject
            ?: return ParsedResponse(AiResponse(reply = text.trim()), 0)

        val reply = (root["reply"] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
        val rawActions = (root["actions"] as? JsonArray).orEmpty()
        val actions = rawActions.mapNotNull { element ->
            val normal = normalise(element, dropBlanks)
            decode(normal) ?: if (dropBlanks) salvage(normal) else null
        }
        val mood = (root["mood"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val mentions = (root["mentions"] as? JsonArray).orEmpty()
            .mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.trim()?.takeIf(String::isNotEmpty) }
        return ParsedResponse(AiResponse(reply, actions, mood, mentions), rawActions.size - actions.size)
    }

    private fun decode(element: kotlinx.serialization.json.JsonElement): AiActionDto? =
        runCatching { json.decodeFromJsonElement<AiActionDto>(element) }.getOrNull()

    /**
     * One field of the wrong shape ("daysOfWeek": "MONDAY..SUNDAY") costs that field, not the
     * whole action: the first single field whose removal makes the action readable is dropped.
     */
    private fun salvage(element: kotlinx.serialization.json.JsonElement): AiActionDto? {
        val obj = element as? JsonObject ?: return null
        val draft = obj["draft"] as? JsonObject
        val tries = obj.keys.filter { it != "type" && it != "draft" }.map { JsonObject(obj - it) } +
            draft?.keys.orEmpty().map { JsonObject(obj + ("draft" to JsonObject(draft!! - it))) }
        return tries.firstNotNullOfOrNull(::decode)
    }

    /**
     * Drops fields a model filled with nothing ("durationDays": [], "details": ""), here and in the
     * draft: each means "not given", and a wrong type would otherwise cost the whole action.
     */
    private fun withoutBlanks(obj: JsonObject): JsonObject = JsonObject(
        obj.filterValues { v ->
            !(v is JsonArray && v.isEmpty()) && !(v is JsonPrimitive && v.isString && v.content.isBlank()) && v !is kotlinx.serialization.json.JsonNull
        }.mapValues { (k, v) -> if (k == "draft" && v is JsonObject) withoutBlanks(v) else v }
    )

    /**
     * Models without constrained output sometimes write metrics as one object instead of a list:
     * `{"key":"reps","value":12}` or `{"reps":12}`. Accept both rather than drop the action.
     */
    private fun normalise(action: kotlinx.serialization.json.JsonElement, dropBlanks: Boolean): kotlinx.serialization.json.JsonElement {
        val obj = (action as? JsonObject)?.let { if (dropBlanks) withoutBlanks(it) else it } ?: return action
        val metrics = obj["metrics"] as? JsonObject ?: return obj
        val list = if (metrics.containsKey("key") && metrics.containsKey("value")) {
            listOf(metrics)
        } else {
            metrics.entries.map { (key, value) -> JsonObject(mapOf("key" to JsonPrimitive(key), "value" to value)) }
        }
        return JsonObject(obj + ("metrics" to JsonArray(list)))
    }
}

/** JSON Schema for [AiResponse], passed to engines that support constrained output. */
object AiSchema {
    private const val MAX_DRAFT_REFS = 20
    private const val ANY_STRING = """{"type":"string"}"""

    /** "MANUAL" plus every measure that can be connected, quoted for the schema. */
    private val DATA_SOURCES: String =
        (listOf(DataSource.MANUAL) + HealthMeasures.all.map { it.source }).joinToString(",") { "\"${it.name}\"" }

    /** The emotions a model may pick for Milo, quoted for the schema. Optional, and after "reply". */
    private val MOODS: String = com.olyxit.mellow.shared.model.MiloEmotion.FOR_MODEL.joinToString(",") { "\"${it.name}\"" }

    /** Schema that accepts any string as a target reference. */
    val RESPONSE_JSON_SCHEMA: String = build(ANY_STRING)

    /**
     * Schema whose target references can only be one of [targetAliases] (the aliases listed in the
     * prompt) or a draft ref (n1, n2, ...). With constrained decoding a small on-device model then
     * cannot invent a reference such as a title or "latest".
     */
    fun forAliases(targetAliases: Collection<String>): String {
        val allowed = targetAliases + (1..MAX_DRAFT_REFS).map { "n$it" }
        return build("""{"type":"string","enum":[${allowed.joinToString(",") { "\"$it\"" }}]}""")
    }

    // Every object forbids extra properties. Without that, Gemini Nano sometimes opens a made-up
    // property name and then emits whitespace until it is cut off, which looks like a hang.
    // Property order matters too: see the note on PromptBuilder.INSTRUCTIONS.
    private fun build(targetRef: String): String = """
        {"type":"object","additionalProperties":false,"required":["mentions","actions","reply"],"properties":{
        "mentions":{"type":"array","items":{"type":"string"}},
        "actions":{"type":"array","items":{"type":"object","additionalProperties":false,"required":["type"],"properties":{
        "type":{"type":"string","enum":["ADD_LOG","EDIT_LOG","DELETE_LOG","CREATE_TARGET","UPDATE_TARGET","UPDATE_MARKDOWN","RESCHEDULE","SET_STATUS","DELETE_TARGET"]},
        "ref":$targetRef,"logRef":{"type":"string"},"value":{"type":"number"},"dayOffset":{"type":"integer"},
        "slot":{"type":"string"},
        "metrics":{"type":"array","items":{"type":"object","additionalProperties":false,"required":["key","value"],"properties":{"key":{"type":"string","enum":["weight_kg","reps","duration_min","distance_km"]},"value":{"type":"number"}}}},
        "notes":{"type":"string"},"markdown":{"type":"string"},
        "markdownMode":{"type":"string","enum":["APPEND","REPLACE"]},
        "skipDayOffset":{"type":"integer"},"moveToDayOffset":{"type":"integer"},
        "status":{"type":"string","enum":["ACTIVE","PAUSED","ARCHIVED"]},
        "draft":{"type":"object","additionalProperties":false,"properties":{
        "ref":{"type":"string"},"parentRef":$targetRef,"title":{"type":"string"},
        "tags":{"type":"array","items":{"type":"string"}},
        "trackingMode":{"type":"string","enum":["CHECKLIST","REACH_TARGET","REACH_DOWN_TO","STAY_UNDER"]},
        "aggregation":{"type":"string","enum":["SUM","LATEST","AVERAGE"]},
        "rollupMode":{"type":"string","enum":["SUM_LOGS","COMPLETED_CHILDREN"]},
        "targetValue":{"type":"number"},"overallTargetValue":{"type":"number"},"unit":{"type":"string"},
        "recurrenceType":{"type":"string","enum":["ONCE","DAILY","WEEKLY","MONTHLY","N_DAYS","INHERIT"]},
        "interval":{"type":"integer"},
        "daysOfWeek":{"type":"array","items":{"type":"string","enum":["MONDAY","TUESDAY","WEDNESDAY","THURSDAY","FRIDAY","SATURDAY","SUNDAY"]}},
        "daysOfMonth":{"type":"array","items":{"type":"integer"}},
        "startDayOffset":{"type":"integer"},"durationDays":{"type":"integer"},
        "reminderTimes":{"type":"array","items":{"type":"string"}},"details":{"type":"string"},
        "dataSource":{"type":"string","enum":[$DATA_SOURCES]}}}
        }}},
        "reply":{"type":"string"},
        "mood":{"type":"string","enum":[$MOODS]}}}
    """.trimIndent().replace("\n", "")
}
