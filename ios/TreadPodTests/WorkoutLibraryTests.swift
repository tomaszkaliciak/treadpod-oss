import Foundation
import Testing
@testable import TreadPod

struct WorkoutLibraryTests {
    let library = WorkoutLibrary(defaults: UserDefaults(suiteName: "WorkoutLibraryTests-\(UUID())")!)

    private func coros(_ id: String, name: String, reps: Int = 3) -> IntervalPlan {
        var plan = IntervalPlan(reps: reps, workSeconds: 300, workMph: 9, restSeconds: 60, restMph: 1)
        plan.name = name
        plan.corosProgramID = id
        return plan
    }

    @Test func addsNewestFirst() {
        library.add(coros("1", name: "Sub-T"))
        library.add(coros("2", name: "5 x mile"))
        #expect(library.load().map(\.name) == ["5 x mile", "Sub-T"])
    }

    @Test func importingTheSameCorosWorkoutAgainUpdatesIt() {
        library.add(coros("1", name: "Sub-T 6x5 min", reps: 5))
        library.add(coros("2", name: "5 x mile"))
        library.add(coros("1", name: "Sub-T 6x5 min", reps: 6))
        let workouts = library.load()
        #expect(workouts.count == 2)
        #expect(workouts.first?.reps == 6)
    }

    @Test func savedSimpleWorkoutsWithTheSameNameReplaceEachOther() {
        var simple = IntervalPlan(reps: 3, workSeconds: 300, workMph: 9, restSeconds: 120, restMph: 1)
        simple.name = "3 × 5:00 at 9.0"
        library.add(simple)
        library.add(simple)
        library.add(coros("1", name: "3 × 5:00 at 9.0"))
        #expect(library.load().count == 2)
    }

    @Test func refreshedCorosWorkoutKeepsItsPlace() {
        library.add(coros("1", name: "Sub-T", reps: 5))
        library.add(coros("2", name: "5 x mile"))
        library.update(coros("1", name: "Sub-T", reps: 6))
        let workouts = library.load()
        #expect(workouts.map(\.name) == ["5 x mile", "Sub-T"])
        #expect(workouts.last?.reps == 6)
        // Updating one that isn't saved does nothing.
        library.update(coros("9", name: "Other"))
        #expect(library.load().count == 2)
    }

    @Test func removes() {
        library.add(coros("1", name: "A"))
        library.add(coros("2", name: "B"))
        library.remove(at: [0])
        #expect(library.load().map(\.name) == ["A"])
    }

    @Test func movesTheWorkoutSavedBeforeTheLibrary() throws {
        let old = coros("1", name: "Sub-T")
        library.defaults.set(try JSONEncoder().encode(old), forKey: "importedWorkout")
        #expect(library.load() == [old])
        #expect(library.defaults.data(forKey: "importedWorkout") == nil)
        #expect(library.load() == [old])
    }
}
