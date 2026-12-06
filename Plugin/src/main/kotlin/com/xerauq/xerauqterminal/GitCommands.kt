package com.xerauq.xerauqterminal

import org.eclipse.jgit.api.Git
import org.eclipse.jgit.api.CreateBranchCommand.SetupUpstreamMode
import org.eclipse.jgit.api.errors.EmptyCommitException
import org.eclipse.jgit.errors.NoRemoteRepositoryException
import org.eclipse.jgit.storage.file.FileRepositoryBuilder
import org.eclipse.jgit.lib.Constants
import org.eclipse.jgit.lib.FileMode
import org.eclipse.jgit.lib.Repository
import org.eclipse.jgit.lib.RepositoryState
import org.eclipse.jgit.diff.ContentSource
import org.eclipse.jgit.diff.DiffEntry
import org.eclipse.jgit.diff.DiffFormatter
import org.eclipse.jgit.dircache.DirCacheIterator
import org.eclipse.jgit.patch.FileHeader
import org.eclipse.jgit.treewalk.AbstractTreeIterator
import org.eclipse.jgit.treewalk.CanonicalTreeParser
import org.eclipse.jgit.treewalk.EmptyTreeIterator
import org.eclipse.jgit.treewalk.FileTreeIterator
import org.eclipse.jgit.treewalk.TreeWalk
import org.eclipse.jgit.treewalk.filter.TreeFilter
import org.eclipse.jgit.fnmatch.FileNameMatcher
import org.eclipse.jgit.util.QuotedString
import org.eclipse.jgit.util.io.NullOutputStream
import java.io.OutputStream
import java.io.File
import kotlin.math.roundToInt

/** Explicit CLI subset backed by the same JGit version CodeAssist uses. */
internal object GitCommands {
    private fun path(cwd: File, s: String) = File(s).let { if (it.isAbsolute) it else File(cwd, s) }
    private data class DiffStatRow(
        val path: String,
        val additions: Long,
        val deletions: Long,
        val binarySizes: Pair<Long, Long>? = null
    )

    // Ordinary Git diffs compare tracked index entries
    // against the working tree, excluding untracked files.
    private val trackedDiffPaths = object : TreeFilter() {
        override fun include(walker: TreeWalk): Boolean {
            return walker.getRawMode(0) != FileMode.TYPE_MISSING
        }

        override fun shouldBeRecursive(): Boolean = true

        override fun clone(): TreeFilter = this
    }

    private data class DiffPathSpec(
        val path: String,
        val directoryOnly: Boolean,
        val wildcardPrefix: String = "",
        val matcher: FileNameMatcher? = null
    )

    private fun diffPathFilter(
        repository: Repository,
        cwd: File,
        paths: List<String>,
        cached: Boolean
    ): TreeFilter {
        if (paths.isEmpty()) {
            return if (cached) TreeFilter.ALL else trackedDiffPaths
        }

        val base = repository.workTree.canonicalFile.toPath()
        val logicalBase = repository.workTree.absoluteFile.toPath().normalize()
        val working = cwd.canonicalFile.toPath()

        fun relativePath(value: String): String {
            val requested = File(value)

            val absolute = if (requested.isAbsolute) {
                requested.toPath().normalize()
            } else {
                working.resolve(requested.toPath()).normalize()
            }

            val root = when {
                absolute.startsWith(base) -> base
                absolute.startsWith(logicalBase) -> logicalBase
                else -> error("Path outside repository: $value")
            }

            return root.relativize(absolute)
            .toString()
            .replace(File.separatorChar, '/')
        }

        val specs = paths.map { raw ->
            require(raw.isNotEmpty() && raw.none { it.isISOControl() }) {
                "Invalid git diff path."
            }

            require(!raw.startsWith(":")) {
                "Git pathspec magic is not supported: $raw"
            }

            val relative = relativePath(raw)
            val directoryOnly = raw.endsWith("/")
            val wildcardIndex = raw.indexOfFirst { it in "*?[" }

            if (wildcardIndex < 0) {
                DiffPathSpec(relative, directoryOnly)
            } else {
                val separator = raw.lastIndexOf('/', wildcardIndex)

                val prefix = if (separator < 0) {
                    "."
                } else {
                    raw.substring(0, separator + 1)
                }

                val wildcard = raw.substring(separator + 1)

                require(wildcard.split('/').none { it == "." || it == ".." }) {
                    "Directory navigation must precede the wildcard pattern: $raw"
                }

                val matcher = try {
                    FileNameMatcher(wildcard, null)
                } catch (e: org.eclipse.jgit.errors.InvalidPatternException) {
                    throw IllegalArgumentException(
                        "Invalid wildcard pattern: $raw",
                        e
                    )
                }

                DiffPathSpec(
                    path = relative,
                    directoryOnly = directoryOnly,
                    wildcardPrefix = relativePath(prefix),
                    matcher = matcher
                )
            }
        }

        if (specs.any { it.path.isEmpty() }) {
            return if (cached) TreeFilter.ALL else trackedDiffPaths
        }

        return object : TreeFilter() {
            override fun include(walker: TreeWalk): Boolean {
                if (!cached && !trackedDiffPaths.include(walker)) {
                    return false
                }

                val current = walker.pathString
                val subtree = walker.isSubtree

                return specs.any { spec ->
                    val literalMatch =
                    (current == spec.path &&
                        (!spec.directoryOnly || subtree)) ||
                    current.startsWith(spec.path + "/") ||
                    (subtree && spec.path.startsWith(current + "/"))

                    if (literalMatch) {
                        true
                    } else if (spec.matcher == null) {
                        false
                    } else {
                        val prefix = spec.wildcardPrefix

                        val insidePrefix =
                        prefix.isEmpty() ||
                        current.startsWith(prefix + "/")

                        if (subtree) {
                            insidePrefix ||
                            current == prefix ||
                            prefix.startsWith(current + "/")
                        } else if (!insidePrefix) {
                            false
                        } else {
                            val candidate = if (prefix.isEmpty()) {
                                current
                            } else {
                                current.substring(prefix.length + 1)
                            }

                            val matcher = FileNameMatcher(spec.matcher)
                            matcher.append(candidate)
                            matcher.isMatch()
                        }
                    }
                }
            }

            override fun shouldBeRecursive(): Boolean = true

            override fun clone(): TreeFilter = this
        }
    }

    private fun printDiffStat(
        repository: Repository,
        cached: Boolean,
        pathFilter: TreeFilter,
        out: ToolOutput,
        cancel: Cancellation
    ): Int {
        val rows = mutableListOf<DiffStatRow>()

        DiffFormatter(NullOutputStream.INSTANCE).use { formatter ->
            formatter.setRepository(repository)

            formatter.setPathFilter(pathFilter)

            val index = repository.readDirCache()

            val oldTree: AbstractTreeIterator =
            if (cached) {
                val head = repository.resolve(
                    Constants.HEAD + "^{tree}"
                )

                if (head == null) {
                    EmptyTreeIterator()
                } else {
                    CanonicalTreeParser().apply {
                        repository.newObjectReader().use { reader ->
                            reset(reader, head)
                        }
                    }
                }
            } else {
                DirCacheIterator(index)
            }

            val newTree: AbstractTreeIterator =
            if (cached) {
                DirCacheIterator(index)
            } else {
                FileTreeIterator(repository)
            }

            val entries = formatter.scan(
                oldTree,
                newTree
            )

            val oldSource = ContentSource.create(
                repository.newObjectReader()
            )

            val newSource =
            if (cached) {
                ContentSource.create(
                    repository.newObjectReader()
                )
            } else {
                ContentSource.create(
                    FileTreeIterator(repository)
                )
            }

            val sources = ContentSource.Pair(
                oldSource,
                newSource
            )

            try {
                for (entry in entries) {
                    if (cancel.cancelled) {
                        return 1
                    }

                    val path = when (entry.changeType) {
                        DiffEntry.ChangeType.DELETE ->
                        QuotedString.GIT_PATH.quote(
                            entry.oldPath
                        )

                        DiffEntry.ChangeType.RENAME,
                        DiffEntry.ChangeType.COPY ->
                        QuotedString.GIT_PATH.quote(
                            entry.oldPath
                        ) + " => " +
                        QuotedString.GIT_PATH.quote(
                            entry.newPath
                        )

                        else ->
                        QuotedString.GIT_PATH.quote(
                            entry.newPath
                        )
                    }

                    val header =
                    formatter.toFileHeader(entry)

                    if (header.patchType != FileHeader.PatchType.UNIFIED) {
                        val oldSize =
                        if (entry.oldMode == FileMode.MISSING) {
                            0L
                        } else {
                            sources.size(
                                DiffEntry.Side.OLD,
                                entry
                            )
                        }

                        val newSize =
                        if (entry.newMode == FileMode.MISSING) {
                            0L
                        } else {
                            sources.size(
                                DiffEntry.Side.NEW,
                                entry
                            )
                        }

                        rows.add(
                            DiffStatRow(
                                path = path,
                                additions = 0L,
                                deletions = 0L,
                                binarySizes = oldSize to newSize
                            )
                        )
                    } else {
                        var additions = 0L
                        var deletions = 0L

                        for (edit in header.toEditList()) {
                            additions += edit.lengthB.toLong()
                            deletions += edit.lengthA.toLong()
                        }

                        rows.add(
                            DiffStatRow(
                                path = path,
                                additions = additions,
                                deletions = deletions
                            )
                        )
                    }
                }
            } finally {
                sources.close()
            }
        }

        if (cancel.cancelled) {
            return 1
        }

        if (rows.isEmpty()) {
            return 0
        }

        val totalAdditions =
        rows.sumOf { it.additions }

        val totalDeletions =
        rows.sumOf { it.deletions }

        val maxChanges = rows.maxOf {
            it.additions + it.deletions
        }

        val pathWidth = rows.maxOf {
            it.path.length
        }.coerceAtMost(70)

        val countWidth = maxChanges
        .toString()
        .length

        for (row in rows) {
            if (cancel.cancelled) {
                return 1
            }

            val displayPath =
            if (row.path.length > pathWidth) {
                "..." + row.path.takeLast(
                    pathWidth - 3
                )
            } else {
                row.path
            }

            val name =
            displayPath.padEnd(pathWidth)

            val binary = row.binarySizes

            if (binary != null) {
                out.print(
                    " $name | Bin ${binary.first} -> ${binary.second} bytes\n"
                )

                continue
            }

            val changes =
            row.additions + row.deletions

            val graphWidth =
            if (changes == 0L) {
                0
            } else if (maxChanges <= 40L) {
                changes.toInt()
            } else {
                (
                    changes.toDouble() /
                    maxChanges.toDouble() * 40.0
                ).roundToInt().coerceIn(
                    1,
                    40
                )
            }

            val plusWidth = when {
                graphWidth == 0 -> 0

                row.additions == 0L -> 0

                row.deletions == 0L -> graphWidth

                graphWidth == 1 ->
                if (row.additions >= row.deletions) {
                    1
                } else {
                    0
                }

                else ->
                (
                    row.additions.toDouble() /
                    changes.toDouble() *
                    graphWidth.toDouble()
                ).roundToInt().coerceIn(
                    1,
                    graphWidth - 1
                )
            }

            val minusWidth =
            graphWidth - plusWidth

            val graph =
            "+".repeat(plusWidth) +
            "-".repeat(minusWidth)

            val count =
            changes.toString().padStart(
                countWidth
            )

            val suffix =
            if (graph.isEmpty()) {
                ""
            } else {
                " $graph"
            }

            out.print(
                " $name | $count$suffix\n"
            )
        }

        val summary = mutableListOf(
            "${rows.size} ${if (rows.size == 1) "file" else "files"} changed"
        )

        if (totalAdditions > 0L) {
            summary.add(
                "$totalAdditions ${if (totalAdditions == 1L) "insertion" else "insertions"}(+)"
            )
        }

        if (totalDeletions > 0L) {
            summary.add(
                "$totalDeletions ${if (totalDeletions == 1L) "deletion" else "deletions"}(-)"
            )
        }

        out.print(
            " ${summary.joinToString(", ")}\n"
        )

        return 0
    }

    fun run(cwd: File, input: List<String>, out: ToolOutput, cancel: Cancellation): Int {
        return try {
            runInternal(cwd, input, out, cancel)
        } catch (e: Exception) {
            val repositoryUnavailable =
            generateSequence<Throwable>(e) { it.cause }
            .take(16)
            .any { it is NoRemoteRepositoryException }

            if (repositoryUnavailable && !cancel.cancelled) {
                out.error(
                    "git: Remote repository not found or access denied. Verify the repository URL and ensure your Git credentials have permission to access it.\n"
                )

                1
            } else {
                throw e
            }
        }
    }

    private fun runInternal(cwd: File, input: List<String>, out: ToolOutput, cancel: Cancellation): Int {
        var root = cwd;
        var args = input
        while (args.firstOrNull() == "-C") {
            require(args.size >= 2); root = path(root, args[1]); args = args.drop(2)
        }
        require(root.isDirectory) { "Not a directory: $root" }
        val cmd = args.firstOrNull() ?: "help";
        val a = args.drop(1)
        when (cmd) {
            "help", "--help" -> {
                out.print("JGit command subset\n  git init [DIR]\n  git clone URL [DIR]\n  git status [--short]\n  git add FILE... | git add . | git add -A\n  git commit [--allow-empty] -m MESSAGE\n    Normal commits require staged changes.\n    --allow-empty explicitly permits an empty commit.\n  git commit --amend [--allow-empty] [--reset-author] [--no-edit | -m MESSAGE]\n    --amend replaces the latest commit and preserves its original author.\n    --reset-author uses the current committer identity and timestamp as the author.\n    --no-edit preserves the previous commit message.\n    Amending without -m preserves the previous message automatically.\n  git log [-n COUNT] [--oneline]\n  git diff [--cached|--staged] [--stat] [-- PATH...]\n    --stat displays changed files and insertion/deletion totals.\n    Use -- followed by one or more files, directories or quoted wildcard patterns to restrict the diff.\n    Paths are relative to the current directory or git -C directory.\n  git branch [NAME]\n  git checkout [-b] BRANCH | git switch [-c] BRANCH\n  git remote [-v] | git remote add NAME URL\n  git config [--local] KEY [VALUE]\n  git fetch [REMOTE]\n  git pull [REMOTE [BRANCH]]\n  git push [-u] [REMOTE [BRANCH]]\n  git -C DIRECTORY <command>\nGit is JGit, not the full native Git CLI.\nGitHub HTTPS authentication is available through Tools > GitHub account.\nThe GitHub account dialog opens automatically when Git requests GitHub credentials and sign-in is required.\nAfter connecting your account, rerun the original Git command.\nSign in with GitHub and authorize the repositories you want to manage.\nTools > GitHub account > Browse repositories displays authorized repositories, permissions and default branches, and supports cloning into a new terminal tab.\nAuthentication is shared across local terminal projects, but each Git command resolves its own repository.\nGitHub authentication is saved using Android Keystore-backed encryption and is not written to project files.\nGit SSH authentication is available through Tools > Git SSH authentication.\nConfigure the SSH hostname, username, port, verified server fingerprint and private key before using an SSH remote.\nSupported SSH URL examples: git@github.com:OWNER/REPOSITORY.git and ssh://USER@HOST:PORT/REPOSITORY.git.\nSSH passphrases are retained in memory only. Use Lock Git SSH to remove the configured credentials.\nOther HTTPS Git servers may require separate authentication.\n"); return 0
            }

            "version", "--version" -> {
                out.print("JGit 6.10.1 (CodeAssist host)\n"); return 0
            }

            "init" -> {
                require(a.size <= 1);
                val dir = a.firstOrNull()?.let { path(root, it) } ?: root; Git.init().setDirectory(dir).call()
                .use { out.print("Initialized repository in ${it.repository.directory}\n") }; return 0
            }

            "clone" -> {
                require(a.size in 1..2 && !a[0].startsWith("-")) { "Usage: git clone URL [DIR]" }
                val dest = a.getOrNull(1) ?: a[0].trimEnd('/').substringAfterLast('/').substringAfterLast(':')
                .removeSuffix(".git")
                require(dest.isNotBlank());
                val dir = path(root, dest); out.print("Cloning into '$dir'...\n")
                Git.cloneRepository().setURI(a[0]).setDirectory(dir).setTimeout(30)
                .setTransportConfigCallback(GitHubTransport.callback(cancel))
                .call()
                .use { out.print("Clone complete.\n") }; return 0
            }
        }
        val builder = FileRepositoryBuilder()
        .findGitDir(root)

        if (builder.gitDir == null) {
            out.error(
                "Not a git repository (or any of the parent directories): .git\n"
            )
            return 1
        }

        val repo = builder
        .setMustExist(true)
        .build()

        repo.use { repository ->
            Git(repository).use { git ->
                val r = git.repository
                fun pattern(s: String): String {
                    val f = path(root, s).canonicalFile.toPath();
                    val base =
                    r.workTree.canonicalFile.toPath(); require(f.startsWith(base)) { "Path outside repository: $s" }; return base.relativize(
                        f
                    ).toString().replace(File.separatorChar, '/').ifEmpty { "." }
                }
                return when (cmd) {
                    "status" -> {
                        require(a.all { it == "--short" || it == "-s" });
                        val status = git.status().call();
                        val short = a.isNotEmpty()
                        if (!short) out.print("On branch ${r.branch}\n")
                        val files = sortedSetOf<String>().apply {
                            addAll(status.added); addAll(status.changed); addAll(status.removed); addAll(status.modified); addAll(
                                status.missing
                            ); addAll(status.untracked); addAll(status.conflicting)
                        }
                        files.forEach { f ->
                            val x = when (f) {
                                in status.conflicting -> 'U'; in status.added -> 'A'; in status.changed -> 'M'; in status.removed -> 'D'; else -> ' '
                            };
                            val y = when (f) {
                                in status.conflicting -> 'U'; in status.modified -> 'M'; in status.missing -> 'D'; else -> ' '
                            }; out.print(if (f in status.untracked) "?? $f\n" else "$x$y $f\n")
                        }
                        if (files.isEmpty() && !short) out.print("nothing to commit, working tree clean\n"); 0
                    }

                    "add" -> {
                        require(a.isNotEmpty()); require(a.all { !it.startsWith("-") || it == "-A" || it == "--all" || it == "-u" }) { "Unsupported git add option" }
                        val update = a.contains("-u");
                        val all = a.contains("-A") || a.contains("--all")
                        val paths = a.filterNot { it.startsWith("-") }.ifEmpty { listOf(".") }.map(::pattern)
                        if (!update) git.add().apply { paths.forEach { addFilepattern(it) } }.call()
                        if (update || all || paths.contains(".")) git.add().setUpdate(true)
                        .apply { paths.forEach { addFilepattern(it) } }.call(); 0
                    }

                    "commit" -> {
                        val usage = "Usage: git commit [--allow-empty] -m MESSAGE | git commit --amend [--allow-empty] [--reset-author] [--no-edit | -m MESSAGE]"
                        var amend = false
                        var resetAuthor = false
                        var noEdit = false
                        var allowEmpty = false
                        var message: String? = null
                        var i = 0

                        while (i < a.size) {
                            when (a[i]) {
                                "--amend" -> amend = true
                                "--reset-author" -> resetAuthor = true
                                "--no-edit" -> noEdit = true
                                "--allow-empty" -> allowEmpty = true
                                "-m" -> {
                                    require(message == null) { "Multiple commit messages are not supported" }
                                    i++
                                    message = a.getOrNull(i) ?: error("Missing commit message after -m")
                                }
                                else -> error("Unsupported git commit option: ${a[i]}\n$usage")
                            }
                            i++
                        }

                        require(!resetAuthor || amend) { "--reset-author requires --amend" }
                        require(!noEdit || amend) { "--no-edit requires --amend" }
                        require(!noEdit || message == null) { "--no-edit cannot be combined with -m" }
                        require(amend || message != null) { usage }

                        val commitMessage = message ?: run {
                            val head = r.resolve(Constants.HEAD + "^{commit}")
                            ?: error("Cannot amend a repository without an existing commit")

                            org.eclipse.jgit.revwalk.RevWalk(r).use { walk ->
                                walk.parseCommit(head).fullMessage
                            }
                        }

                        val repositoryState = r.repositoryState

                        val completingMerge =
                        repositoryState == RepositoryState.MERGING_RESOLVED ||
                        (
                            (
                                repositoryState == RepositoryState.REBASING_INTERACTIVE ||
                                repositoryState == RepositoryState.REBASING_MERGE
                            ) &&
                            !r.readMergeHeads().isNullOrEmpty()
                        )

                        val permitEmpty =
                        allowEmpty || amend || completingMerge

                        if (!permitEmpty &&
                            r.resolve(Constants.HEAD + "^{commit}") == null &&
                            r.readDirCache().entryCount == 0
                        ) {
                            out.error(
                                "Nothing to commit. Stage your changes with git add, or use --allow-empty to create an intentional empty commit.\n"
                            )
                            return 1
                        }

                        val commit = git.commit()
                        .setAmend(amend)
                        .setAllowEmpty(permitEmpty)
                        .setMessage(commitMessage)

                        if (resetAuthor) {
                            val identity = org.eclipse.jgit.lib.PersonIdent(r)
                            commit.setAuthor(identity)
                            commit.setCommitter(identity)
                        }

                        val c = try {
                            commit.call()
                        } catch (_: EmptyCommitException) {
                            out.error(
                                "Nothing to commit. Stage your changes with git add, or use --allow-empty to create an intentional empty commit.\n"
                            )
                            return 1
                        }

                        out.print("[${r.branch} ${c.name.take(7)}] ${c.shortMessage}\n")
                        0
                    }

                    "log" -> {
                        var count = 20;
                        var one = false;
                        var i = 0
                        while (i < a.size) {
                            when (a[i]) {
                                "--oneline" -> one = true; "-n" -> {
                                    i++; count = a.getOrNull(i)?.toIntOrNull() ?: error("Missing count")
                                }; else -> error("Unsupported log option: ${a[i]}")
                            }; i++
                        }
                        require(count in 1..1000); git.log().setMaxCount(count).call()
                        .forEach { c -> out.print(if (one) "${c.name.take(7)} ${c.shortMessage}\n" else "commit ${c.name}\nAuthor: ${c.authorIdent.name} <${c.authorIdent.emailAddress}>\n\n    ${c.fullMessage.trim()}\n\n") }; 0
                    }

                    "diff" -> {
                        val separator = a.indexOf("--")

                        val options = if (separator < 0) {
                            a
                        } else {
                            a.take(separator)
                        }

                        val paths = if (separator < 0) {
                            emptyList()
                        } else {
                            a.drop(separator + 1)
                        }

                        require(
                            options.all {
                                it == "--cached" ||
                                it == "--staged" ||
                                it == "--stat"
                            }
                        ) {
                            "Usage: git diff [--cached|--staged] [--stat] [-- PATH...]"
                        }

                        val cached =
                        options.contains("--cached") ||
                        options.contains("--staged")

                        val pathFilter = diffPathFilter(
                            r,
                            root,
                            paths,
                            cached
                        )

                        if (options.contains("--stat")) {
                            printDiffStat(
                                r,
                                cached,
                                pathFilter,
                                out,
                                cancel
                            )
                        } else {
                            val stream = object : OutputStream() {
                                override fun write(b: Int) {
                                    out.bytes(byteArrayOf(b.toByte()))
                                }

                                override fun write(b: ByteArray, off: Int, len: Int) {
                                    out.bytes(b.copyOfRange(off, off + len))
                                }
                            }

                            val diff = git.diff()
                            .setCached(cached)
                            .setOutputStream(stream)
                            .setPathFilter(pathFilter)

                            if (cached &&
                                r.resolve(Constants.HEAD + "^{tree}") == null
                            ) {
                                diff.setOldTree(
                                    EmptyTreeIterator()
                                )
                            }

                            if (cancel.cancelled) {
                                1
                            } else {
                                diff.call()
                                if (cancel.cancelled) 1 else 0
                            }
                        }
                    }

                    "branch" -> {
                        require(a.size <= 1); if (a.isEmpty()) git.branchList().call().forEach { b ->
                            val name =
                            b.name.removePrefix(Constants.R_HEADS); out.print("${if (name == r.branch) "*" else " "} $name\n")
                        } else {
                            require(!a[0].startsWith("-")); git.branchCreate().setName(a[0]).call()
                        }; 0
                    }

                    "checkout", "switch" -> {
                        val create =
                        a.firstOrNull() == "-b" ||
                        a.firstOrNull() == "-c"

                        require(
                            a.size == if (create) 2 else 1
                        ) {
                            "Usage: git checkout [-b] BRANCH | git switch [-c] BRANCH"
                        }

                        val name = a.last()

                        require(!name.startsWith("-")) {
                            "Invalid branch name: $name"
                        }

                        val checkout = git.checkout()
                        .setName(name)
                        .setCreateBranch(create)

                        var trackingRemote: String? = null

                        if (!create &&
                            r.resolve(name) == null &&
                            Repository.isValidRefName(
                                Constants.R_HEADS + name
                            )
                        ) {
                            val candidates =
                            r.config.getSubsections("remote")
                            .mapNotNull { remote ->
                                val refName =
                                Constants.R_REMOTES +
                                remote + "/" + name

                                val ref = r.exactRef(refName)

                                if (ref != null &&
                                    !ref.isSymbolic &&
                                    ref.objectId != null
                                ) {
                                    remote to refName
                                } else {
                                    null
                                }
                            }

                            val preferredRemote =
                            r.config.getString(
                                "checkout",
                                null,
                                "defaultRemote"
                            )

                            val selected = when {
                                candidates.size == 1 ->
                                candidates.first()

                                candidates.size > 1 ->
                                candidates.firstOrNull {
                                    it.first == preferredRemote
                                } ?: error(
                                    "Branch '$name' exists on multiple remotes. Configure checkout.defaultRemote before switching."
                                )

                                else -> null
                            }

                            if (selected != null) {
                                checkout
                                .setCreateBranch(true)
                                .setStartPoint(selected.second)
                                .setUpstreamMode(
                                    SetupUpstreamMode.TRACK
                                )

                                trackingRemote = selected.first
                            }
                        }

                        checkout.call()

                        if (trackingRemote != null) {
                            out.print(
                                "Branch '$name' set up to track '$trackingRemote/$name'.\n"
                            )
                        }

                        out.print(
                            "Switched to ${if (create || trackingRemote != null) "a new branch" else "branch"} '$name'\n"
                        )

                        0
                    }

                    "remote" -> {
                        when {
                            a.isEmpty() || a == listOf("-v") -> git.remoteList().call().forEach { remote ->
                                if (a.isEmpty()) out.print("${remote.name}\n") else {
                                    remote.getURIs()
                                    .forEach { out.print("${remote.name}\t$it (fetch)\n") }; (remote.getPushURIs()
                                        .ifEmpty { remote.getURIs() }).forEach { out.print("${remote.name}\t$it (push)\n") }
                                }
                            }; a.size == 3 && a[0] == "add" -> {
                                git.remoteAdd().setName(a[1]).setUri(org.eclipse.jgit.transport.URIish(a[2])).call()
                            }; else -> error("Usage: git remote [-v] | git remote add NAME URL")
                        }; 0
                    }

                    "config" -> {
                        val opts =
                        a.filterNot { it == "--local" }; require(opts.size in 1..2 && opts.none { it.startsWith("-") });
                        val key = opts[0].split('.'); require(key.size >= 2);
                        val section = key.first();
                        val subsection = if (key.size > 2) key.subList(1, key.lastIndex).joinToString(".") else null;
                        val name = key.last(); if (opts.size == 2) {
                            r.config.setString(section, subsection, name, opts[1]); r.config.save(); 0
                        } else {
                            val v = r.config.getString(section, subsection, name) ?: return 1; out.print("$v\n"); 0
                        }
                    }

                    "fetch" -> {
                        require(a.size <= 1 && a.none { it.startsWith("-") });
                        val f = git.fetch().setTimeout(30)
                        .setTransportConfigCallback(GitHubTransport.callback(cancel))
                        a.firstOrNull()?.let { f.setRemote(it) }
                        val result = f.call(); out.print(result.messages.orEmpty()); result.trackingRefUpdates.forEach {
                            out.print(
                                "${it.remoteName} -> ${it.localName}: ${it.result}\n"
                            )
                        }; 0
                    }

                    "pull" -> {
                        require(a.size <= 2 && a.none { it.startsWith("-") });
                        val p = git.pull().setTimeout(30)
                        .setTransportConfigCallback(GitHubTransport.callback(cancel))
                        a.getOrNull(0)?.let { p.setRemote(it) }
                        a.getOrNull(1)?.let { p.setRemoteBranchName(it) }
                        val result = p.call()

                        result.fetchResult?.let { fetch ->
                            val messages =
                            fetch.messages.orEmpty()

                            if (messages.isNotBlank()) {
                                out.print(
                                    messages.trimEnd() + "\n"
                                )
                            }

                            fetch.trackingRefUpdates.forEach { update ->
                                out.print(
                                    "${update.remoteName} -> ${update.localName}: ${update.result}\n"
                                )
                            }
                        }

                        val merge = result.mergeResult
                        val rebase = result.rebaseResult

                        when {
                            merge != null -> {
                                when (merge.mergeStatus.name) {
                                    "ALREADY_UP_TO_DATE" -> {
                                        out.print(
                                            "Already up to date.\n"
                                        )
                                    }

                                    "FAST_FORWARD" -> {
                                        out.print(
                                            "Fast-forward.\n"
                                        )
                                    }

                                    else -> {
                                        out.print(
                                            "$merge\n"
                                        )
                                    }
                                }
                            }

                            rebase != null -> {
                                out.print(
                                    "Rebase result: ${rebase.status}\n"
                                )
                            }

                            else -> {
                                out.print(
                                    "No merge or rebase result.\n"
                                )
                            }
                        }

                        if (result.isSuccessful) 0 else 1
                    }

                    "push" -> {
                        val upstream = a.contains("-u") || a.contains("--set-upstream");
                        val opts =
                        a.filterNot { it == "-u" || it == "--set-upstream" }; require(opts.size <= 2 && opts.none {
                                it.startsWith(
                                    "-"
                                )
                        });
                        val remote = opts.getOrNull(0) ?: "origin";
                        val branch = opts.getOrNull(1) ?: r.branch; require(
                            !branch.contains(':') && !branch.startsWith(
                                "+"
                            )
                        );
                        val p = git.push().setRemote(remote).setTimeout(30).add(branch)
                        .setTransportConfigCallback(GitHubTransport.callback(cancel))
                        var ok = true
                        p.call().forEach { result ->
                            out.print(result.messages.orEmpty()); result.remoteUpdates.forEach { update ->
                                out.print("${update.remoteName}: ${update.status}\n"); if (update.status.name !in setOf(
                                        "OK",
                                        "UP_TO_DATE"
                                    )
                                ) ok = false
                            }
                        }
                        if (ok && upstream) {
                            r.config.setString("branch", branch, "remote", remote); r.config.setString(
                                "branch",
                                branch,
                                "merge",
                                Constants.R_HEADS + branch
                            ); r.config.save()
                        }; if (ok) 0 else 1
                    }

                    else -> {
                        out.error("Unsupported Git command: $cmd. See git help.\n"); 2
                    }
                }
            }
        }
    }
}
