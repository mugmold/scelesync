package app.scelesync.data

import java.time.Instant
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class GradeLayoutTest {
    @Test
    fun preservesMoodleOrderAndNestsRowsUnderTheirNamedCategories() {
        val table = JSONArray(
            """
            [
              {"itemname":{"id":"cat_1_42","class":"level1 column-itemname","content":"Course"}},
              {"itemname":{"id":"cat_2_42","class":"level2 levelodd","content":"<span>Projects &amp; exercises</span>"}},
              {"itemname":{"id":"cat_3_42","class":"level3 leveleven","content":"<strong>Quizzes</strong>"}}
            ]
            """.trimIndent(),
        )
        val ungrouped = grade(10, "mod", 1)
        val nested = grade(11, "mod", 3)
        val quizTotal = grade(12, "category", null, 3)
        val project = grade(13, "manual", 2)
        val projectTotal = grade(14, "category", null, 2)
        val total = grade(15, "course", null, 1)
        val report = CourseGradeReport(
            listOf(ungrouped, nested, quizTotal, project, projectTotal, total),
            Instant.EPOCH,
            gradeCategories(table),
        )

        assertEquals(
            listOf(
                GradeReportRow.Item(ungrouped, 0),
                GradeReportRow.Category(2, "Projects & exercises", 0),
                GradeReportRow.Category(3, "Quizzes", 1),
                GradeReportRow.Item(nested, 2),
                GradeReportRow.Item(quizTotal, 1),
                GradeReportRow.Item(project, 1),
                GradeReportRow.Item(projectTotal, 0),
            ),
            report.rows(),
        )
        assertEquals(report, report.toJson().toCourseGradeReport())
        assertFalse(report.toJson().apply { remove("hasCategoryMetadata") }.toCourseGradeReport().hasCategoryMetadata)
    }

    @Test
    fun infersCategoryGroupsFromSubtotalIdsWhenNamesAreUnavailable() {
        val ungrouped = grade(10, "mod", 1)
        val assignment = grade(11, "mod", 2)
        val subtotal = grade(12, "category", null, 2)
        val report = CourseGradeReport(listOf(ungrouped, assignment, subtotal), Instant.EPOCH)

        assertEquals(
            listOf(
                GradeReportRow.Item(ungrouped, 0),
                GradeReportRow.Category(2, "", 0),
                GradeReportRow.Item(assignment, 1),
                GradeReportRow.Item(subtotal, 0),
            ),
            report.rows(),
        )
    }

    @Test
    fun keepsTopLevelCategoriesWhenTheCourseTotalIsMissing() {
        val assignment = grade(10, "mod", 1)
        val quiz = grade(11, "mod", 2)
        val report = CourseGradeReport(
            listOf(assignment, quiz),
            Instant.EPOCH,
            mapOf(1L to GradeCategory("Assignments", null), 2L to GradeCategory("Quizzes", null)),
        )

        assertEquals(
            listOf(
                GradeReportRow.Category(1, "Assignments", 0),
                GradeReportRow.Item(assignment, 1),
                GradeReportRow.Category(2, "Quizzes", 0),
                GradeReportRow.Item(quiz, 1),
            ),
            report.rows(),
        )
    }

    @Test
    fun showsOnlyPublishedGradesForTheExactActivityAndPrefersTheMainItem() {
        val main = grade(10, "mod", 1).copy(module = "quiz", activityInstanceId = 42, itemNumber = 0)
        val component = main.copy(id = 11, name = "Part A", grade = "<span>20</span>", itemNumber = 1)
        val secondModule = main.copy(id = 12, module = "assign", grade = "75")
        val manual = main.copy(id = 14, type = "manual")
        val mainQuiz = GradeActivity("quiz", 42)
        val report = CourseGradeReport(listOf(main, component, secondModule, manual), Instant.EPOCH)

        assertEquals(listOf(ActivityGrade(main.name, "90", true)), report.activityGrades()[mainQuiz])
        assertEquals(listOf(ActivityGrade(secondModule.name, "75", true)), report.activityGrades()[GradeActivity("assign", 42)])
        assertEquals(report, report.toJson().toCourseGradeReport())

        val withoutMain = report.copy(items = listOf(main.copy(grade = "-"), component, manual))
        assertEquals(mapOf(mainQuiz to listOf(ActivityGrade("Part A", "20", false))), withoutMain.activityGrades())
    }

    private fun grade(id: Long, type: String, categoryId: Long?, instanceId: Long? = null) =
        GradeItem(id, "Item $id", type, "assign", "90", "", "", "", categoryId, instanceId)
}
