#!/data/data/com.termux/files/usr/bin/bash
# Omadesk auto-launch helper, run inside Termux.
#
# Manages one marked block in ~/.bashrc so an interactive Termux shell starts a command
# automatically (for example fastfetch or opencode):
#
#   # >>> omadesk auto-launch >>>
#   if [[ $- == *i* ]]; then
#     fastfetch
#   fi
#   # <<< omadesk auto-launch <<<
#
# Usage: omadesk-auto-launch.sh [command]
#   command  shell command to run on interactive start; empty or missing removes the block
#
# Exit codes: 0 applied or removed, 1 could not write ~/.bashrc, 2 invalid argument or HOME.
# Only bash builtins are used; the new file is written to a temporary file and moved in place.

set -u

START_MARKER='# >>> omadesk auto-launch >>>'
END_MARKER='# <<< omadesk auto-launch <<<'
MAX_COMMAND_LENGTH=256

if [ "$#" -gt 1 ]; then
    echo "usage: omadesk-auto-launch.sh [command]" >&2
    exit 2
fi

cmd="${1-}"

# Trim surrounding whitespace (bash pattern expansion, no external tools).
cmd="${cmd#"${cmd%%[![:space:]]*}"}"
cmd="${cmd%"${cmd##*[![:space:]]}"}"

if [ "${#cmd}" -gt "$MAX_COMMAND_LENGTH" ]; then
    echo "omadesk-auto-launch: command is longer than $MAX_COMMAND_LENGTH characters" >&2
    exit 2
fi
if [[ "$cmd" == *[[:cntrl:]]* ]]; then
    echo "omadesk-auto-launch: command must be a single line without control characters" >&2
    exit 2
fi

if [ -z "${HOME:-}" ] || [ ! -d "$HOME" ]; then
    echo "omadesk-auto-launch: HOME is not set or is not a directory" >&2
    exit 2
fi

bashrc="$HOME/.bashrc"

if [ -e "$bashrc" ] && [ ! -f "$bashrc" ]; then
    echo "omadesk-auto-launch: $bashrc exists but is not a regular file" >&2
    exit 1
fi

if [ ! -f "$bashrc" ] && [ -z "$cmd" ]; then
    echo "No ~/.bashrc and no command: nothing to do."
    exit 0
fi

tmp="$(mktemp "${bashrc}.omadesk.XXXXXX")" || {
    echo "omadesk-auto-launch: could not create a temporary file next to ~/.bashrc" >&2
    exit 1
}
trap 'rm -f "$tmp"' EXIT

# Copy every line except the managed block. A start marker without an end marker drops the
# rest of the file (matching the app's TermuxAutoLaunch.stripManagedBlock), an orphan end
# marker is dropped on its own.
inside=0
if [ -f "$bashrc" ]; then
    while IFS= read -r line || [ -n "$line" ]; do
        trimmed="$line"
        trimmed="${trimmed#"${trimmed%%[![:space:]]*}"}"
        trimmed="${trimmed%"${trimmed##*[![:space:]]}"}"
        if [ "$trimmed" = "$START_MARKER" ]; then
            inside=1
            continue
        fi
        if [ "$trimmed" = "$END_MARKER" ]; then
            inside=0
            continue
        fi
        if [ "$inside" -eq 1 ]; then
            continue
        fi
        printf '%s\n' "$line"
    done < "$bashrc" > "$tmp"
else
    : > "$tmp"
fi

if [ -n "$cmd" ]; then
    {
        printf '%s\n' "$START_MARKER"
        printf '%s\n' 'if [[ $- == *i* ]]; then'
        printf '  %s\n' "$cmd"
        printf '%s\n' 'fi'
        printf '%s\n' "$END_MARKER"
    } >> "$tmp"
fi

# Keep the existing mode when the file already exists; otherwise create it private.
if [ -f "$bashrc" ]; then
    chmod --reference="$bashrc" "$tmp" 2>/dev/null || chmod 600 "$tmp" 2>/dev/null || true
else
    chmod 600 "$tmp" 2>/dev/null || true
fi

if ! mv -f "$tmp" "$bashrc"; then
    echo "omadesk-auto-launch: could not write $bashrc" >&2
    exit 1
fi
trap - EXIT

if [ -n "$cmd" ]; then
    echo "Applied: $cmd"
else
    echo "Auto-launch removed from ~/.bashrc."
fi
exit 0
