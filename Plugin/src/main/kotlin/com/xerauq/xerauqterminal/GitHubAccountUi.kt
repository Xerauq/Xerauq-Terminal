package com.xerauq.xerauqterminal

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal object GitHubAccountUi {

    data class State(
        val visible: Boolean = false,
        val owner: Any? = null,
        val busy: Boolean = false,
        val userCode: String? = null,
        val status: String = "",
        val requestedByGit: Boolean = false
    )

    private val lock = Any()

    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default
    )

    private val hosts = linkedSetOf<Any>()

    private val mutableState =
    MutableStateFlow(State())

    val state = mutableState.asStateFlow()

    private var authorizationJob: Job? = null
    private var activeAttempt: Any? = null

    fun attach(owner: Any) {
        synchronized(lock) {
            hosts.add(owner)

            if (mutableState.value.visible) {
                mutableState.value =
                mutableState.value.copy(
                    owner = owner
                )
            }
        }
    }

    fun detach(owner: Any) {
        synchronized(lock) {
            hosts.remove(owner)

            if (mutableState.value.owner === owner) {
                mutableState.value =
                mutableState.value.copy(
                    owner = hosts.lastOrNull()
                )
            }
        }
    }

    fun open(owner: Any) {
        synchronized(lock) {
            hosts.add(owner)

            mutableState.value =
            mutableState.value.copy(
                visible = true,
                owner = owner
            )
        }
    }

    fun requestSignIn(
        requiredGeneration: Long,
        repositoryPath: String,
        cancel: Cancellation
    ) {
        synchronized(lock) {
            if (cancel.cancelled ||
                !GitHubAuthentication.needsSignIn(requiredGeneration)
            ) {
                return
            }

            val current = mutableState.value

            if (current.busy) {
                mutableState.value = current.copy(
                    requestedByGit = true
                )

                return
            }

            val repositoryName =
            repositoryPath.removePrefix("/")

            mutableState.value = current.copy(
                visible = true,
                owner = current.owner ?: hosts.lastOrNull(),
                requestedByGit = true,
                status = "GitHub authentication required for $repositoryName."
            )
        }
    }

    fun setStatus(owner: Any, status: String) {
        synchronized(lock) {
            if (mutableState.value.owner === owner) {
                mutableState.value =
                mutableState.value.copy(
                    status = status
                )
            }
        }
    }

    fun start(owner: Any) {
        val nextJob = synchronized(lock) {
            val current = mutableState.value

            if (!current.visible ||
                current.owner !== owner ||
                current.busy ||
                GitHubAuthentication.account.value != null
            ) {
                return
            }

            val attempt = Any()
            activeAttempt = attempt

            mutableState.value = current.copy(
                busy = true,
                userCode = null,
                status = ""
            )

            scope.launch(
                start = CoroutineStart.LAZY
            ) {
                var result = ""

                try {
                    GitHubAuthentication.signIn { code ->
                        synchronized(lock) {
                            if (activeAttempt === attempt) {
                                mutableState.value =
                                mutableState.value.copy(
                                    userCode = code
                                )
                            }
                        }
                    }

                    result = "GitHub account connected."
                } catch (e: CancellationException) {
                    throw e
                } catch (e: GitHubAuthentication.Failure) {
                    result = e.message
                    ?: "GitHub authorization failed."
                } catch (_: Exception) {
                    result =
                    "GitHub authorization failed. Try again."
                } finally {
                    synchronized(lock) {
                        if (activeAttempt === attempt) {
                            activeAttempt = null
                            authorizationJob = null

                            val current = mutableState.value

                            val connected =
                            GitHubAuthentication.account.value != null

                            mutableState.value = current.copy(
                                busy = false,
                                userCode = null,
                                status = if (
                                    current.requestedByGit &&
                                    connected
                                ) {
                                    "GitHub account connected. Run your Git command again."
                                } else {
                                    result
                                },
                                requestedByGit =
                                current.requestedByGit && !connected
                            )
                        }
                    }
                }
            }.also {
                authorizationJob = it
            }
        }

        nextJob.start()
    }

    private fun stopLocked() {
        activeAttempt = null

        authorizationJob?.cancel()
        authorizationJob = null

        GitHubAuthentication.cancelAuthorization()
    }

    fun close(
        owner: Any,
        cancelPending: Boolean = true
    ) {
        synchronized(lock) {
            val current = mutableState.value

            if (current.owner !== owner) {
                return
            }

            if (current.busy) {
                if (!cancelPending) {
                    return
                }

                stopLocked()
            }

            mutableState.value = State()
        }
    }

    fun signOut(owner: Any) {
        synchronized(lock) {
            val current = mutableState.value

            if (current.owner !== owner ||
                current.busy
            ) {
                return
            }

            try {
                GitHubAuthentication.signOut()
            } catch (e: GitHubAuthentication.Failure) {
                mutableState.value = current.copy(
                    status = e.message
                    ?: "Unable to sign out of GitHub."
                )

                return
            }

            stopLocked()

            mutableState.value = current.copy(
                busy = false,
                userCode = null,
                status = "Signed out of Xerauq Terminal.",
                requestedByGit = false
            )
        }
    }

    fun reset() {
        synchronized(lock) {
            stopLocked()
            mutableState.value = State()
        }
    }
}
