package com.xerauq.xerauqterminal

import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption

internal object GitHubRepositories {

    private const val PAGE_SIZE = 30
    private const val MAX_REQUESTS = 200
    private const val MAX_REPOSITORIES = 5000

    private val repositoryNamePattern =
    Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")

    data class RepositoryEntry(
        val id: Long,
        val fullName: String,
        val description: String,
        val visibility: String,
        val defaultBranch: String,
        val archived: Boolean,
        val disabled: Boolean,
        val userPull: Boolean?,
        val userPush: Boolean?,
        val installationContents: String
    ) {
        val name: String
        get() = fullName.substringAfterLast('/')

        val cloneUrl: String
        get() = "https://github.com/$fullName.git"

        val webUrl: String
        get() = "https://github.com/$fullName"

        val accessLabel: String
        get() {
            if (disabled) {
                return "Disabled"
            }

            if (userPull == false) {
                return "Read access unavailable"
            }

            if (installationContents == "none") {
                return "App contents access unavailable"
            }

            if (archived) {
                return "Archived"
            }

            if (userPush == true &&
                installationContents == "write"
            ) {
                return "Read and write permissions"
            }

            if (userPull == true &&
                installationContents in setOf(
                    "read",
                    "write"
                )
            ) {
                return "Read access"
            }

            return "Access not fully determined"
        }

        val cloneAvailable: Boolean
        get() =
        !disabled &&
        userPull != false &&
        installationContents != "none"
    }

    data class Catalog(
        val generation: Long,
        val login: String,
        val repositories: List<RepositoryEntry>,
        val installationCount: Int,
        val suspendedInstallations: Int
    )

    private data class Installation(
        val id: Long,
        val contents: String,
        val suspended: Boolean
    )

    private fun checkAccount(
        generation: Long,
        cancel: Cancellation
    ) {
        if (cancel.cancelled) {
            throw GitHubAuthentication.Failure(
                "Repository request cancelled."
            )
        }

        if (!GitHubAuthentication.isCurrentAccount(
                generation
            )
        ) {
            throw GitHubAuthentication.Failure(
                "The GitHub account changed. Refresh the repository list."
            )
        }
    }

    private fun safeText(
        value: String,
        limit: Int
    ): String {
        return RemoteSyntax.safe(
            value.take(limit)
        )
    }

    private fun permission(
        permissions: JSONObject?,
        key: String
    ): Boolean? {
        return permissions?.opt(key) as? Boolean
    }

    private fun parseRepository(
        item: JSONObject,
        installation: Installation
    ): RepositoryEntry {
        val id = item.optLong(
            "id",
            -1L
        )

        val fullName = item.optString(
            "full_name",
            ""
        )

        if (id <= 0L ||
            fullName.length > 300 ||
            !repositoryNamePattern.matches(
                fullName
            ) ||
            fullName.split('/').any {
                it == "." || it == ".."
            }
        ) {
            throw GitHubAuthentication.Failure(
                "GitHub returned invalid repository metadata."
            )
        }

        val visibility = when (
            item.optString("visibility")
        ) {
            "public" -> "Public"
            "private" -> "Private"
            "internal" -> "Internal"

            else -> {
                val privateFlag =
                item.opt("private") as? Boolean

                if (privateFlag == true) {
                    "Private"
                } else if (privateFlag == false) {
                    "Public"
                } else {
                    "Unknown"
                }
            }
        }

        val permissions =
        item.optJSONObject("permissions")

        val description =
        if (item.isNull("description")) {
            ""
        } else {
            safeText(
                item.optString("description"),
                600
            )
        }

        return RepositoryEntry(
            id = id,
            fullName = fullName,
            description = description,
            visibility = visibility,
            defaultBranch = safeText(
                item.optString(
                    "default_branch",
                    ""
                ),
                250
            ),
            archived = item.optBoolean(
                "archived",
                false
            ),
            disabled = item.optBoolean(
                "disabled",
                false
            ),
            userPull = permission(
                permissions,
                "pull"
            ),
            userPush = permission(
                permissions,
                "push"
            ),
            installationContents =
            installation.contents
        )
    }

    fun load(
        cancel: Cancellation
    ): Catalog {
        val generation =
        GitHubAuthentication.currentGeneration()

        val login =
        GitHubAuthentication.account.value
        ?: throw GitHubAuthentication.Failure(
            "Connect your GitHub account first."
        )

        checkAccount(
            generation,
            cancel
        )

        var requests = 0

        fun requestPage(
            installationId: Long?,
            page: Int
        ): JSONObject {
            checkAccount(
                generation,
                cancel
            )

            if (requests >= MAX_REQUESTS ||
                page > MAX_REQUESTS
            ) {
                throw GitHubAuthentication.Failure(
                    "The repository listing exceeded the request limit. The incomplete list was not displayed."
                )
            }

            requests++

            return GitHubAuthentication.repositoryPage(
                installationId = installationId,
                page = page,
                expectedGeneration = generation,
                cancel = cancel
            )
        }

        val installations =
        linkedMapOf<Long, Installation>()

        var installationPage = 1

        while (true) {
            val response = requestPage(
                null,
                installationPage
            )

            val entries =
            response.optJSONArray("installations")
            ?: throw GitHubAuthentication.Failure(
                "GitHub returned an invalid installation listing."
            )

            for (i in 0 until entries.length()) {
                checkAccount(
                    generation,
                    cancel
                )

                val item = entries.optJSONObject(i)
                ?: throw GitHubAuthentication.Failure(
                    "GitHub returned invalid installation metadata."
                )

                val id = item.optLong(
                    "id",
                    -1L
                )

                if (id <= 0L) {
                    throw GitHubAuthentication.Failure(
                        "GitHub returned an invalid installation identifier."
                    )
                }

                val permissions =
                item.optJSONObject("permissions")

                val contents = when (
                    permissions?.optString("contents")
                ) {
                    "read" -> "read"
                    "write" -> "write"

                    else ->
                    if (permissions != null &&
                        !permissions.has("contents")
                    ) {
                        "none"
                    } else {
                        "unknown"
                    }
                }

                installations[id] = Installation(
                    id = id,
                    contents = contents,
                    suspended = !item.isNull(
                        "suspended_at"
                    )
                )
            }

            if (entries.length() < PAGE_SIZE) {
                break
            }

            installationPage++
        }

        val repositories =
        linkedMapOf<Long, RepositoryEntry>()

        var suspended = 0

        for (installation in installations.values) {
            checkAccount(
                generation,
                cancel
            )

            if (installation.suspended) {
                suspended++
                continue
            }

            var page = 1

            while (true) {
                val response = requestPage(
                    installation.id,
                    page
                )

                val entries =
                response.optJSONArray("repositories")
                ?: throw GitHubAuthentication.Failure(
                    "GitHub returned an invalid repository listing."
                )

                for (i in 0 until entries.length()) {
                    checkAccount(
                        generation,
                        cancel
                    )

                    val item =
                    entries.optJSONObject(i)
                    ?: throw GitHubAuthentication.Failure(
                        "GitHub returned invalid repository metadata."
                    )

                    val repository = parseRepository(
                        item,
                        installation
                    )

                    repositories[repository.id] =
                    repository

                    if (repositories.size >
                        MAX_REPOSITORIES
                    ) {
                        throw GitHubAuthentication.Failure(
                            "The repository listing exceeded the supported size. The incomplete list was not displayed."
                        )
                    }
                }

                if (entries.length() < PAGE_SIZE) {
                    break
                }

                page++
            }
        }

        checkAccount(
            generation,
            cancel
        )

        return Catalog(
            generation = generation,
            login = login,
            repositories =
            repositories.values.sortedWith(
                compareBy<RepositoryEntry> {
                    it.fullName.lowercase(
                        java.util.Locale.ROOT
                    )
                }.thenBy {
                    it.id
                }
            ),
            installationCount =
            installations.size,
            suspendedInstallations =
            suspended
        )
    }

    fun cloneCommand(
        catalog: Catalog,
        repository: RepositoryEntry,
        project: String,
        destination: String
    ): String {
        require(
            GitHubAuthentication.isCurrentAccount(
                catalog.generation
            )
        ) {
            "The GitHub account changed. Refresh the repository list."
        }

        require(
            catalog.repositories.any {
                it.id == repository.id &&
                it.fullName == repository.fullName
            }
        ) {
            "The selected repository is unavailable."
        }

        require(repository.cloneAvailable) {
            "Repository clone access is unavailable."
        }

        val path = destination.trim()

        require(
            path.isNotBlank() &&
            path.length <= 4096 &&
            path.none { it.isISOControl() }
        ) {
            "Enter a valid destination folder."
        }

        val requested = File(path)

        val target =
        if (requested.isAbsolute) {
            requested
        } else {
            File(project, path)
        }

        require(
            target.name.isNotBlank() &&
            target.name != "." &&
            target.name != ".."
        ) {
            "Choose a new destination folder."
        }

        val parent =
        target.absoluteFile.parentFile
        ?.canonicalFile
        ?: error(
            "Invalid destination parent directory."
        )

        require(parent.isDirectory) {
            "The destination parent directory must already exist."
        }

        require(parent.canWrite()) {
            "The destination parent directory is not writable."
        }

        val finalDestination = File(
            parent,
            target.name
        )

        require(
            Files.notExists(
                finalDestination.toPath(),
                LinkOption.NOFOLLOW_LINKS
            )
        ) {
            "The destination already exists or cannot be verified. Choose a new folder."
        }

        return "git clone " +
        shellQuote(repository.cloneUrl) +
        " " +
        shellQuote(
            finalDestination.absolutePath
        )
    }
}
