#!/usr/bin/env bash
# Prepare a signed release commit and annotated tag for Omadesk.
# Usage: scripts/release.sh <X.Y.Z> [--dry-run] [--push]
set -euo pipefail

usage() {
    echo "Usage: $0 <X.Y.Z> [--dry-run] [--push]" >&2
    exit 1
}

VERSION=""
DRY_RUN=false
PUSH=false

for arg in "$@"; do
    case "$arg" in
        --dry-run) DRY_RUN=true ;;
        --push) PUSH=true ;;
        -h|--help) usage ;;
        -*) echo "Unknown option: $arg" >&2; usage ;;
        *)
            if [ -n "$VERSION" ]; then
                echo "Unexpected argument: $arg" >&2
                usage
            fi
            VERSION="$arg"
            ;;
    esac
done

[ -n "$VERSION" ] || usage

if ! [[ "$VERSION" =~ ^[0-9]+\.[0-9]+\.[0-9]+(-[0-9A-Za-z.-]+)?$ ]]; then
    echo "Error: invalid semver '$VERSION' (expected X.Y.Z without leading v)." >&2
    exit 1
fi

cd "$(dirname "$0")/.."

if ! git rev-parse --is-inside-work-tree >/dev/null 2>&1; then
    echo "Error: must be run inside a git repository." >&2
    exit 1
fi

BRANCH=$(git rev-parse --abbrev-ref HEAD)
if [ "$BRANCH" != "main" ]; then
    echo "Error: current branch is '$BRANCH'; releases must be cut from 'main'." >&2
    exit 1
fi

if [ -n "$(git status --porcelain)" ]; then
    echo "Error: git working tree is not clean; commit or stash changes first." >&2
    exit 1
fi

TAG="v${VERSION}"
if git rev-parse "refs/tags/${TAG}" >/dev/null 2>&1; then
    echo "Error: tag '${TAG}' already exists." >&2
    exit 1
fi

if [ -z "${JAVA_HOME:-}" ]; then
    for jdk in /usr/lib/jvm/java-17-openjdk /usr/lib/jvm/java-17-openjdk-amd64 /opt/homebrew/opt/openjdk@17 /usr/local/opt/openjdk@17; do
        if [ -x "$jdk/bin/java" ]; then
            export JAVA_HOME="$jdk"
            break
        fi
    done
fi

if [ -z "${JAVA_HOME:-}" ] || [ ! -x "${JAVA_HOME}/bin/java" ]; then
    echo "Error: JDK 17 not found; set JAVA_HOME." >&2
    exit 1
fi

echo "Using JDK at $JAVA_HOME"
echo "Running unit tests..."
./gradlew :app:testDebugUnitTest --no-daemon

if [ ! -f CHANGELOG.md ]; then
    echo "Error: CHANGELOG.md not found." >&2
    exit 1
fi

TODAY=$(date +%Y-%m-%d)

CHANGELOG_STATUS=$(python3 - "$VERSION" "$TODAY" "$DRY_RUN" <<'EOF'
import re
import sys

version, today, dry_run = sys.argv[1], sys.argv[2], sys.argv[3] == "true"
path = "CHANGELOG.md"

with open(path, "r", encoding="utf-8") as f:
    text = f.read()

if re.search(rf"^## \[{re.escape(version)}\](?:\s|$)", text, re.MULTILINE):
    print("EXISTS")
    sys.exit(0)

unreleased_m = re.search(r"^## \[Unreleased\]\s*$", text, re.MULTILINE)
if not unreleased_m:
    sys.stderr.write("Error: CHANGELOG.md has no '## [Unreleased]' section.\n")
    sys.exit(1)

rest = text[unreleased_m.end():]
next_heading_m = re.search(r"^(?:## \[|\[[^\]]+\]: )", rest, re.MULTILINE)
if next_heading_m:
    unreleased_body = rest[:next_heading_m.start()]
    after_unreleased = rest[next_heading_m.start():]
else:
    unreleased_body = rest
    after_unreleased = ""

if not unreleased_body.strip():
    sys.stderr.write(f"Error: CHANGELOG.md has no '## [{version}]' section and '## [Unreleased]' is empty.\n")
    sys.exit(1)

prev_ver = None
prev_heading_m = re.search(r"^## \[([^\]]+)\]", after_unreleased, re.MULTILINE)
if prev_heading_m:
    prev_ver = prev_heading_m.group(1)
else:
    unrel_link_m = re.search(r"^\[Unreleased\]:\s*\S+/compare/v([^\s.]+(?:\.[^\s.]+)+)\.\.\.HEAD\s*$", text, re.MULTILINE)
    if unrel_link_m:
        prev_ver = unrel_link_m.group(1)

new_section = f"## [Unreleased]\n\n## [{version}] - {today}\n\n{unreleased_body.strip()}\n\n"
updated = text[:unreleased_m.start()] + new_section + after_unreleased.lstrip("\n")

repo_url = "https://github.com/towgenik/omadesk"
unrel_line = f"[Unreleased]: {repo_url}/compare/v{version}...HEAD"
if prev_ver:
    ver_line = f"[{version}]: {repo_url}/compare/v{prev_ver}...v{version}"
else:
    ver_line = f"[{version}]: {repo_url}/releases/tag/v{version}"

if re.search(r"^\[Unreleased\]:.*$", updated, re.MULTILINE):
    updated = re.sub(
        r"^\[Unreleased\]:.*$",
        f"{unrel_line}\n{ver_line}",
        updated,
        count=1,
        flags=re.MULTILINE,
    )
else:
    updated = updated.rstrip("\n") + f"\n\n{unrel_line}\n{ver_line}\n"

if not dry_run:
    with open(path, "w", encoding="utf-8") as f:
        f.write(updated)

print(f"PROMOTE:{prev_ver or 'none'}")
EOF
)

if [ "$DRY_RUN" = true ]; then
    echo
    echo "[dry-run] Validation passed for ${TAG} on branch '${BRANCH}'."
    if [ "$CHANGELOG_STATUS" = "EXISTS" ]; then
        echo "[dry-run] CHANGELOG.md already contains '## [${VERSION}]' (no file edits)."
    else
        echo "[dry-run] Would promote '## [Unreleased]' -> '## [${VERSION}] - ${TODAY}' in CHANGELOG.md and update compare links."
        echo "[dry-run] Would commit CHANGELOG.md with message: release: ${TAG}"
    fi
    echo "[dry-run] Would create annotated tag: ${TAG}"
    if [ "$PUSH" = true ]; then
        echo "[dry-run] Would push: git push origin main ${TAG}"
    else
        echo "[dry-run] Would print push command: git push origin main ${TAG}"
    fi
    exit 0
fi

if [ "$CHANGELOG_STATUS" != "EXISTS" ]; then
    git add CHANGELOG.md
    git commit -m "release: ${TAG}"
else
    echo "CHANGELOG.md already contains '## [${VERSION}]'; tagging current HEAD."
fi

git tag -a "$TAG" -m "Release ${TAG}"
echo "Created annotated tag ${TAG}."

if [ "$PUSH" = true ]; then
    git push origin main "$TAG"
    echo "Pushed main and ${TAG} to origin."
else
    echo "Run to publish:"
    echo "  git push origin main ${TAG}"
fi
