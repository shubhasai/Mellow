import Foundation
import HealthKit

/// Reads steps, active calories, sleep and weight from HealthKit, bucketed the way the shared
/// `HealthSync` expects: hourly for steps and calories, one value per day for sleep and weight.
final class SwiftHealthKitBridge {
  private let store = HKHealthStore()

  private struct Sample: Encodable {
    let source: String
    let date: String
    let hour: Int?
    let value: Double
  }

  private struct Reply: Encodable {
    let samples: [Sample]
    let message: String?
  }

  /// Whether HealthKit exists on this device (not on some iPads). Asks for no permission.
  var available: Bool { HKHealthStore.isHealthDataAvailable() }

  /// `onDone` receives the JSON described on `IosNativeServices.readHealth`.
  func read(days: Int, onDone: @escaping (String?) -> Void) {
    Task {
      let reply = await self.read(days: max(1, days))
      let data = try? JSONEncoder().encode(reply)
      onDone(data.flatMap { String(data: $0, encoding: .utf8) })
    }
  }

  private func read(days: Int) async -> Reply {
    guard HKHealthStore.isHealthDataAvailable() else {
      return Reply(samples: [], message: "Health data is not available on this device.")
    }
    let steps = HKQuantityType(.stepCount)
    let energy = HKQuantityType(.activeEnergyBurned)
    let weight = HKQuantityType(.bodyMass)
    let sleep = HKCategoryType(.sleepAnalysis)

    do {
      try await store.requestAuthorization(toShare: [], read: [steps, energy, weight, sleep])
    } catch {
      return Reply(samples: [], message: "Health access could not be requested: \(error.localizedDescription)")
    }

    let calendar = Calendar.current
    let end = Date()
    let start = calendar.date(byAdding: .day, value: -(days - 1), to: calendar.startOfDay(for: end)) ?? end
    var samples: [Sample] = []
    var problems: [String] = []

    do {
      samples += try await hourly(steps, unit: .count(), source: "HEALTH_STEPS", start: start, end: end)
    } catch { problems.append("steps: \(error.localizedDescription)") }
    do {
      samples += try await hourly(energy, unit: .kilocalorie(), source: "HEALTH_CALORIES", start: start, end: end)
    } catch { problems.append("calories: \(error.localizedDescription)") }
    do {
      samples += try await dailyWeight(weight, start: start, end: end)
    } catch { problems.append("weight: \(error.localizedDescription)") }
    do {
      samples += try await dailySleep(sleep, start: start, end: end)
    } catch { problems.append("sleep: \(error.localizedDescription)") }

    // HealthKit never says whether read access was granted; an empty result is all there is.
    var message: String? = problems.isEmpty ? nil : problems.joined(separator: "; ")
    if samples.isEmpty, message == nil {
      message = "No health data was found for the last \(days) days. If that is unexpected, allow Mellow in Settings → Health → Data Access."
    }
    return Reply(samples: samples, message: message)
  }

  private func hourly(_ type: HKQuantityType, unit: HKUnit, source: String, start: Date, end: Date) async throws -> [Sample] {
    let descriptor = HKStatisticsCollectionQueryDescriptor(
      predicate: .quantitySample(type: type, predicate: HKQuery.predicateForSamples(withStart: start, end: end)),
      options: .cumulativeSum,
      anchorDate: start,
      intervalComponents: DateComponents(hour: 1)
    )
    let collection = try await descriptor.result(for: store)
    var out: [Sample] = []
    collection.enumerateStatistics(from: start, to: end) { statistics, _ in
      guard let value = statistics.sumQuantity()?.doubleValue(for: unit), value > 0 else { return }
      let parts = Calendar.current.dateComponents([.hour], from: statistics.startDate)
      out.append(Sample(source: source, date: Self.day(statistics.startDate), hour: parts.hour, value: (value * 10).rounded() / 10))
    }
    return out
  }

  private func dailyWeight(_ type: HKQuantityType, start: Date, end: Date) async throws -> [Sample] {
    let descriptor = HKStatisticsCollectionQueryDescriptor(
      predicate: .quantitySample(type: type, predicate: HKQuery.predicateForSamples(withStart: start, end: end)),
      options: .mostRecent,
      anchorDate: start,
      intervalComponents: DateComponents(day: 1)
    )
    let collection = try await descriptor.result(for: store)
    var out: [Sample] = []
    collection.enumerateStatistics(from: start, to: end) { statistics, _ in
      guard let value = statistics.mostRecentQuantity()?.doubleValue(for: .gramUnit(with: .kilo)), value > 0 else { return }
      out.append(Sample(source: "HEALTH_WEIGHT", date: Self.day(statistics.startDate), hour: nil, value: (value * 10).rounded() / 10))
    }
    return out
  }

  /// Hours asleep per day, attributed to the day the sleep ended (the morning you woke up).
  private func dailySleep(_ type: HKCategoryType, start: Date, end: Date) async throws -> [Sample] {
    // Sleep that ends on the first day began the evening before.
    let from = Calendar.current.date(byAdding: .hour, value: -12, to: start) ?? start
    let descriptor = HKSampleQueryDescriptor(
      predicates: [.categorySample(type: type, predicate: HKQuery.predicateForSamples(withStart: from, end: end))],
      sortDescriptors: [SortDescriptor(\.endDate)]
    )
    let asleep = Set(HKCategoryValueSleepAnalysis.allAsleepValues.map(\.rawValue))
    // A watch and a phone can both record the same night. Merge overlapping stretches first so
    // the time is counted once.
    let stretches = try await descriptor.result(for: store)
      .filter { asleep.contains($0.value) && $0.endDate >= start }
      .map { (start: $0.startDate, end: $0.endDate) }
      .sorted { $0.start < $1.start }
    var merged: [(start: Date, end: Date)] = []
    for stretch in stretches {
      if let last = merged.last, stretch.start < last.end {
        merged[merged.count - 1].end = max(last.end, stretch.end)
      } else {
        merged.append(stretch)
      }
    }
    var hoursByDay: [String: Double] = [:]
    for stretch in merged {
      hoursByDay[Self.day(stretch.end), default: 0] += stretch.end.timeIntervalSince(stretch.start) / 3600
    }
    return hoursByDay.sorted { $0.key < $1.key }.map {
      Sample(source: "HEALTH_SLEEP", date: $0.key, hour: nil, value: ($0.value * 100).rounded() / 100)
    }
  }

  private static func day(_ date: Date) -> String {
    let parts = Calendar.current.dateComponents([.year, .month, .day], from: date)
    return String(format: "%04d-%02d-%02d", parts.year ?? 0, parts.month ?? 0, parts.day ?? 0)
  }
}
