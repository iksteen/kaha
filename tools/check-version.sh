#!/bin/sh
# Checks that a tag may become a release: it names the version in gradle.properties, is on master, and
# there is a certificate to sign for.
#   tools/check-version.sh TAG
set -eu
cd "$(dirname "$0")/.."
tag=$1
fail() { echo "${GITHUB_ACTIONS:+::error::}$1" >&2; exit 1; }
version=$(sed -n 's/^version=//p' gradle.properties)
echo "$version" | grep -qxE '[0-9]+\.[0-9]+\.[0-9]+(-rc\.[0-9]+)?' ||
    fail "The version in gradle.properties, \"$version\", is not like 1.2.3 or 1.2.3-rc.1."
[ "$tag" = "v$version" ] || fail "The tag is $tag, but the version in gradle.properties is $version."
commit=$(git rev-parse -q --verify "refs/tags/$tag^{commit}") || fail "There is no tag $tag."
git merge-base --is-ancestor "$commit" origin/master || fail "$tag is not on master."
[ -f keys/release-certificate.pem ] || fail "There is no keys/release-certificate.pem. Run tools/release.sh new-key."
echo "$version"
