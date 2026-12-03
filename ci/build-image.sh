#!/usr/bin/env bash
# Builds the CI image (ci/Dockerfile), pushes it to the forge's container registry, and points
# .woodpecker/release.yaml at it (commit that change).
#
#   docker login code.iiit.ac.in      # once: your username and a Forgejo token with write:package
#                                     # (as a member allowed to write the Estuary org's packages)
#   ci/build-image.sh                 # tag: today's date (2026.12.04); or ci/build-image.sh <tag>
#
# Needs Docker with buildx. The image is built for the runner's platform (PLATFORM, default
# linux/amd64); on an ARM machine Docker emulates it, which is slower but works.
set -euo pipefail

cd "$(git rev-parse --show-toplevel)"
REGISTRY="${REGISTRY:-code.iiit.ac.in}"
# The Estuary organisation. Docker image names must be lowercase; Forgejo finds the org anyway.
OWNER="${OWNER:-estuary}"
PLATFORM="${PLATFORM:-linux/amd64}"
TAG="${1:-$(date +%Y.%m.%d)}"
IMAGE="$REGISTRY/$OWNER/estuary-build:$TAG"

echo "Building $IMAGE for $PLATFORM"
docker buildx build --platform "$PLATFORM" -f ci/Dockerfile -t "$IMAGE" --push .

# The pipeline's build step uses the new image.
sed -i.bak -E "s#^(    image: )$REGISTRY/$OWNER/estuary-build:[^ ]*#\\1$IMAGE#" .woodpecker/release.yaml
rm -f .woodpecker/release.yaml.bak
grep -n "estuary-build:" .woodpecker/release.yaml
echo "Pushed $IMAGE. Commit .woodpecker/release.yaml to use it."
