package app.scelesync.updates

import app.scelesync.data.CalendarSchedule
import app.scelesync.data.Course
import app.scelesync.data.CourseGradeReport
import app.scelesync.data.Deadline
import app.scelesync.data.GradeActivity
import app.scelesync.data.GradeCategory
import app.scelesync.data.GradeItem
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateBaselineTest {
    private val now = Instant.parse("2026-12-19T08:00:00Z")
    private val course = Course(19, "Computer Networks", "CN")
    private val assignments = setOf(DeadlineScope(course.id, DeadlineSource.ASSIGNMENT))
    private val calendar = setOf(DeadlineScope(course.id, DeadlineSource.CALENDAR))

    @Test
    fun firstDeadlineSyncIsQuietAndUpdatesAreReportedOnce() {
        val existing = deadline("activity-1", now.plusSeconds(300))
        val historical = deadline("activity-3", now.minusSeconds(6000))
        val (baseline, initial) = UpdateBaseline().checkDeadlines(listOf(existing, historical), assignments, now)
        assertTrue(initial.isEmpty())

        val moved = existing.copy(dueAt = now.plusSeconds(600))
        val added = deadline("activity-2", now.plusSeconds(1200))
        val corrected = historical.copy(dueAt = now.minusSeconds(3000))
        val latest = listOf(moved, added, corrected)
        val (updated, changes) = baseline.checkDeadlines(latest, assignments, now)
        assertEquals(latest.map(Deadline::key), changes.map(SceleUpdate.DeadlineChanged::key))
        assertEquals(listOf(added.key), changes.filter(SceleUpdate.DeadlineChanged::isNew).map(SceleUpdate.DeadlineChanged::key))
        assertTrue(updated.checkDeadlines(latest, assignments, now).second.isEmpty())
    }

    @Test
    fun newlyVisibleHistoricalActivityOnlyAlertsForItsPublishedGrade() {
        val exam = deadline("activity-7", now.minusSeconds(60)).copy(module = "quiz")
        val scope = setOf(DeadlineScope(course.id, DeadlineSource.QUIZ))
        val grade = grade(17, "Exam", "85").copy(module = "quiz", activityInstanceId = 7, itemNumber = 0)
        val existing = UpdateBaseline().checkDeadlines(emptyList(), scope, now).first
            .checkGrades(course.id, course.title, report(grade)).first
        val (hidden, hiddenUpdates) = existing.checkGrades(course.id, course.title, report())
        assertEquals(GradeChange.HIDDEN, hiddenUpdates.single().kind)

        val (recorded, deadlines) = hidden.checkDeadlines(listOf(exam), scope, now)
        val (updated, grades) = recorded.checkGrades(course.id, course.title, report(grade))
        assertTrue(deadlines.isEmpty())
        assertEquals(GradeChange.NEW, grades.single().kind)
        assertEquals("85", grades.single().score)
        assertTrue(updated.checkGrades(course.id, course.title, report(grade)).second.isEmpty())
        assertTrue(updated.checkDeadlines(listOf(exam.copy(dueAt = now.plusSeconds(60))), scope, now).second.isNotEmpty())
    }

    @Test
    fun sameActivityPairsItsGradeAndDeadlineInOneUpdate() {
        val identity = GradeActivity("quiz", 7)
        val deadline = SceleUpdate.DeadlineChanged(
            "activity-55", "Exam", course.title, now.plusSeconds(60),
            isNew = true, courseId = course.id, activity = identity,
        )
        val grade = SceleUpdate.GradeChanged(course.id, 17, "Exam", "85", course.title, activity = identity)
        val otherCourseGrade = grade.copy(courseId = 90)
        val sameTitleUnrelated = grade.copy(itemId = 18, activity = GradeActivity("quiz", 9))
        val hidden = grade.copy(kind = GradeChange.HIDDEN, score = null)

        assertEquals(listOf(grade.copy(deadline = deadline)), listOf(deadline, grade).combineActivityUpdates())
        assertEquals(listOf(deadline, otherCourseGrade, sameTitleUnrelated, hidden),
            listOf(deadline, otherCourseGrade, sameTitleUnrelated, hidden).combineActivityUpdates())
    }

    @Test
    fun verifiedMainActivityGradeSupersedesComponentAlertsEvenWithoutACategory() {
        val main = grade(17, "Exam", "-").copy(module = "quiz", activityInstanceId = 7, itemNumber = 0)
        val part = main.copy(id = 18, name = "Part A", grade = "20", itemNumber = 1)
        val baseline = UpdateBaseline().checkGrades(course.id, course.title, report(main, part)).first
        val publishedMain = main.copy(grade = "80")

        val (_, changes) = baseline.checkGrades(course.id, course.title, report(publishedMain, part.copy(grade = "21")))
        assertEquals(listOf(main.id), changes.map(SceleUpdate.GradeChanged::itemId))
        val (published, replaced) = baseline.checkGrades(course.id, course.title, report(publishedMain))
        assertEquals(listOf(main.id), replaced.map(SceleUpdate.GradeChanged::itemId))

        val fallback = published.checkGrades(course.id, course.title, report(main, part)).second
        assertEquals("Exam · Part A", fallback.single { it.itemId == part.id }.title)
        assertEquals(GradeChange.HIDDEN, fallback.single { it.itemId == main.id }.kind)
    }

    @Test
    fun openingOrEditingDeadlineContentDoesNotRepeatNotification() {
        val existing = deadline("activity-1", now.plusSeconds(300))
        val (baseline, _) = UpdateBaseline().checkDeadlines(listOf(existing), assignments, now)
        val edited = existing.copy(updatedAt = now.plusSeconds(10))
        assertTrue(baseline.checkDeadlines(listOf(edited), assignments, now).second.isEmpty())
        assertTrue(baseline.checkDeadlines(emptyList(), assignments, now).second.isEmpty())
    }

    @Test
    fun loadingACourseOutlineDoesNotInventACalendarUpdate() {
        val event = CalendarSchedule(
            1, course.id, 7, "feedback", "Course survey closes", now.plusSeconds(300), null, "",
        )
        val entry = Deadline(
            "calendar-0-1", event.title, course, event.module, requireNotNull(event.dueAt), null, event = event,
        )
        val (baseline, _) = UpdateBaseline().checkDeadlines(listOf(entry), calendar, now)
        val withOutline = entry.copy(title = "Course survey")
        assertTrue(baseline.checkDeadlines(listOf(withOutline), calendar, now).second.isEmpty())

        val renamed = entry.copy(event = event.copy(title = "Revised course survey closes"))
        assertEquals(listOf(SceleUpdate.DeadlineChanged(entry.key, entry.title, course.title, entry.dueAt, titleChanged = true, courseId = course.id, activity = GradeActivity("feedback", 7))),
            baseline.checkDeadlines(listOf(renamed), calendar, now).second)
    }

    @Test
    fun verifiedQuizUpdatesStillNotifyWhenAssignmentFeedIsPartial() {
        val assignment = deadline("activity-1", now.plusSeconds(300))
        val quiz = deadline("activity-2", now.plusSeconds(600)).copy(module = "quiz")
        val quizzes = setOf(DeadlineScope(course.id, DeadlineSource.QUIZ))
        val verified = assignments + quizzes
        val (baseline, _) = UpdateBaseline().checkDeadlines(listOf(assignment, quiz), verified, now)

        val movedQuiz = quiz.copy(dueAt = now.plusSeconds(900))
        val later = now.plusSeconds(600)
        val (partial, changes) = baseline.checkDeadlines(listOf(movedQuiz), quizzes, later)
        assertEquals(listOf(SceleUpdate.DeadlineChanged(quiz.key, quiz.title, course.title, movedQuiz.dueAt, previousDueAt = quiz.dueAt, courseId = course.id)), changes)
        assertEquals(assignments.associateWith { now } + quizzes.associateWith { later }, partial.verifiedDeadlinesAt)

        val restored = partial.checkDeadlines(listOf(assignment, movedQuiz), verified, now)
        assertTrue(restored.second.isEmpty())
    }

    @Test
    fun aDeadlineNotificationIsRemovedOnlyAfterItsDisappearanceIsVerified() {
        val assignment = deadline("activity-1", now.plusSeconds(300))
        val quiz = deadline("activity-2", now.plusSeconds(600)).copy(module = "quiz")
        val quizzes = setOf(DeadlineScope(course.id, DeadlineSource.QUIZ))
        val (baseline, _) = UpdateBaseline().checkDeadlines(listOf(assignment, quiz), assignments + quizzes, now)

        val (unverified, _) = baseline.checkDeadlines(listOf(quiz), quizzes, now)
        assertTrue(unverified.removedDeadlineKeysFrom(baseline).isEmpty())

        val (verified, _) = unverified.checkDeadlines(listOf(quiz), assignments + quizzes, now)
        assertEquals(setOf(assignment.key), verified.removedDeadlineKeysFrom(baseline))
        assertEquals(setOf(quiz.key), verified.retainCourses(emptySet()).removedDeadlineKeysFrom(verified))
    }

    @Test
    fun openingUpdatesAreOnlyAnnouncedWhenTheyChangeCurrentAvailability() {
        val due = now.plusSeconds(3600)
        fun entry(opening: Instant) = deadline("calendar-0-1", due).copy(
            module = "feedback",
            event = CalendarSchedule(1, course.id, 8, "feedback", "Lab", due, null, "", opening),
        )
        val initial = entry(now.plusSeconds(600))
        val (baseline, _) = UpdateBaseline().checkDeadlines(listOf(initial), calendar, now)

        val shifted = entry(now.plusSeconds(900))
        val (afterShift, noUpdate) = baseline.checkDeadlines(listOf(shifted), calendar, now)
        assertTrue(noUpdate.isEmpty())
        assertEquals(mapOf(shifted.key to shifted.opensAt?.epochSecond), afterShift.changedOpeningTimesFrom(baseline))
        val unverified = baseline.checkDeadlines(listOf(shifted), emptySet(), now).first
        assertTrue(unverified.changedOpeningTimesFrom(baseline).isEmpty())

        val opened = entry(now.minusSeconds(60))
        val (afterOpen, openedUpdates) = afterShift.checkDeadlines(listOf(opened), calendar, now)
        val openChange = openedUpdates.single()
        assertEquals(OpeningChange.NOW_OPEN, openChange.openingChange)
        assertEquals(null, openChange.previousDueAt)

        val closedAgain = afterOpen.checkDeadlines(listOf(shifted), calendar, now).second.single()
        assertEquals(OpeningChange.NO_LONGER_OPEN, closedAgain.openingChange)
        assertEquals(shifted.opensAt, closedAgain.announcedOpening)

        val laterDue = shifted.copy(dueAt = due.plusSeconds(600))
        val changedDue = afterShift.checkDeadlines(listOf(laterDue), calendar, now).second.single()
        assertNull(changedDue.announcedOpening)
    }

    @Test
    fun firstGradeReportPerCourseIsQuietAndOnlyNewScoresAreReported() {
        val item = grade(1, "Lab", "-")
        val total = grade(2, "", "10", type = "course")
        val category = grade(3, "Lab total", "-", type = "category")
        val (baseline, initial) = UpdateBaseline().checkGrades(course.id, course.title, report(item, total, category))
        assertTrue(initial.isEmpty())
        assertTrue(baseline.checkGrades(20, "Other course", report(total)).second.isEmpty())

        val graded = item.copy(grade = "<strong>8.5</strong>")
        val updatedTotal = total.copy(grade = "18.5")
        val updatedCategory = category.copy(grade = "8.5")
        val latest = report(graded, updatedTotal, updatedCategory)
        val (updated, changes) = baseline.checkGrades(course.id, course.title, latest)
        assertEquals(listOf(SceleUpdate.GradeChanged(course.id, 1, "Lab", "8.5", course.title)), changes)
        assertTrue(updated.checkGrades(course.id, course.title, latest).second.isEmpty())
        val hidden = updated.checkGrades(course.id, course.title, report(graded.copy(grade = "-"), updatedTotal)).second
        assertEquals(listOf(SceleUpdate.GradeChanged(course.id, 1, "Lab", null, course.title, kind = GradeChange.HIDDEN)), hidden)
    }

    @Test
    fun aCourseTotalChangeDoesNotGenerateAnItemNotification() {
        val original = grade(2, "", "10", type = "course")
        val (baseline, _) = UpdateBaseline().checkGrades(course.id, course.title, report(original))
        val updated = report(original.copy(grade = "12"))

        assertTrue(baseline.checkGrades(course.id, course.title, updated).second.isEmpty())
        assertTrue(updated.publishedGradeValues().isEmpty())
    }

    @Test
    fun keepsActiveGradeNotificationsForUnverifiedReportsAndClearsWithdrawnScores() {
        val courseId = course.id
        val secondCourse = 20L
        val liveGrade = GradeNotificationId(courseId, 1)
        val withdrawnGrade = GradeNotificationId(courseId, 2)
        val missingGrade = GradeNotificationId(courseId, 3)
        val unverifiedGrade = GradeNotificationId(secondCourse, 1)
        val refreshed = report(grade(1, "Lab", "0"), grade(2, "Quiz", "<span>-</span>"))
        val enrolled = setOf(courseId, secondCourse)
        val verified = mapOf(courseId to refreshed.publishedGradeValues())

        assertEquals(liveGrade, GradeNotificationId.fromTag(liveGrade.tag))
        assertNull(GradeNotificationId.fromTag("deadline/activity-1"))
        assertFalse(liveGrade.shouldDismiss(enrolled, verified))
        assertTrue(withdrawnGrade.shouldDismiss(enrolled, verified))
        assertTrue(missingGrade.shouldDismiss(enrolled, verified))
        assertFalse(unverifiedGrade.shouldDismiss(enrolled, verified))
        assertTrue(unverifiedGrade.shouldDismiss(setOf(courseId), verified))
        assertTrue(liveGrade.shouldDismiss(enrolled, mapOf(courseId to emptyMap())))
    }

    @Test
    fun anOldScoreIsDismissedAndAnOldAggregateCardIsRemoved() {
        val lab = grade(1, "Lab", "8")
        val total = grade(2, "", "18", type = "course")
        val (baseline, _) = UpdateBaseline().checkGrades(course.id, course.title, report(lab, total))
        val corrected = report(lab.copy(grade = "9"), total.copy(grade = "<strong>19</strong>"))
        val (_, changes) = baseline.checkGrades(course.id, course.title, corrected)
        val verified = mapOf(course.id to corrected.publishedGradeValues())
        val labTag = GradeNotificationId(course.id, lab.id)
        val previousTotalTag = GradeNotificationId(course.id, total.id)

        assertEquals(listOf(SceleUpdate.GradeChanged(
            course.id, lab.id, "Lab", "9", course.title, kind = GradeChange.CHANGED, previousScore = "8",
        )), changes)
        assertTrue(labTag.shouldDismiss(null, verified, shownScore = "8"))
        assertFalse(labTag.shouldDismiss(null, verified, shownScore = "9"))
        assertFalse(labTag.shouldDismiss(null, verified))
        assertFalse(labTag.shouldDismiss(null, emptyMap(), shownScore = "8"))
        assertTrue(previousTotalTag.shouldDismiss(null, verified))
        assertFalse(labTag.shouldDismiss(null, mapOf(course.id to emptyMap()), announcedHidden = true))
        assertTrue(labTag.shouldDismiss(null, verified, announcedHidden = true))
    }

    @Test
    fun aGradeRemovedFromTheReportKeepsItsNameButNeverShowsItsPreviousScore() {
        val original = grade(7, "Project", "18")
        val (baseline, _) = UpdateBaseline().checkGrades(course.id, course.title, report(original))
        val (updated, changes) = baseline.checkGrades(course.id, course.title, report())
        assertEquals(listOf(SceleUpdate.GradeChanged(course.id, 7, "Project", null, course.title, kind = GradeChange.HIDDEN)), changes)
        assertTrue(updated.checkGrades(course.id, course.title, report()).second.isEmpty())
    }

    @Test
    fun aHiddenPlaceholderWithNoNameKeepsThePreviouslyKnownItemName() {
        val original = grade(7, "Project", "18")
        val (baseline, _) = UpdateBaseline().checkGrades(course.id, course.title, report(original))
        val placeholder = original.copy(name = "", grade = "-")
        val (_, changes) = baseline.checkGrades(course.id, course.title, report(placeholder))
        assertEquals(listOf(SceleUpdate.GradeChanged(course.id, 7, "Project", null, course.title, kind = GradeChange.HIDDEN)), changes)
    }

    @Test
    fun aManualGradeIsTrackedAndAnUnidentifiedSubtotalIsIgnored() {
        val manual = grade(1, "Presentation", "8", type = "manual")
        val subtotal = grade(2, "Practical subtotal", "18", type = "category")
        val (baseline, _) = UpdateBaseline().checkGrades(course.id, course.title, report(manual, subtotal))

        val changedSubtotal = subtotal.copy(grade = "19")
        val unchangedItem = report(manual, changedSubtotal)
        assertTrue(baseline.checkGrades(course.id, course.title, unchangedItem).second.isEmpty())
        assertEquals(mapOf(manual.id to "8"), unchangedItem.publishedGradeValues())

        val corrected = report(manual.copy(grade = "9"), changedSubtotal)
        val changes = baseline.checkGrades(course.id, course.title, corrected).second
        assertEquals(listOf(SceleUpdate.GradeChanged(
            course.id, manual.id, manual.name, "9", course.title, kind = GradeChange.CHANGED, previousScore = "8",
        )), changes)
    }

    @Test
    fun anExamWithoutAMainScoreNamesTheComponentAndIgnoresItsAutomaticSubtotal() {
        val question = grade(1, "No 1", "8", type = "manual").copy(categoryId = 10)
        val subtotal = grade(2, "", "8", type = "category").copy(categoryInstanceId = 10)
        val (baseline, _) = UpdateBaseline().checkGrades(course.id, course.title, examReport(question, subtotal))

        val corrected = examReport(question.copy(grade = "9"), subtotal.copy(grade = "9"))
        val changes = baseline.checkGrades(course.id, course.title, corrected).second

        assertEquals(listOf(SceleUpdate.GradeChanged(
            course.id, question.id, "UTS · No 1", "9", course.title,
            kind = GradeChange.CHANGED, previousScore = "8",
        )), changes)
        assertEquals(mapOf(question.id to "9"), corrected.publishedGradeValues())
    }

    @Test
    fun publishingTheMainExamGradeSuppressesItsComponentsWithoutPretendingTheyWereHidden() {
        val question = grade(1, "No 1", "8", type = "manual").copy(categoryId = 10)
        val main = grade(2, "UTS", "-").copy(categoryId = 10)
        val subtotal = grade(3, "", "8", type = "category").copy(categoryInstanceId = 10)
        val (baseline, _) = UpdateBaseline().checkGrades(course.id, course.title, examReport(question, main, subtotal))

        val published = examReport(question.copy(grade = "9"), main.copy(grade = "75"), subtotal.copy(grade = "9"))
        val (updated, changes) = baseline.checkGrades(course.id, course.title, published)

        assertEquals(listOf(SceleUpdate.GradeChanged(course.id, main.id, "UTS", "75", course.title)), changes)
        assertEquals(mapOf(main.id to "75"), published.publishedGradeValues())

        val hidden = examReport(question.copy(grade = "9"), main.copy(grade = "-"), subtotal.copy(grade = "9"))
        assertEquals(listOf(
            SceleUpdate.GradeChanged(course.id, question.id, "UTS · No 1", "9", course.title),
            SceleUpdate.GradeChanged(course.id, main.id, "UTS", null, course.title, kind = GradeChange.HIDDEN),
        ), updated.checkGrades(course.id, course.title, hidden).second)
    }

    @Test
    fun gradeNotificationsFollowTheSwitchBetweenSeparateMoodleRows() {
        val question = grade(1, "No 1", "8", type = "manual").copy(categoryId = 10)
        val main = grade(2, "UTS", "75").copy(categoryId = 10)
        val (baseline, _) = UpdateBaseline().checkGrades(course.id, course.title, examReport(question))

        val (mainOnly, mainChanges) = baseline.checkGrades(course.id, course.title, examReport(main))
        assertEquals(listOf(SceleUpdate.GradeChanged(course.id, main.id, "UTS", "75", course.title)), mainChanges)

        val (componentsOnly, componentChanges) = mainOnly.checkGrades(course.id, course.title, examReport(question))
        assertEquals(listOf(
            SceleUpdate.GradeChanged(course.id, question.id, "UTS · No 1", "8", course.title),
            SceleUpdate.GradeChanged(course.id, main.id, "UTS", null, course.title, kind = GradeChange.HIDDEN),
        ), componentChanges)
        assertTrue(componentsOnly.checkGrades(course.id, course.title, examReport(question)).second.isEmpty())
    }

    @Test
    fun missingGradeCategoryMetadataDoesNotAnnounceSuppressedComponentsOrAdvanceTheBaseline() {
        val question = grade(1, "No 1", "8", type = "manual").copy(categoryId = 10)
        val main = grade(2, "UTS", "75").copy(categoryId = 10)
        val subtotal = grade(3, "", "75", type = "category").copy(categoryInstanceId = 10)
        val (baseline, _) = UpdateBaseline().checkGrades(course.id, course.title, examReport(question, main, subtotal))
        val updatedMain = main.copy(grade = "80")
        val updatedQuestion = question.copy(grade = "9")
        val missingCategories = report(updatedQuestion, updatedMain, subtotal)
            .copy(hasCategoryMetadata = false)

        val (retained, interim) = baseline.checkGrades(course.id, course.title, missingCategories)
        assertEquals(baseline, retained)
        assertTrue(interim.isEmpty())
        assertTrue(GradeNotificationId(course.id, main.id).shouldDismiss(
            null, mapOf(course.id to missingCategories.publishedGradeValues()), shownScore = "75",
        ))

        val recovered = examReport(updatedQuestion, updatedMain, subtotal)
        assertEquals(listOf(SceleUpdate.GradeChanged(
            course.id, main.id, "UTS", "80", course.title, kind = GradeChange.CHANGED, previousScore = "75",
        )), retained.checkGrades(course.id, course.title, recovered).second)
    }

    @Test
    fun aNamedSubtotalCanNotifyWhenItIsTheOnlyVisibleScoreForTheExam() {
        val question = grade(1, "No 1", "-", type = "manual").copy(categoryId = 10)
        val subtotal = grade(2, "", "70", type = "category").copy(categoryInstanceId = 10)
        val (baseline, _) = UpdateBaseline().checkGrades(course.id, course.title, examReport(question, subtotal))

        val corrected = examReport(question, subtotal.copy(grade = "75"))
        assertEquals(listOf(SceleUpdate.GradeChanged(
            course.id, subtotal.id, "UTS subtotal", "75", course.title,
            kind = GradeChange.CHANGED, previousScore = "70",
        )), baseline.checkGrades(course.id, course.title, corrected).second)
        assertEquals(mapOf(subtotal.id to "75"), corrected.publishedGradeValues())
    }

    @Test
    fun aNestedSubtotalKeepsTheExamAndSectionNames() {
        val subtotal = grade(2, "", "30", type = "category").copy(categoryInstanceId = 11)
        val initial = CourseGradeReport(
            listOf(subtotal), now, categories = mapOf(
                10L to GradeCategory("UTS", null),
                11L to GradeCategory("Practical", 10),
            ),
        )
        val (baseline, _) = UpdateBaseline().checkGrades(course.id, course.title, initial)

        val corrected = initial.copy(items = listOf(subtotal.copy(grade = "35")))
        assertEquals(listOf(SceleUpdate.GradeChanged(
            course.id, subtotal.id, "UTS · Practical subtotal", "35", course.title,
            kind = GradeChange.CHANGED, previousScore = "30",
        )), baseline.checkGrades(course.id, course.title, corrected).second)
    }

    @Test
    fun legacyUntypedScoresOnlyNotifyWhenAnIndividualItemCanBeVerified() {
        val legacy = UpdateBaseline(grades = mapOf(course.id to mapOf(
            1L to GradeStamp("", "8", confirmedItem = false),
            2L to GradeStamp("", "18", confirmedItem = false),
        )))

        val corrected = report(grade(1, "Lab", "9"))
        val changes = legacy.checkGrades(course.id, course.title, corrected).second
        assertEquals(listOf(SceleUpdate.GradeChanged(
            course.id, 1, "Lab", "9", course.title, kind = GradeChange.CHANGED, previousScore = "8",
        )), changes)
    }

    private fun deadline(key: String, dueAt: Instant) = Deadline(key, "Lab", course, "assign", dueAt, null)

    private fun grade(id: Long, title: String, score: String, type: String = "mod") =
        GradeItem(id, title, type, "assign", score, "", "", "")

    private fun report(vararg items: GradeItem) = CourseGradeReport(items.toList(), now)

    private fun examReport(vararg items: GradeItem) =
        CourseGradeReport(items.toList(), now, categories = mapOf(10L to GradeCategory("UTS", null)))
}
