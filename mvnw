#!/bin/sh
# ----------------------------------------------------------------------------
# Licensed to the Apache Software Foundation (ASF) under one
# or more contributor license agreements.  See the NOTICE file
# distributed with this work for additional information
# regarding copyright ownership.  The ASF licenses this file
# to you under the Apache License, Version 2.0 (the
# "License"); you may not use this file except in compliance
# with the License.  You may obtain a copy of the License at
#
#    http://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing,
# software distributed under the License is distributed on an
# "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
# KIND, either express or implied.  See the License for the
# specific language governing permissions and limitations
# under the License.
# ----------------------------------------------------------------------------

# ----------------------------------------------------------------------------
# Apache Maven Wrapper startup batch script, version 3.3.2
# ----------------------------------------------------------------------------

set -euf
[ "${MVNW_VERBOSE-}" != true ] || set -x

native_path() { printf %s\\n "$1"; }
case "$(uname)" in
CYGWIN* | MINGW*)
  [ -z "${JAVA_HOME-}" ] || JAVA_HOME="$(cygpath --unix "$JAVA_HOME")"
  native_path() { cygpath --path --windows "$1"; }
  ;;
esac

set_java_home() {
  if [ -n "${JAVA_HOME-}" ]; then
    if [ -x "$JAVA_HOME/jre/sh/java" ]; then
      JAVACMD="$JAVA_HOME/jre/sh/java"
    else
      JAVACMD="$JAVA_HOME/bin/java"
    fi
    if [ ! -x "$JAVACMD" ]; then
      die "ERROR: JAVA_HOME is set to an invalid directory: $JAVA_HOME"
    fi
  else
    JAVACMD="${JAVACMD:-java}"
  fi
}

find_maven_basedir() {
  basedir="$(pwd)"
  wdir="$(pwd)"
  while [ "$wdir" != '/' ]; do
    if [ -f "$wdir"/.mvn/maven.config ]; then
      basedir=$wdir
      break
    fi
    wdir="$(cd "$wdir/.."; pwd)"
  done
  printf %s\\n "$basedir"
}

concat_lines() {
  if [ -f "$1" ]; then
    printf %s\\n "$(tr -s '\r\n' ' ' < "$1")"
  fi
}

die() {
  printf %s\\n "$*" >&2
  exit 1
}

hash_string() {
  str="${1:-}" h=0
  while [ -n "$str" ]; do
    char="${str%"${str#?}"}"
    h=$(((h * 31 + $(LC_CTYPE=C printf %d "'$char")) % 4294967296))
    str="${str#?}"
  done
  printf %x\\n $h
}

verbose() { :; }
[ "${MVNW_VERBOSE-}" != true ] || verbose() { printf %s\\n "${1-}"; }

scriptDir="$(dirname "$0")"
scriptName="$(basename "$0")"

while IFS="=" read -r key value; do
  case "${key-}" in
  distributionUrl) distributionUrl=$( (echo "${value-}" | sed 's/\\:/:/g') ) ;;
  esac
done < "$scriptDir/.mvn/wrapper/maven-wrapper.properties"
[ -n "${distributionUrl-}" ] || die "cannot read distributionUrl property in $scriptDir/.mvn/wrapper/maven-wrapper.properties"

case "${distributionUrl##*/}" in
maven-mvnd-*bin.*)
  MVN_CMD=mvnd.sh _MVNW_REPO_PATTERN=/maven/mvnd/
  case "${PROCESSOR_ARCHITECTURE-}${PROCESSOR_ARCHITEW6432-}:$(uname -a)" in
  *AMD64:CYGWIN* | *AMD64:MINGW*) distributionPlatform=windows-amd64 ;;
  :Darwin*x86_64) distributionPlatform=darwin-amd64 ;;
  :Darwin*arm64) distributionPlatform=darwin-aarch64 ;;
  :Linux*x86_64*) distributionPlatform=linux-amd64 ;;
  *)
    echo "Cannot detect native platform for mvnd on $(uname)-$(uname -m), falling back to java version" >&2
    MVN_CMD=mvn
    ;;
  esac
  [ "$MVN_CMD" != mvnd.sh ] || distributionUrl="${distributionUrl%-bin.*}-$distributionPlatform.zip"
  ;;
*) MVN_CMD=mvn _MVNW_REPO_PATTERN=/org/apache/maven/ ;;
esac

[ -z "${MVNW_REPOURL-}" ] || distributionUrl="$MVNW_REPOURL$_MVNW_REPO_PATTERN${distributionUrl#*"$_MVNW_REPO_PATTERN"}"
distributionUrlName="${distributionUrl##*/}"
distributionUrlNameMain="${distributionUrlName%.*}"
distributionUrlNameMain="${distributionUrlNameMain%-bin}"
MAVEN_USER_HOME="${MAVEN_USER_HOME:-${HOME}/.m2}"
MAVEN_HOME="${MAVEN_USER_HOME}/wrapper/dists/${distributionUrlNameMain}/$(hash_string "$distributionUrl")"

exec_maven() {
  if [ -z "${JAVA_HOME-}" ] || [ ! -x "${JAVA_HOME}/bin/java" ]; then
    if [ -x /usr/lib/jvm/java-21-openjdk-amd64/bin/java ]; then
      export JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64
    elif [ -x /usr/lib/jvm/java-21-openjdk-arm64/bin/java ]; then
      export JAVA_HOME=/usr/lib/jvm/java-21-openjdk-arm64
    elif command -v java >/dev/null 2>&1; then
      export JAVA_HOME="$(dirname "$(dirname "$(readlink -f "$(command -v java)")")")"
    fi
  fi
  unset MVNW_VERBOSE MVNW_USERNAME MVNW_PASSWORD MVNW_REPOURL || :
  exec "$MAVEN_HOME/bin/$MVN_CMD" "$@" || die "cannot exec $MAVEN_HOME/bin/$MVN_CMD"
}

if [ -d "$MAVEN_HOME" ]; then
  verbose "found existing MAVEN_HOME at $MAVEN_HOME"
  exec_maven "$@"
fi

TMP_DOWNLOAD_DIR="$(mktemp -d)" || die "cannot create temp dir"
trap 'rm -rf -- "$TMP_DOWNLOAD_DIR"' EXIT INT TERM HUP

verbose "Downloading from: $distributionUrl"
curl -f -L -o "$TMP_DOWNLOAD_DIR/$distributionUrlName" "$distributionUrl"
unzip -q -d "$TMP_DOWNLOAD_DIR" "$TMP_DOWNLOAD_DIR/$distributionUrlName"
mkdir -p -- "${MAVEN_HOME%/*}"
mv -- "$TMP_DOWNLOAD_DIR/$distributionUrlNameMain" "$MAVEN_HOME"
exec_maven "$@"
