package app.scelesync.data

internal data class SceleSession(val token: String, val account: Account)

internal data class RestoredSession(val session: SceleSession, val snapshot: DashboardSnapshot?)

internal class SceleSessionRepository(
    private val client: SceleClient,
    private val store: SessionStore,
    private val dashboard: DashboardRepository,
    private val content: CourseContentRepository,
) {
    suspend fun signIn(username: String, password: String): RestoredSession {
        val token = client.signIn(username.trim(), password)
        val account = client.account(token)
        val snapshot = restoreDashboard(StoredSession(token, account.id))
        store.write(token, account.id)
        return RestoredSession(SceleSession(token, account), snapshot?.copy(account = account))
    }

    suspend fun savedCredentials(): StoredSession? = store.read()

    suspend fun restore(credentials: StoredSession): RestoredSession {
        val snapshot = restoreDashboard(credentials)
        val account = snapshot?.account ?: client.account(credentials.token)
        return RestoredSession(SceleSession(credentials.token, account), snapshot)
    }

    // serialize migration with writers of the dashboard snapshot
    suspend fun migrateLegacy(restored: RestoredSession): DashboardSnapshot? {
        val (token, account) = restored.session
        val snapshot = restoreDashboard(StoredSession(token, account.id)) ?: restored.snapshot
        if (snapshot != null) dashboard.save(snapshot)
        content.migrateLegacy(account.id, token)
        store.write(token, account.id)
        return snapshot
    }

    suspend fun signOut() = store.clear()

    private suspend fun restoreDashboard(session: StoredSession): DashboardSnapshot? = try {
        dashboard.restore(session)
    } catch (_: LocalStorageException) {
        null
    }
}
