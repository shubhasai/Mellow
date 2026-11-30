package com.olyxit.mellow.server

import com.google.auth.oauth2.GoogleCredentials
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.Message
import com.google.firebase.messaging.Notification
import com.olyxit.mellow.shared.MellowInfo
import com.olyxit.mellow.shared.engine.AttachmentRules
import com.olyxit.mellow.shared.model.DeviceRegistration
import com.olyxit.mellow.shared.model.SyncRequest
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.cors.routing.CORS
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory

@Serializable
data class HealthResponse(val status: String, val service: String, val app: String, val version: String)

@Serializable
data class ErrorResponse(val error: String)

/** Everything the routes depend on, so tests can swap in fakes. */
class ServerDeps(
    val store: SyncStore,
    val verifier: TokenVerifier,
    /** Where photos are kept. Tests that do not touch photos get a folder that is never written to. */
    val media: MediaStore = MediaStore(File(System.getProperty("java.io.tmpdir"), "mellow-media-unused"))
)

private const val MAX_ROWS_PER_REQUEST = 5_000
private val log = LoggerFactory.getLogger("com.olyxit.mellow.server")

fun Application.module(deps: ServerDeps = productionDeps()) {
    install(ContentNegotiation) {
        json(Json { ignoreUnknownKeys = true })
    }

    install(CORS) {
        allowHost("mellow.olyxit.com", schemes = listOf("https"))
        allowHost("mellow-by-olyxit.web.app", schemes = listOf("https"))
        allowHost("localhost:8080", schemes = listOf("http"))
        allowHost("localhost:5000", schemes = listOf("http"))
        allowMethod(HttpMethod.Get)
        allowMethod(HttpMethod.Post)
        allowMethod(HttpMethod.Put)
        allowMethod(HttpMethod.Delete)
        allowMethod(HttpMethod.Options)
        allowHeader(HttpHeaders.Authorization)
        allowHeader(HttpHeaders.ContentType)
    }

    install(StatusPages) {
        exception<Throwable> { call, cause ->
            // Malformed bodies are the caller's fault; anything else is ours and stays out of the reply.
            val bad = cause is io.ktor.server.plugins.BadRequestException || cause is kotlinx.serialization.SerializationException
            if (!bad) log.error("Request failed", cause)
            call.respond(
                if (bad) HttpStatusCode.BadRequest else HttpStatusCode.InternalServerError,
                ErrorResponse(if (bad) "The request body is not valid." else "Something went wrong.")
            )
        }
    }

    /** The verified Firebase user, or null after replying 401. */
    suspend fun ApplicationCall.user(): VerifiedUser? {
        val header = request.headers[HttpHeaders.Authorization].orEmpty()
        val token = header.removePrefix("Bearer ").trim().takeIf { header.startsWith("Bearer ") && it.isNotEmpty() }
        val userId = token?.let(deps.verifier::verify)
        if (userId == null) respond(HttpStatusCode.Unauthorized, ErrorResponse("Sign in to sync."))
        return userId?.let { VerifiedUser(it, deps.verifier.isGuest(token)) }
    }

    suspend fun ApplicationCall.userId(): String? = user()?.userId

    routing {
        get("/health") {
            call.respond(HealthResponse("ok", "mellow-sync", MellowInfo.APP_NAME, MellowInfo.VERSION))
        }

        post("/sync") {
            val userId = call.userId() ?: return@post
            val request = call.receive<SyncRequest>()
            if (request.targets.size + request.logs.size + request.settings.size > MAX_ROWS_PER_REQUEST) {
                call.respond(HttpStatusCode.PayloadTooLarge, ErrorResponse("Send at most $MAX_ROWS_PER_REQUEST rows per sync."))
                return@post
            }
            // The apps check this too; here it stops a modified client storing links that are not web links.
            val attachmentProblem = (request.targets.asSequence().filter { !it.isDeleted }.map { it.attachments } +
                request.logs.asSequence().filter { !it.isDeleted }.map { it.attachments })
                .firstNotNullOfOrNull(AttachmentRules::problemWith)
            if (attachmentProblem != null) {
                call.respond(HttpStatusCode.BadRequest, ErrorResponse(attachmentProblem))
                return@post
            }
            call.respond(deps.store.sync(userId, request))
        }

        post("/devices") {
            val userId = call.userId() ?: return@post
            val device = call.receive<DeviceRegistration>()
            if (device.deviceId.isBlank() || device.deviceId.length > 128) {
                call.respond(HttpStatusCode.BadRequest, ErrorResponse("deviceId is required."))
                return@post
            }
            deps.store.registerDevice(userId, device, System.currentTimeMillis())
            call.respond(HttpStatusCode.NoContent)
        }

        mediaRoutes(deps.media, deps.store) { user() }
    }
}

/**
 * Wiring from the environment: MELLOW_DB (SQLite file), FIREBASE_PROJECT_ID and MELLOW_MEDIA_DIR
 * (the photo folder; by default a `media` folder beside the database, so both live on one volume).
 */
fun productionDeps(): ServerDeps {
    val projectId = System.getenv("FIREBASE_PROJECT_ID") ?: "mellow-by-olyxit"
    val database = System.getenv("MELLOW_DB") ?: "mellow.db"
    val mediaDir = System.getenv("MELLOW_MEDIA_DIR")?.let(::File) ?: File(File(database).absoluteFile.parentFile, "media")
    log.info("Photos are kept in {}", mediaDir)
    return ServerDeps(SqliteSyncStore(database), FirebaseIdTokenVerifier(projectId), MediaStore(mediaDir))
}

/**
 * FCM delivery, available only when a service-account key is present (GOOGLE_APPLICATION_CREDENTIALS
 * or ./service-account.json). Without one the server still syncs; reminders are just not pushed.
 */
fun fcmSenderOrNull(): PushSender? {
    val path = System.getenv("GOOGLE_APPLICATION_CREDENTIALS") ?: "service-account.json"
    val file = File(path)
    if (!file.exists()) return null
    return runCatching {
        val options = FirebaseOptions.builder().setCredentials(file.inputStream().use(GoogleCredentials::fromStream)).build()
        val app = FirebaseApp.getApps().firstOrNull() ?: FirebaseApp.initializeApp(options)
        val messaging = FirebaseMessaging.getInstance(app)
        PushSender { device, reminder ->
            messaging.send(
                Message.builder()
                    .setToken(device.fcmToken)
                    .setNotification(Notification.builder().setTitle(reminder.title).setBody("Due at ${reminder.time}. Tap to log it in Mellow.").build())
                    .putData("reminderId", reminder.id)
                    .putData("targetId", reminder.targetId)
                    .build()
            )
        }
    }.onFailure { log.warn("FCM is not available: {}", it.message) }.getOrNull()
}

fun main() {
    val port = System.getenv("PORT")?.toIntOrNull() ?: 8080
    val deps = productionDeps()
    embeddedServer(Netty, port = port, host = "0.0.0.0") {
        module(deps)
        val sender = fcmSenderOrNull()
        if (sender != null) {
            ReminderPusher(deps.store, sender).start(this)
            log.info("FCM reminder scheduler started.")
        } else {
            log.info("No service-account key found: syncing only, reminders are not pushed.")
        }
    }.start(wait = true)
}
