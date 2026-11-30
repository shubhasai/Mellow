import Foundation
#if canImport(FoundationModels)
  import FoundationModels

  // Swift mirror of the shared `AiResponse` / `AiActionDto` JSON contract, used for guided
  // generation: Apple's on-device model (and cloud Gemini through the same session API) can only
  // produce output of this shape. Property order is generation order, so it matches the prompt:
  // mentions first, then actions, then the reply, then the optional mood. Keep in sync with
  // AiActionDto.kt.

  @available(iOS 26.0, *)
  @Generable
  struct MiloReply: Codable {
    @Guide(description: "One short phrase for each separate thing the user says they did or wants changed. Empty for a plain question.")
    var mentions: [String]
    @Guide(description: "Exactly one action for each mention, in the same order. Empty for a plain question.")
    var actions: [MiloAction]
    @Guide(description: "One or two short friendly sentences. Only claim what the actions do.")
    var reply: String
    // How Milo looks saying it: the same fixed list as MiloEmotion.FOR_MODEL in the shared code.
    // Optional and last, so the order the prompt was tuned for is unchanged.
    @Guide(.anyOf(["CALM", "HAPPY", "DANCING", "CHEERING", "CURIOUS", "NUDGING", "CONCERNED", "SLEEPY"]))
    var mood: String?
  }

  @available(iOS 26.0, *)
  @Generable
  struct MiloAction: Codable {
    @Guide(.anyOf(["ADD_LOG", "EDIT_LOG", "DELETE_LOG", "CREATE_TARGET", "UPDATE_TARGET", "UPDATE_MARKDOWN", "RESCHEDULE", "SET_STATUS", "DELETE_TARGET"]))
    var type: String
    @Guide(description: "The alias in the first column of the target list, copied exactly.")
    var ref: String?
    @Guide(description: "A log alias such as l1. Leave out for the most recent log.")
    var logRef: String?
    @Guide(description: "The number the user gave. Leave out for a simple check-off.")
    var value: Double?
    @Guide(description: "0 today, -1 yesterday. Leave out for today.")
    var dayOffset: Int?
    @Guide(description: "HH:mm of a listed dose slot. Only for a target that lists slots.")
    var slot: String?
    @Guide(description: "Only for an exercise set: weight_kg and reps.")
    var metrics: [MiloMetric]?
    var notes: String?
    var markdown: String?
    @Guide(.anyOf(["APPEND", "REPLACE"]))
    var markdownMode: String?
    var skipDayOffset: Int?
    var moveToDayOffset: Int?
    @Guide(.anyOf(["ACTIVE", "PAUSED", "ARCHIVED"]))
    var status: String?
    @Guide(description: "Only for CREATE_TARGET and UPDATE_TARGET.")
    var draft: MiloDraft?
  }

  @available(iOS 26.0, *)
  @Generable
  struct MiloMetric: Codable {
    @Guide(.anyOf(["weight_kg", "reps", "duration_min", "distance_km"]))
    var key: String
    var value: Double
  }

  @available(iOS 26.0, *)
  @Generable
  struct MiloDraft: Codable {
    @Guide(description: "A new ref for this target: n1, n2, ...")
    var ref: String?
    @Guide(description: "Leave out unless the user names the listed target it belongs under.")
    var parentRef: String?
    var title: String?
    @Guide(.anyOf(["CHECKLIST", "REACH_TARGET", "REACH_DOWN_TO", "STAY_UNDER"]))
    var trackingMode: String?
    var targetValue: Double?
    var overallTargetValue: Double?
    var unit: String?
    @Guide(.anyOf(["ONCE", "DAILY", "WEEKLY", "MONTHLY", "N_DAYS", "INHERIT"]))
    var recurrenceType: String?
    var interval: Int?
    var daysOfWeek: [String]?
    var daysOfMonth: [Int]?
    var startDayOffset: Int?
    @Guide(description: "In days: 8 weeks is 56.")
    var durationDays: Int?
    var reminderTimes: [String]?
    var tags: [String]?
    @Guide(.anyOf(["SUM", "LATEST", "AVERAGE"]))
    var aggregation: String?
    @Guide(.anyOf(["SUM_LOGS", "COMPLETED_CHILDREN"]))
    var rollupMode: String?
    var details: String?
    // Mirrors AiSchema's list: MANUAL plus HealthMeasures.all. Keep in sync when a measure is added.
    @Guide(.anyOf(["MANUAL", "HEALTH_STEPS", "HEALTH_CALORIES", "HEALTH_SLEEP", "HEALTH_WEIGHT"]))
    var dataSource: String?
  }
#endif
