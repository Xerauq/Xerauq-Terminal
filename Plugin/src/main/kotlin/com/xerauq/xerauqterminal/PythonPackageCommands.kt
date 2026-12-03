package com.xerauq.xerauqterminal

/** Xerauq proprietary integration. Resolve console entry points via CPython,
 * not by executing pip-generated files in Android's writable app storage. */
internal object PythonPackageCommands {
    private val helper = """
        import importlib.metadata as metadata
        import os
        import re
        import sys
        from pathlib import Path
        
        # Inspect the active environment, otherwise the persistent user site.
        user_site = Path(os.environ["PYTHONUSERBASE"]) / "lib" / (
            f"python{sys.version_info.major}.{sys.version_info.minor}"
        ) / "site-packages"
        if sys.prefix != sys.base_prefix:
            user_site = Path(sys.prefix) / "lib" / f"python{sys.version_info.major}.{sys.version_info.minor}" / "site-packages"
        entries = {}
        for dist in metadata.distributions(path=[str(user_site)]):
            for entry in dist.entry_points:
                if entry.group == "console_scripts":
                    entries.setdefault(entry.name, []).append((dist, entry))
        
        mode = sys.argv[1]
        if mode == "scan":
            # Only these names can become shell functions. Never emit shell source
            # or interpolate metadata values as shell code.
            for name in sorted(entries):
                if re.fullmatch(r"[A-Za-z_][A-Za-z0-9_.-]{0,127}", name, re.ASCII):
                    print(name)
            sys.exit(0)
        if mode == "list":
            for name in sorted(entries):
                for dist, entry in entries[name]:
                    print(f"{name!r}  ({dist.metadata.get('Name', 'unknown')!r})")
            sys.exit(0)
        args = sys.argv[2:]
        provider = None
        if args and args[0] == "--from":
            if len(args) < 3:
                sys.exit("Usage: pythoncmd --from DISTRIBUTION COMMAND [ARG ...]")
            provider, args = args[1], args[2:]
        elif args and args[0] == "--":
            args = args[1:]
        if not args:
            sys.exit("Usage: pythoncmd COMMAND [ARG ...]")
        name, *arguments = args
        matches = entries.get(name, [])
        if provider is not None:
            def canonical(value):
                return re.sub(r"[-_.]+", "-", value).lower()
            matches = [(d, e) for d, e in matches
                       if canonical(d.metadata.get("Name", "")) == canonical(provider)]
        if not matches:
            print(f"Python package command not found: {name!r}", file=sys.stderr)
            sys.exit(127)
        if len(matches) != 1:
            print(f"Ambiguous Python package command: {name!r}; use pythoncmd --from DISTRIBUTION COMMAND", file=sys.stderr)
            for dist, entry in matches:
                print(f"  {dist.metadata.get('Name', 'unknown')!r}", file=sys.stderr)
            sys.exit(2)
        # Dispatch in a separate interpreter with ordinary user-site initialization.
        # The scan/list modes use -I and never import package entry-point modules.
        sys.argv = [name, *arguments]
        sys.exit(matches[0][1].load()())
    """.trimIndent()

    fun shellFunctions(): List<String> {
        val source = """
            # Xerauq proprietary Python command registry (Android mksh).
            __xq_python_count=0
            pythoncmd() {
                case "${'$'}{1-}" in
                    '') printf '%s\n' 'Usage: pythoncmd COMMAND [ARG ...]' '       pythoncmd --list | --refresh | --from DISTRIBUTION COMMAND [ARG ...]';;
                    --list) __xq_python_exec -I -S -c @HELPER@ list;;
                    --refresh) __xq_python_refresh;;
                    *) __xq_python_exec -P -c @HELPER@ run "${'$'}@";;
                esac
            }
            __xq_python_refresh() {
                typeset _xq_scan _xq_name _xq_i _xq_def
                # Isolated scan: no user site initialization or current-directory imports.
                _xq_scan=${'$'}(__xq_python_exec -I -S -c @HELPER@ scan) || return ${'$'}?
                # Remove only functions whose definitions still exactly match our originals.
                # If a user redefined one, leave it alone.
                _xq_i=0
                while [ "${'$'}_xq_i" -lt "${'$'}__xq_python_count" ]; do
                    _xq_name=${'$'}{__xq_python_names[_xq_i]}
                    _xq_def=${'$'}(typeset -f "${'$'}_xq_name" 2>/dev/null) || _xq_def=''
                    if [ -n "${'$'}_xq_def" ] && [ "${'$'}_xq_def" = "${'$'}{__xq_python_defs[_xq_i]}" ]; then
                        unset -f "${'$'}_xq_name"
                    fi
                    _xq_i=${'$'}((_xq_i + 1))
                done
                unset __xq_python_names __xq_python_defs
                __xq_python_count=0
                # Split only on newlines; the scanner emits one ASCII name per line.
                typeset IFS='
            '
                for _xq_name in ${'$'}_xq_scan; do
                    # Independently validate the name before the single, fixed eval.
                    case "${'$'}_xq_name" in
                        ''|[!a-zA-Z_]*|*[!a-zA-Z0-9_.-]*|__xq_*|terminal_*|python|python3|pip|pythoncmd|venv|deactivate|git|adb|xq|function|time|select|coproc|in|do|done|if|then|else|elif|fi|for|while|until|case|esac) continue;;
                    esac
                    [ "${'$'}{#_xq_name}" -le 128 ] || continue
                    command -v "${'$'}_xq_name" >/dev/null 2>&1 && continue
                    # No installed metadata other than the validated name enters this source.
                    eval "function ${'$'}_xq_name { pythoncmd -- '${'$'}_xq_name' \"\${'$'}@\"; }" || continue
                    _xq_def=${'$'}(typeset -f "${'$'}_xq_name" 2>/dev/null) || continue
                    __xq_python_names[__xq_python_count]=${'$'}_xq_name
                    __xq_python_defs[__xq_python_count]=${'$'}_xq_def
                    __xq_python_count=${'$'}((__xq_python_count + 1))
                done
                return 0
            }
            python() {
                if [ "${'$'}{1-}" = '-m' ] && [ "${'$'}{2-}" = 'venv' ]; then shift 2; venv create "${'$'}@"; return ${'$'}?; fi
                # Refresh even after a partially successful pip operation. Retain its status.
                if [ "${'$'}{1-}" = '-m' ] && [ "${'$'}{2-}" = 'pip' ]; then
                    typeset _xq_pip_status=0
                    __xq_python_exec "${'$'}@" || _xq_pip_status=${'$'}?
                    if __xq_python_refresh; then
                        if [ "${'$'}_xq_pip_status" -eq 0 ] && [ "${'$'}{3-}" = 'install' ]; then
                            printf '%s\n' 'Xerauq: Python command registry refreshed.' 'Registered Python commands can be called directly.' 'Use pythoncmd --list to view available package commands.'
                        fi
                    else
                        printf '%s\n' 'Python command refresh failed; run pythoncmd --refresh.' >&2
                    fi
                    return "${'$'}_xq_pip_status"
                fi
                __xq_python_exec "${'$'}@"
            }
            python3() { python "${'$'}@"; }
            pip() { python -m pip "${'$'}@"; }
            __xq_python_refresh || printf '%s\n' 'Python command refresh failed; run pythoncmd --refresh.' >&2
        """.trimIndent()
        return listOf(source.replace("@HELPER@", shellQuote(helper)))
    }
}
