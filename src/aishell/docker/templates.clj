(ns aishell.docker.templates
  "Embedded build files for the Foundation image: its Dockerfile and the
   files that Dockerfile COPYs in, as multiline strings.")

(def foundation-dockerfile
  "# Aishell Foundation Image
# Debian-based container with dynamic user creation, gosu for user switching,
# and stable foundation layer with system dependencies.

# SQLite pins, declared globally because both the builder stage and the
# verification step in the main stage need them: a bare `ARG NAME` inside a
# stage inherits from the global scope only.
#
# SQLITE_VERSION must be X.Y.Z. The zero-padded download id (3.54.1 becomes
# 3540100) is derived from it in-shell; sqlite.org URLs need the year as well.
ARG SQLITE_VERSION=3.54.1
ARG SQLITE_YEAR=2026
# SHA-256 of sqlite-src-${dlId}.zip. sqlite.org publishes SHA3-256, so on a
# version bump: fetch the zip, confirm `openssl dgst -sha3-256` against the
# PRODUCT line on sqlite.org/download.html, then pin `sha256sum` here. Pinning
# the SHA-256 keeps the builder to coreutils. This is the one tool we compile
# and then load into every process in the container, so a swapped tarball is
# worst here — hence the departure from curl-and-trust-TLS used elsewhere.
ARG SQLITE_SHA256=387e7f6cad4797b17848c07d453dc6606917bb356a6cfe5a3abafd38c240c71b

# Stage 1: Node.js source (for multi-stage copy)
FROM node:24-trixie-slim AS node-source

# Stage 2: SQLite, compiled from upstream source
#
# Debian trixie ships 3.46.1 and projects using this sandbox depend on current
# SQLite. Upstream's prebuilt tools still cannot be used: there is no prebuilt
# shared library at all — and the shared library is the point, since shadowing
# libsqlite3.so.0 is what puts every consumer on the new version — and there are
# no prebuilt tools for arm64. Compiling also fixes the compile-flag set, which a
# prebuilt binary would not. The glibc argument for compiling has expired: trixie
# provides 2.41 and upstream's prebuilt tools want 2.38. See ADR 0004.
#
# TCL is deliberately absent. Upstream's README states the core deliverables
# build without it, and the tree bundles jimsh for its own build scripts.
# sqlite3_analyzer is the one TCL-dependent tool, so it is not built.
FROM debian:trixie-slim AS sqlite-source

ARG SQLITE_VERSION
ARG SQLITE_YEAR
ARG SQLITE_SHA256

# Build dependencies only, and deliberately on a single line: the package
# scraper in aishell.info anchors on an install list continued across lines, so
# a wrapped install list in a builder stage would be reported as the
# foundation's own package set. libc6-dev is explicit because gcc only
# Recommends it and this build uses --no-install-recommends; libreadline-dev
# keeps line editing in the shell at parity with Debian's sqlite3 package.
RUN apt-get update && apt-get install -y --no-install-recommends ca-certificates curl gcc libc6-dev libreadline-dev make unzip

# Compile flags are a Debian-parity floor plus two extras. Upstream defaults
# most features OFF, so a naive build would REGRESS against the 3.46.1 Debian
# ships. --all covers only fts4, fts5, rtree, geopoly, session, dbpage, dbstat
# and carray; everything else Debian enables is passed explicitly, either as a
# configure flag (fts3, update-limit, column-metadata) or as a -D in CFLAGS,
# which configure hoists into the feature flags applied to every compile.
# EXPLAIN_COMMENTS and BYTECODE_VTAB are the two extras, for query-plan
# readability.
#
# --soname=legacy is what makes the shadow work: without it the library is
# built with no soname at all, and a consumer linked against Debian's
# libsqlite3.so.0 would never load ours. --disable-rpath keeps the build
# directory out of the binaries, so the loader resolves through the ldconfig
# cache in the final image. --enable-readline is given explicitly so a missing
# libreadline fails the build instead of silently dropping line editing.
RUN set -eux; \\
    set -- $(echo \"${SQLITE_VERSION}\" | tr '.' ' '); \\
    dlId=\"$(printf '%d%02d%02d00' \"$1\" \"$2\" \"$3\")\"; \\
    curl -fsSL -o /tmp/sqlite-src.zip \"https://sqlite.org/${SQLITE_YEAR}/sqlite-src-${dlId}.zip\"; \\
    echo \"${SQLITE_SHA256}  /tmp/sqlite-src.zip\" | sha256sum -c -; \\
    unzip -q /tmp/sqlite-src.zip -d /tmp/sqlite-src; \\
    cd \"/tmp/sqlite-src/sqlite-src-${dlId}\"; \\
    export CFLAGS=\"-O2 \\
        -DSQLITE_ENABLE_FTS3_PARENTHESIS \\
        -DSQLITE_ENABLE_STMTVTAB \\
        -DSQLITE_ENABLE_UNLOCK_NOTIFY \\
        -DSQLITE_ENABLE_LOAD_EXTENSION \\
        -DSQLITE_ENABLE_EXPLAIN_COMMENTS \\
        -DSQLITE_ENABLE_BYTECODE_VTAB \\
        -DSQLITE_SOUNDEX \\
        -DSQLITE_SECURE_DELETE \\
        -DSQLITE_MAX_VARIABLE_NUMBER=250000\"; \\
    ./configure \\
        --prefix=/usr/local \\
        --all \\
        --enable-fts3 \\
        --enable-update-limit \\
        --enable-column-metadata \\
        --enable-readline \\
        --disable-tcl \\
        --disable-rpath \\
        --dynlink-tools \\
        --soname=legacy; \\
    make -j\"$(nproc)\" sqlite3 sqldiff sqlite3_rsync; \\
    make DESTDIR=/staging install install-pc install-diff install-rsync

# A dynamically-linked probe, run once in the main stage to prove the shadow
# took: it reports the version and compile options of whichever libsqlite3.so.0
# the loader picks, which is the only way to inspect the installed library
# itself. The shell cannot answer this — upstream deliberately embeds a private
# copy of sqlite3.c in it, built with shell-only flags, so its
# `pragma compile_options` describes the shell and not the library.
RUN set -eux; \\
    printf '%s\\n' \\
        '#include <stdio.h>' \\
        '#include <sqlite3.h>' \\
        'int main(void){' \\
        '  int i; const char *z;' \\
        '  puts(sqlite3_libversion());' \\
        '  for(i=0; (z=sqlite3_compileoption_get(i))!=0; i++) puts(z);' \\
        '  return 0;' \\
        '}' > /tmp/probe.c; \\
    mkdir -p /probe; \\
    gcc -O2 -o /probe/sqlite-probe /tmp/probe.c \\
        -I/staging/usr/local/include -L/staging/usr/local/lib -lsqlite3

# Stage 3: Main image
FROM debian:trixie-slim

# Build arguments for developer tools
ARG BABASHKA_VERSION=1.13.229
ARG BBIN_VERSION=0.2.5
ARG CUE_VERSION=0.17.1
ARG UV_VERSION=0.13.7
# Fossil pins. fossil-scm.org publishes SHA3-256 in /juvlist, so on a version
# bump: fetch both tarballs, confirm `openssl dgst -sha3-256` against /juvlist,
# then pin `sha256sum` here, keeping the check to coreutils as SQLite does.
ARG FOSSIL_VERSION=2.28
ARG FOSSIL_SHA256_AMD64=c9d2bf9d150dff1076eae1b0b822ed3cde892e1273f78b040c4f8ace1b59dd40
ARG FOSSIL_SHA256_ARM64=14f1a1e781caff9828fc740d7abf28f09f5ce191150408ae5450d4f786d0d846

# Avoid prompts during package installation
ENV DEBIAN_FRONTEND=noninteractive

# Install required packages in single layer. Keep it to ONE install block:
# aishell.info/parse-packages scrapes the first such block only, so packages
# added in a second layer go silently missing from `aishell info --foundation`.
#
# libreadline8t64: line editing for the source-built sqlite3 shell (stage 2)
# openjdk-21-jre-headless: required by bbin for tools.deps dep resolution
# openssh-client, patch: git Recommends, dropped by --no-install-recommends
# poppler-data: CJK CMap tables; a libpoppler126 Recommends, likewise dropped
RUN apt-get update && apt-get install -y --no-install-recommends \\
    bash \\
    bc \\
    ca-certificates \\
    curl \\
    fd-find \\
    file \\
    git \\
    htop \\
    jq \\
    less \\
    libreadline8t64 \\
    libxml2-utils \\
    moreutils \\
    openjdk-21-jre-headless \\
    openssh-client \\
    patch \\
    poppler-data \\
    poppler-utils \\
    ripgrep \\
    rlwrap \\
    sudo \\
    tree \\
    unzip \\
    vim \\
    watch \\
    xz-utils \\
    zip \\
    zstd \\
    && rm -rf /var/lib/apt/lists/*

# Assert the glibc floor. Prebuilt binaries we download (uv, cue, fossil,
# gosu) and ones a project pulls in later are linked against ever-newer glibc,
# so the distro image carries a floor as a first-class property: >= 2.39. The
# number asserted is the policy, not what trixie happens to ship (2.41) — the
# headroom is why trixie was chosen, but the promise is 2.39. dpkg does the
# comparison because a string compare on version numbers is lexicographic and
# would pass 2.4 as newer than 2.39. See ADR 0005.
RUN set -eux; \\
    glibcVersion=\"$(getconf GNU_LIBC_VERSION | awk '{print $2}')\"; \\
    echo \"glibc ${glibcVersion}\"; \\
    dpkg --compare-versions \"${glibcVersion}\" ge 2.39 \\
        || { echo \"glibc ${glibcVersion} is below the 2.39 floor\"; exit 1; }

# Create fd symlink (Debian packages fd-find as fdfind, but tools expect fd)
RUN ln -s /usr/bin/fdfind /usr/bin/fd

# Install Node.js via multi-stage copy from official image
COPY --from=node-source /usr/local/bin/node /usr/local/bin/node
COPY --from=node-source /usr/local/lib/node_modules /usr/local/lib/node_modules
RUN ln -s /usr/local/lib/node_modules/npm/bin/npm-cli.js /usr/local/bin/npm \\
    && ln -s /usr/local/lib/node_modules/npm/bin/npx-cli.js /usr/local/bin/npx \\
    && node --version \\
    && npm --version

# Install Babashka. amd64 takes the dynamically linked build: the static one
# cannot dlopen, so babashka.ffi fails to load any library on it, including by
# absolute path. It needs only libc, libdl and libpthread, all in libc6, and its
# highest versioned symbol is GLIBC_2.27 — under the 2.39 floor asserted above.
# arm64 has no dynamic build upstream, so it takes the static one and loses FFI.
# Source: https://github.com/babashka/babashka
RUN set -eux; \\
    dpkgArch=\"$(dpkg --print-architecture)\"; \\
    case \"${dpkgArch}\" in \\
        amd64) bbArch='linux-amd64' ;; \\
        arm64) bbArch='linux-aarch64-static' ;; \\
        *) echo \"unsupported architecture: $dpkgArch\"; exit 1 ;; \\
    esac; \\
    curl -fsSL \"https://github.com/babashka/babashka/releases/download/v${BABASHKA_VERSION}/babashka-${BABASHKA_VERSION}-${bbArch}.tar.gz\" \\
    | tar -xz -C /usr/local/bin bb; \\
    chmod +x /usr/local/bin/bb; \\
    bb --version

# Install bbin (Babashka script installer)
#
# WORKAROUND(bbin-gensym-tmp): bbin's shim templates write their temp
# deps.edn to (fs/file (fs/temp-dir) (str (gensym \"bbin\"))). gensym's
# counter restarts per process, so every shim on the image uses the same
# /tmp/bbinN path, and once another UID owns that file every bbin script
# fails with \"Permission denied\". Rewrite the five forms to a per-user
# name. The count check turns a BBIN_VERSION bump that changes the form
# into a build error instead of a silent no-op. Drop the sed, the guard
# and the matching rm in the entrypoint once upstream fixes this
# (aix-01m1ms2ngp23).
RUN set -eux; \\
    curl -fsSL \"https://raw.githubusercontent.com/babashka/bbin/v${BBIN_VERSION}/bbin\" -o /usr/local/bin/bbin; \\
    sed -i 's|(gensym \\\\\"bbin\\\\\")|(gensym (str \\\\\"bbin-\\\\\" (System/getProperty \\\\\"user.name\\\\\") \\\\\"-\\\\\"))|g' /usr/local/bin/bbin; \\
    test \"$(grep -o 'gensym (str \\\\\"bbin-\\\\\"' /usr/local/bin/bbin | wc -l)\" -eq 5; \\
    chmod +x /usr/local/bin/bbin

# Shared bbin install dir (executables on PATH for everyone).
# We deliberately do NOT set BABASHKA_BBIN_DIR — that puts bbin in legacy
# single-dir mode and triggers a 'bbin migrate' warning on every invocation.
ENV BABASHKA_BBIN_BIN_DIR=/usr/local/share/bbin/bin

# Put the bbin install dir on PATH for build-time RUN layers in extending
# images. Runtime shells already get it via /etc/profile.d/aishell.sh and
# /etc/bash.aishell, but Dockerfile RUN spawns a non-interactive non-login
# bash that sources neither — so wrappers produced by `bbin install` would
# otherwise be unreachable from a downstream `RUN clj-mytool --help` step.
ENV PATH=${BABASHKA_BBIN_BIN_DIR}:${PATH}

# Shared Clojure tools jar location (honored by deps.clj — the babashka
# emulator of the clojure CLI used by babashka.deps/add-deps).
ENV DEPS_CLJ_TOOLS_DIR=/usr/local/share/deps.clj/ClojureTools

# Shared tools.deps git-libs cache. `bbin install <git-url> --git/sha …`
# from an extending Dockerfile runs as root and clones into ~/.gitlibs;
# bbin's wrapper then sets that path as the cwd when it shells out to
# java, so the developer user (UID 1000) needs to be able to traverse it.
# tools.deps honors GITLIBS directly (unlike :mvn/local-repo, which -Srepro
# strips), so a single env var redirects both build-time and runtime writes.
ENV GITLIBS=/usr/local/share/gitlibs

# Shared Clojure CLI config dir. `clojure -Ttools install :as <name>` writes
# the tool registry to $CLJ_CONFIG/tools/<name>.edn, defaulting to per-user
# $HOME/.clojure — so a build-time install as root would land in /root/.clojure
# and be invisible to the developer user at runtime (\"Unknown tool: <name>\").
# Setting CLJ_CONFIG to a shared dir makes both contexts read/write the same
# registry. Per-user customization is still possible by overriding CLJ_CONFIG
# in a developer's shell session.
ENV CLJ_CONFIG=/usr/local/share/clojure-config

# Shared Maven cache. babashka.deps/add-deps invokes deps.clj with -Srepro,
# which ignores user/project deps.edn — so :mvn/local-repo cannot be set via
# config and the only reliable way to redirect downloads is to symlink the
# default ~/.m2/repository path. Build-time pre-warming (root) and runtime
# installs (developer) both write to /usr/local/share/m2 via this symlink.
RUN mkdir -p /usr/local/share/bbin/bin \\
             /usr/local/share/m2 \\
             /usr/local/share/gitlibs \\
             /usr/local/share/clojure-config/tools \\
             /usr/local/share/deps.clj/ClojureTools \\
             /root/.m2 \\
    && ln -sfn /usr/local/share/m2 /root/.m2/repository \\
    && chown -R 1000:1000 /usr/local/share/bbin \\
                          /usr/local/share/m2 \\
                          /usr/local/share/gitlibs \\
                          /usr/local/share/clojure-config \\
                          /usr/local/share/deps.clj

# Pre-warm bbin's tools.deps cache: downloads clojure-tools jar to
# DEPS_CLJ_TOOLS_DIR and Maven deps to the shared /usr/local/share/m2
# (via the /root/.m2/repository symlink). The developer user picks up the
# warm cache through an equivalent symlink created in the entrypoint.
RUN bbin version \\
    && test -d /usr/local/share/m2/org/clojure

# Install gosu 1.20 for proper user switching
# Source: https://github.com/tianon/gosu
RUN set -eux; \\
    dpkgArch=\"$(dpkg --print-architecture)\"; \\
    curl -fsSL \"https://github.com/tianon/gosu/releases/download/1.20/gosu-${dpkgArch}\" -o /usr/local/bin/gosu; \\
    chmod +x /usr/local/bin/gosu; \\
    gosu --version; \\
    gosu nobody true

# Install CUE for data validation, configuration, and code generation
# Source: https://github.com/cue-lang/cue
RUN set -eux; \\
    dpkgArch=\"$(dpkg --print-architecture)\"; \\
    case \"${dpkgArch}\" in \\
        amd64) cueArch='amd64' ;; \\
        arm64) cueArch='arm64' ;; \\
        *) echo \"unsupported architecture: $dpkgArch\"; exit 1 ;; \\
    esac; \\
    curl -fsSL \"https://github.com/cue-lang/cue/releases/download/v${CUE_VERSION}/cue_v${CUE_VERSION}_linux_${cueArch}.tar.gz\" \\
    | tar -xz -C /usr/local/bin cue; \\
    chmod +x /usr/local/bin/cue; \\
    cue version

# Install uv (Python toolchain) as a single static binary. Binaries only —
# no interpreter is baked; uv fetches the version a project pins on demand.
# Source: https://github.com/astral-sh/uv
RUN set -eux; \\
    dpkgArch=\"$(dpkg --print-architecture)\"; \\
    case \"${dpkgArch}\" in \\
        amd64) uvArch='x86_64-unknown-linux-gnu' ;; \\
        arm64) uvArch='aarch64-unknown-linux-gnu' ;; \\
        *) echo \"unsupported architecture: $dpkgArch\"; exit 1 ;; \\
    esac; \\
    curl -fsSL \"https://github.com/astral-sh/uv/releases/download/${UV_VERSION}/uv-${uvArch}.tar.gz\" \\
    | tar -xz --strip-components=1 -C /usr/local/bin \"uv-${uvArch}/uv\" \"uv-${uvArch}/uvx\"; \\
    chmod +x /usr/local/bin/uv /usr/local/bin/uvx; \\
    uv --version; \\
    uvx --version

# Install Fossil from upstream's prebuilt binaries rather than apt: a Pinned
# tool, see ADR 0011. The arm64 build is the one upstream names \"pi\"; it is
# aarch64, needs GLIBC_2.35 and links libz.so.1 from zlib1g, already in the
# distro image. The amd64 build needs GLIBC_2.25 and bundles its own zlib.
# Both bundle their own SQLite, so neither uses the shadowed libsqlite3.
# Source: https://fossil-scm.org/home/uv/download.html
RUN set -eux; \\
    dpkgArch=\"$(dpkg --print-architecture)\"; \\
    case \"${dpkgArch}\" in \\
        amd64) fossilArch='linux-x64'; fossilSha=\"${FOSSIL_SHA256_AMD64}\" ;; \\
        arm64) fossilArch='pi'; fossilSha=\"${FOSSIL_SHA256_ARM64}\" ;; \\
        *) echo \"unsupported architecture: $dpkgArch\"; exit 1 ;; \\
    esac; \\
    curl -fsSL -o /tmp/fossil.tar.gz \"https://fossil-scm.org/home/uv/fossil-${fossilArch}-${FOSSIL_VERSION}.tar.gz\"; \\
    echo \"${fossilSha}  /tmp/fossil.tar.gz\" | sha256sum -c -; \\
    tar -xzf /tmp/fossil.tar.gz -C /usr/local/bin fossil; \\
    rm /tmp/fossil.tar.gz; \\
    chmod +x /usr/local/bin/fossil; \\
    fossil version

# Install SQLite, compiled in the sqlite-source stage. The shared library lands
# in /usr/local/lib and is ldconfig'd, deliberately shadowing Debian's
# libsqlite3-0 for every dynamically-linked consumer in the container.
# libsqlite3-0 itself stays (other packages link it); SQLite's ABI is backward
# compatible under libsqlite3.so.0, so this is low risk, and it is the only
# arrangement that puts every consumer on the current version rather than just
# the CLI. The apt sqlite3 package is gone from the install block above so that
# /usr/bin/sqlite3 and /usr/local/bin/sqlite3 cannot both exist with PATH order
# deciding the winner.
#
# Placed late on purpose: a version bump then invalidates only the tail of the
# build.
ARG SQLITE_VERSION
COPY --from=sqlite-source /staging/usr/local/ /usr/local/
COPY --from=sqlite-source /probe/sqlite-probe /tmp/sqlite-probe
RUN set -eux; \\
    ldconfig; \\
    test -f /usr/local/lib/libsqlite3.so.0; \\
    test -f /usr/local/include/sqlite3.h; \\
    test -f /usr/local/lib/pkgconfig/sqlite3.pc; \\
    sqlite3 --version | grep -q \"^${SQLITE_VERSION} \"; \\
    sqldiff --help >/dev/null; \\
    sqlite3_rsync --version >/dev/null; \\
    ldd \"$(command -v sqldiff)\" | grep -q '=> /usr/local/lib/libsqlite3.so.0'; \\
    /tmp/sqlite-probe > /tmp/sqlite-probe.out; \\
    head -n 1 /tmp/sqlite-probe.out | grep -qx \"${SQLITE_VERSION}\"; \\
    for opt in \\
        ENABLE_BYTECODE_VTAB \\
        ENABLE_CARRAY \\
        ENABLE_COLUMN_METADATA \\
        ENABLE_DBPAGE_VTAB \\
        ENABLE_DBSTAT_VTAB \\
        ENABLE_EXPLAIN_COMMENTS \\
        ENABLE_FTS3 \\
        ENABLE_FTS3_PARENTHESIS \\
        ENABLE_FTS4 \\
        ENABLE_FTS5 \\
        ENABLE_GEOPOLY \\
        ENABLE_LOAD_EXTENSION \\
        ENABLE_MATH_FUNCTIONS \\
        ENABLE_PREUPDATE_HOOK \\
        ENABLE_RTREE \\
        ENABLE_SESSION \\
        ENABLE_STMTVTAB \\
        ENABLE_UNLOCK_NOTIFY \\
        ENABLE_UPDATE_DELETE_LIMIT \\
        MAX_VARIABLE_NUMBER=250000 \\
        SECURE_DELETE \\
        SOUNDEX \\
        THREADSAFE=1; \\
    do \\
        grep -qx \"$opt\" /tmp/sqlite-probe.out \\
            || { echo \"missing SQLite compile option: $opt\"; exit 1; }; \\
    done; \\
    rm -f /tmp/sqlite-probe /tmp/sqlite-probe.out

# Create developer user at build time (visible in /etc/passwd for VSCode Dev Containers)
# UID/GID are adjusted at runtime by entrypoint to match host user
RUN groupadd -g 1000 developer \\
    && useradd -m -s /bin/bash -u 1000 -g 1000 developer

# Copy entrypoint script
COPY entrypoint.sh /usr/local/bin/entrypoint.sh
RUN chmod +x /usr/local/bin/entrypoint.sh

# Copy custom bashrc
COPY bashrc.aishell /etc/bash.aishell

# Copy profile.d script for login shell environment
COPY profile.d-aishell.sh /etc/profile.d/aishell.sh

# Replace Debian's /etc/profile with a version whose PATH default is gated on
# PATH being unset. The stock file unconditionally clobbers PATH for non-root
# login shells, which wipes ENV PATH overrides set by extending images
# (e.g. a downstream JDK install). In a container PATH is always provided by
# image metadata, so the fallback never triggers in practice.
COPY etc-profile /etc/profile

ENTRYPOINT [\"/usr/local/bin/entrypoint.sh\"]
CMD [\"/bin/bash\"]
")

(def entrypoint-script
  "#!/bin/bash
# entrypoint.sh - User setup with gosu
# Adjusts the pre-created developer user to match the host user's UID/GID.
#
# This shell starts as root with the container's environment, which config
# env and docker_args can set; aishell refuses the names bash reads at
# startup. The shell itself runs only builtins and two programs by absolute
# path, /usr/bin/env and gosu. Every other program it runs as root goes
# through as_root_clean, with only the entrypoint's own inputs in its
# environment and a fixed PATH, so no config value picks a program, a loader
# or a library that root runs. The writes the Sandbox user can make anyway run
# as the Sandbox user through gosu, and the config environment reaches the
# Sandbox user's processes, such as pre_start and the command.

set -e

GOSU=/usr/local/bin/gosu
ROOT_PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin

# aishell puts LOCAL_UID, LOCAL_GID, LOCAL_HOME, AISHELL_PLAYBOOK_LINKS and
# AISHELL_CLAUDE_ADD_DIR after config env and docker_args on the docker argv,
# and refuses AISHELL_ names in config, so these values are aishell's unless
# --unsafe-docker-args lets a config AISHELL_ name through.
USER_ID=${LOCAL_UID:-1000}
GROUP_ID=${LOCAL_GID:-1000}
USER_HOME=${LOCAL_HOME:-/home/developer}
WORKDIR=$PWD

# Run a command as root with only the entrypoint's own inputs in its
# environment and ROOT_PATH as its PATH
as_root_clean() {
    /usr/bin/env -i PATH=\"$ROOT_PATH\" HOME=\"$USER_HOME\" \\
        USER_ID=\"$USER_ID\" GROUP_ID=\"$GROUP_ID\" \\
        AISHELL_CLAUDE_ADD_DIR=\"${AISHELL_CLAUDE_ADD_DIR:-}\" \\
        \"$@\"
}

# Run a command as the Sandbox user, with the container's environment
as_user() {
    \"$GOSU\" \"$USER_ID:$GROUP_ID\" \"$@\"
}

# Print each mount point in the mountinfo file $1, one per line. mountinfo
# writes a space, tab, newline or backslash in a path as \\ooo.
mount_points() {
    local mp
    while read -r _ _ _ _ mp _; do
        case \"$mp\" in
            *\\\\*) mp=$(printf '%b' \"$(printf '%s' \"$mp\" | sed 's/\\\\\\([0-7][0-7][0-7]\\)/\\\\0\\1/g')\") ;;
        esac
        printf '%s\\n' \"$mp\"
    done < \"$1\"
}

# True when the path $2, or a folder above it other than /, is a mount point
# in the mountinfo file $1. Config mounts and Harness config mounts hold host
# files, so root writes into none of them.
in_mount() {
    local mp
    while IFS= read -r mp; do
        [ \"$mp\" = / ] && continue
        case \"$2/\" in
            \"$mp\"/*) return 0 ;;
        esac
    done < <(mount_points \"$1\")
    return 1
}

# Give the Sandbox user every file under the folder $1 that sits on the same
# filesystem as $1. A config or Harness config mount inside it, a folder or a
# single file, is on another filesystem, so neither it nor anything under it
# changes owner; -xdev keeps find from walking into it.
chown_tree() {
    local dev d f
    dev=$(stat -c %d \"$1\")
    find \"$1\" -xdev -printf '%D %p\\0' | while IFS=' ' read -r -d '' d f; do
        if [ \"$d\" = \"$dev\" ]; then
            chown -h \"$USER_ID:$GROUP_ID\" \"$f\"
        fi
    done
}

# Playbook Skills for Claude Code, which does not read ~/.agents/skills:
# aishell sets AISHELL_CLAUDE_ADD_DIR when the start has Playbook Skills and
# passes the same folder to Claude with --add-dir (ADR 0014). Skipped when the
# link, or a folder above it, is a mount point in the mountinfo file $1; the
# chown leaves out every mount point inside the folder.
link_claude_add_dir() {
    if [ -n \"${AISHELL_CLAUDE_ADD_DIR:-}\" ] && ! in_mount \"$1\" \"$AISHELL_CLAUDE_ADD_DIR/.claude/skills\"; then
        mkdir -p \"$AISHELL_CLAUDE_ADD_DIR/.claude\"
        ln -sfn \"$HOME/.agents/skills\" \"$AISHELL_CLAUDE_ADD_DIR/.claude/skills\"
        chown_tree \"$AISHELL_CLAUDE_ADD_DIR\"
    fi
}

# The steps that need root, run through as_root_clean
root_setup() {
    local mountinfo=/proc/self/mountinfo dir

    # Adjust developer group GID and user UID to match host (skip if already correct)
    if [ \"$(id -g developer)\" != \"$GROUP_ID\" ]; then
        groupmod -g \"$GROUP_ID\" developer 2>/dev/null || true
    fi
    if [ \"$(id -u developer)\" != \"$USER_ID\" ]; then
        usermod -u \"$USER_ID\" developer 2>/dev/null || true
    fi
    usermod -d \"$HOME\" developer 2>/dev/null || true

    # Home and the XDG standard directories (apps expect these to be
    # writable), unless they lie in a mount
    if ! in_mount \"$mountinfo\" \"$HOME\"; then
        mkdir -p \"$HOME\"
        chown \"$USER_ID:$GROUP_ID\" \"$HOME\"
    fi
    if ! in_mount \"$mountinfo\" \"$HOME/.local\"; then
        mkdir -p \"$HOME/.local/state\" \"$HOME/.local/share\" \"$HOME/.local/bin\"
        chown_tree \"$HOME/.local\"
    fi

    # Sync shared bbin + Maven caches to the host UID so the developer user
    # can install/remove packages at runtime (build-time runs as root).
    for dir in /usr/local/share/bbin \\
               /usr/local/share/m2 \\
               /usr/local/share/gitlibs \\
               /usr/local/share/clojure-config \\
               /usr/local/share/deps.clj; do
        if [ -d \"$dir\" ]; then
            chown -R \"$USER_ID:$GROUP_ID\" \"$dir\"
        fi
    done

    # Set up passwordless sudo for the Sandbox user
    echo \"developer ALL=(ALL) NOPASSWD:ALL\" > /etc/sudoers.d/developer
    chmod 0440 /etc/sudoers.d/developer

    link_claude_add_dir \"$mountinfo\"

    # Bootstrap readiness sentinels for aishell ps (see docker/bootstrap.clj).
    # /tmp lives on the writable layer (not tmpfs), so sentinels persist across
    # docker stop/start. Removing them here ensures a config change from
    # pre_start to no-pre_start surfaces as bootstrap=none on the next start
    # instead of a stale done/failed.
    rm -f /tmp/aishell.entrypoint-done /tmp/pre-start.done /tmp/pre-start.failed

    # WORKAROUND(bbin-gensym-tmp): bbin shims exec bb, so fs/delete-on-exit never
    # fires and each shim's temp deps.edn stays in /tmp; a leftover owned by
    # another UID blocks every bbin script. The glob also covers the per-user
    # names the Dockerfile patches in. Drop together with the sed there
    # (aix-01m1ms2ngp23).
    rm -f /tmp/bbin*
}

# Folder Playbook Skills: aishell binds each folder Playbook's root read-only
# at /aishell/playbooks/<name> and sets AISHELL_PLAYBOOK_LINKS to the
# <name>/<skill> pairs to link into ~/.agents/skills, so a link inside the
# Playbook resolves in the container, never on the host (ADR 0014).
link_playbook_skills() {
    local link
    if [ -n \"${AISHELL_PLAYBOOK_LINKS:-}\" ]; then
        for link in $AISHELL_PLAYBOOK_LINKS; do
            # Only <name>/<skill> pairs of a-z, 0-9 and single dashes, so no
            # link lands outside ~/.agents/skills
            [[ \"$link\" =~ ^[a-z0-9]+(-[a-z0-9]+)*/[a-z0-9]+(-[a-z0-9]+)*$ ]] || continue
            ln -sfnT \"/aishell/playbooks/${link%%/*}/skills/${link#*/}\" \"$HOME/.agents/skills/${link#*/}\"
        done
    fi
}

# The writes under ~ the Sandbox user can make anyway, run as the Sandbox
# user, so a mounted ~/.gitconfig or ~/.bashrc gets its lines without root
# writing into a mount. $1 is the working directory, $2 the command's first
# word.
user_setup() {
    local alias_file=\"$HOME/.bash_aliases\" var cmd name

    # Symlink ~/.m2/repository to the shared Maven cache so bbin (which calls
    # tools.deps with -Srepro and writes to the default ~/.m2/repository) finds
    # the pre-warmed deps. Only when $HOME/.m2 does not already exist, which
    # preserves any user-supplied bind mount (host ~/.m2 -> container) and
    # avoids leaking a container-only symlink onto the host filesystem.
    if [ ! -e \"$HOME/.m2\" ]; then
        mkdir -p \"$HOME/.m2\"
        ln -sfn /usr/local/share/m2 \"$HOME/.m2/repository\"
    fi

    # Configure git safe.directory to trust the mounted project path (GIT-02)
    if [ -n \"$1\" ]; then
        git config --global --add safe.directory \"$1\"
    fi

    # Source custom bashrc if starting bash
    if [ \"$2\" = \"/bin/bash\" ] || [ \"$2\" = \"bash\" ]; then
        if ! grep -q \"source /etc/bash.aishell\" \"$HOME/.bashrc\" 2>/dev/null; then
            echo \"source /etc/bash.aishell\" >> \"$HOME/.bashrc\"
        fi
    fi

    # Generate harness aliases for interactive shell use
    # Mirrors what 'aishell <harness>' does with config defaults
    : > \"$alias_file\"
    for var in \"${!HARNESS_ALIAS_@}\"; do
        cmd=\"${!var}\"
        if [ -n \"$cmd\" ]; then
            name=\"${var##*_}\"
            name=\"$(echo \"$name\" | tr 'A-Z' 'a-z')\"
            echo \"alias $name='$cmd'\" >> \"$alias_file\"
        fi
    done

    # Ensure aliases are sourced from bashrc
    if ! grep -q \".bash_aliases\" \"$HOME/.bashrc\" 2>/dev/null; then
        echo '[ -f ~/.bash_aliases ] && . ~/.bash_aliases' >> \"$HOME/.bashrc\"
    fi

    link_playbook_skills
}

as_root_clean /bin/bash -c \"set -e
$(declare -f mount_points in_mount chown_tree link_claude_add_dir root_setup)
root_setup\"

as_user /bin/bash -c \"set -e
$(declare -f link_playbook_skills user_setup)
\"'user_setup \"$@\"' user_setup \"$WORKDIR\" \"${1:-}\"

export HOME=$USER_HOME

# Add harness bin directories to PATH if they exist
export PATH=\"$HOME/.local/bin:${BABASHKA_BBIN_BIN_DIR:-/usr/local/share/bbin/bin}:/usr/local/bin:$PATH\"

# Volume-mounted harness tools PATH configuration
if [ -d \"/tools/npm/bin\" ]; then
  export PATH=\"/tools/npm/bin:$PATH\"
  export NODE_PATH=\"/tools/npm/lib/node_modules\"
fi

if [ -d \"/tools/bin\" ]; then
  export PATH=\"/tools/bin:$PATH\"
fi

# Suppress Claude Code npm vs native installer warning (npm install still works)
export DISABLE_INSTALLATION_CHECKS=1

# Execute pre-start command if specified (PRE-01, PRE-02, PRE-03)
# Runs as developer user so caches (.m2, .npm, etc.) go to the right place
# Use sudo in pre_start if root is needed for specific commands
if [[ -n \"${PRE_START:-}\" ]]; then
    # Subshell, backgrounded with &, captures pre_start exit code and writes
    # the corresponding sentinel. The subshell survives the entrypoint's
    # exec below: the launching shell is replaced by the foreground
    # command, the subshell is re-parented to PID 1, and continues running
    # until pre_start finishes.
    #
    # set +e is mandatory here. The entrypoint declares set -e at the
    # top of the script, which is inherited by the subshell; without
    # disabling it, a non-zero gosu exit would abort the subshell before
    # the if/else runs, and no failed sentinel would ever be written.
    (
      set +e
      as_user sh -c \"$PRE_START\" > /tmp/pre-start.log 2>&1
      ec=$?
      if [ $ec -eq 0 ]; then
        as_root_clean touch /tmp/pre-start.done
      else
        echo \"$ec\" > /tmp/pre-start.failed
      fi
    ) &
fi

# Validate TERM has terminfo entry; fallback to xterm-256color if missing.
# infocmp runs as the Sandbox user: TERM and TERMINFO come from the container
# env.
if [ -x /usr/bin/infocmp ] && ! as_user /usr/bin/infocmp \"$TERM\" >/dev/null 2>&1; then
    export TERM=xterm-256color
fi

# Set UTF-8 locale for proper Unicode rendering
export LANG=C.UTF-8
export LC_ALL=C.UTF-8

# Entrypoint setup complete: touch the sentinel before exec so the probe
# in docker/bootstrap.clj can flip :ready true. Placed after the pre_start
# & launch so it never blocks on pre_start (the launch itself is sync; only
# the subshell body runs in the background).
as_root_clean /bin/sh -c 'touch /tmp/aishell.entrypoint-done && chown \"$USER_ID:$GROUP_ID\" /tmp/aishell.entrypoint-done'

# Execute command as developer user
exec \"$GOSU\" \"$USER_ID:$GROUP_ID\" \"$@\"
")

(def bashrc-content
  "# /etc/bash.aishell - Custom shell configuration for aishell containers

# UTF-8 locale for Unicode character support (statusline, symbols)
# C.UTF-8 is available by default in Debian without installing locales package
export LANG=C.UTF-8
export LC_ALL=C.UTF-8

# Limit directory depth in prompt (shows .../parent/current instead of full path)
export PROMPT_DIRTRIM=2

# Custom prompt: [aishell] ~/project $
# Cyan [aishell] prefix, then working directory, then $
export PS1='\\[\\033[0;36m\\][aishell]\\[\\033[0m\\] \\w \\$ '

# Useful aliases
alias ll='ls -la'
alias la='ls -A'

# Ensure colors in common commands
alias ls='ls --color=auto'
alias grep='grep --color=auto'

# Set editor
export EDITOR=vim
export VISUAL=vim

# History settings
export HISTSIZE=10000
export HISTFILESIZE=20000
export HISTCONTROL=ignoreboth:erasedups

# Source harness aliases if available
if [ -f ~/.bash_aliases ]; then
    . ~/.bash_aliases
fi
")

(def profile-d-script
  "# /etc/profile.d/aishell.sh - Login shell environment for aishell containers
# Sourced by /etc/profile on login shell startup (new shell sessions, ssh, etc.)
# Ensures harness tools and shell customizations persist across shell sessions.
# Critical for 'aishell attach' which starts a login shell via docker exec.

# User local bin (native tool installations like Claude Code)
export PATH=\"$HOME/.local/bin:$PATH\"

# Shared bbin install dir (build-time and runtime installs land here)
export PATH=\"${BABASHKA_BBIN_BIN_DIR:-/usr/local/share/bbin/bin}:$PATH\"

# Volume-mounted harness tools PATH configuration
if [ -d \"/tools/npm/bin\" ]; then
  export PATH=\"/tools/npm/bin:$PATH\"
  export NODE_PATH=\"/tools/npm/lib/node_modules\"
fi

if [ -d \"/tools/bin\" ]; then
  export PATH=\"/tools/bin:$PATH\"
fi

# Suppress Claude Code npm vs native installer warning
export DISABLE_INSTALLATION_CHECKS=1

# Source shell customizations (prompt, aliases, locale)
if [ -f \"/etc/bash.aishell\" ]; then
  . /etc/bash.aishell
fi

# Source harness aliases for login shells
if [ -f \"$HOME/.bash_aliases\" ]; then
  . \"$HOME/.bash_aliases\"
fi
")

(def etc-profile-content
  "# /etc/profile: system-wide .profile file for the Bourne shell (sh(1))
# and Bourne compatible shells (bash(1), ksh(1), ash(1), ...).
#
# Customized for aishell. Upstream Debian unconditionally resets PATH for
# non-root login shells, which silently discards any ENV PATH overrides set
# by images extending aishell:foundation (e.g. a downstream JDK install).
# We only apply the default when PATH is empty, which in a container only
# happens if something explicitly unsets it.

if [ -z \"${PATH:-}\" ]; then
  if [ \"$(id -u)\" -eq 0 ]; then
    PATH=\"/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin\"
  else
    PATH=\"/usr/local/bin:/usr/bin:/bin:/usr/local/games:/usr/games\"
  fi
  export PATH
fi

if [ \"${PS1-}\" ]; then
  if [ \"${BASH-}\" ] && [ \"$BASH\" != \"/bin/sh\" ]; then
    # The file bash.bashrc already sets the default PS1.
    # PS1='\\h:\\w\\$ '
    if [ -f /etc/bash.bashrc ]; then
      . /etc/bash.bashrc
    fi
  else
    if [ \"$(id -u)\" -eq 0 ]; then
      PS1='# '
    else
      PS1='$ '
    fi
  fi
fi

if [ -d /etc/profile.d ]; then
  for i in /etc/profile.d/*.sh; do
    if [ -r $i ]; then
      . $i
    fi
  done
  unset i
fi
")

(def foundation-content
  "Concatenation of every file baked into the Foundation image at build
   time: the Dockerfile plus the files `write-build-files` writes and the
   Dockerfile COPYs in.

   Hashing this (rather than just `foundation-dockerfile`) is what lets cache
   invalidation pick up an entrypoint or bashrc edit. A new COPY in the
   Dockerfile needs its template appended here too, or edits to that file
   leave the hash unchanged."
  (str foundation-dockerfile
       entrypoint-script
       bashrc-content
       profile-d-script
       etc-profile-content))
