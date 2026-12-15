package app.scelesync.data

internal fun List<Assignment>.retainEnrolledCourses(courses: List<Course>): List<Assignment> {
    val enrolled = courses.associateBy(Course::id)
    return mapNotNull { assignment ->
        enrolled[assignment.course.id]?.let { assignment.copy(course = it) }
    }
}

internal fun AssignmentFeed.reconcileWith(previous: List<Assignment>): List<Assignment> {
    val freshIds = items.mapTo(HashSet(), Assignment::moduleId)
    val retained = previous.filter { assignment ->
        assignment.course.id !in verifiedCourseIds &&
            assignment.moduleId !in inaccessibleModuleIds &&
            assignment.moduleId !in freshIds
    }
    return items.filterNot { it.moduleId in inaccessibleModuleIds } + retained
}
