#!/usr/bin/env bash
# Builds the CI image (ci/Dockerfile) on this machine, pushes it to GitHub's container registry,
# and points .github/workflows/release.yml at it (commit that change). The "Build CI image"
# workflow does the same on GitHub without uploading gigabytes from here; this is the fallback.
#
#   docker login ghcr.io -u <github user>   # once: a personal access token (classic) with
#                                           # write:packages, from a member of estuary-chat
#   ci/build-image.sh                       # tag: today's date (2026.12.11); or ci/build-image.sh <tag>
#
# Needs Docker with buildx. The image is built for the runner's platform (PLATFORM, default
# linux/amd64); on an ARM machine Docker emulates it, which is slower but works.
set -euo pipefail

cd "$(git rev-parse --show-toplevel)"
REGISTRY="${REGISTRY:-ghcr.io}"
# Image names must be lowercase.
REPOSITORY="${REPOSITORY:-estuary-chat/estuary-android}"
PLATFORM="${PLATFORM:-linux/amd64}"
TAG="${1:-$(date +%Y.%m.%d)}"
IMAGE="$REGISTRY/$REPOSITORY/estuary-build:$TAG"
WORKFLOW=.github/workflows/release.yml

echo "Building $IMAGE for $PLATFORM"
docker buildx build --platform "$PLATFORM" -f ci/Dockerfile -t "$IMAGE" --push .

# The release workflow uses the new image.
sed -i.bak -E "s#^( *BUILD_IMAGE: ).*#\\1$IMAGE#" "$WORKFLOW"
rm -f "$WORKFLOW.bak"
grep -n "BUILD_IMAGE:" "$WORKFLOW"
echo "Pushed $IMAGE. Commit $WORKFLOW to use it."
