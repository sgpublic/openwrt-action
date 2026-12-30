#!/bin/bash
#
# Copyright (c) 2019-2020 P3TERX <https://p3terx.com>
#
# This is free software, licensed under the MIT License.
# See /LICENSE for more information.
#
# https://github.com/P3TERX/Actions-OpenWrt
# File name: diy-part1.sh
# Description: OpenWrt DIY script part 1 (Before Update feeds)
set -e

github_latest_release_via_web() {
  local slug="$1"
  local result status url
  result=$(curl -sSLI --retry 3 --retry-all-errors --max-time 30 \
    -o /dev/null -w '%{http_code}\n%{url_effective}' \
    "https://github.com/$slug/releases/latest") || return 1
  status="${result%%$'\n'*}"
  url="${result#*$'\n'}"

  case "$status" in
    200) ;;
    *)
      echo "error: GitHub releases page returned HTTP $status for $slug" >&2
      return 1
      ;;
  esac

  python3 -c '
import sys
from urllib.parse import unquote, urlparse

path = urlparse(sys.argv[1]).path.rstrip("/")
marker = "/releases/tag/"
idx = path.find(marker)
if idx != -1:
    tag = unquote(path[idx + len(marker):])
    if not tag or "\n" in tag or "\0" in tag:
        sys.exit("Invalid GitHub release tag in redirect URL")
    print(tag)
elif path.endswith("/releases"):
    pass
else:
    sys.exit(f"Unexpected GitHub releases redirect URL: {sys.argv[1]}")
' "$url"
}

github_latest_release() {
  local repo="${1%/}"
  if [[ ! "${repo%.git}" =~ ^(https://github\.com/|git@github\.com:)([A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+)$ ]]; then
    echo "error: latest-release requires a GitHub repository: $1" >&2
    return 1
  fi
  local slug="${BASH_REMATCH[2]}"
  local response
  local token="${GITHUB_TOKEN:-${GH_TOKEN:-}}"

  if command -v gh >/dev/null 2>&1 && gh auth token -h github.com >/dev/null 2>&1; then
    local err_file status_err
    err_file=$(mktemp) || return 1
    if response=$(gh api -H "Accept: application/vnd.github+json" "repos/$slug/releases/latest" 2>"$err_file"); then
      rm -f "$err_file"
    else
      status_err=$(cat "$err_file")
      rm -f "$err_file"
      if [[ "$status_err" == *"(HTTP 404)"* ]]; then
        # 仓库不可访问时也会返回 404，先确认仓库存在再回退。
        gh api -H "Accept: application/vnd.github+json" "repos/$slug" >/dev/null 2>&1 || return 1
        return 0
      fi
      if [[ "$status_err" == *"(HTTP 403)"* ]]; then
        # API 限流时改用网页重定向，不消耗 API 配额。
        github_latest_release_via_web "$slug"
        return
      fi
      echo "error: gh api failed for $slug: $status_err" >&2
      return 1
    fi
  elif [ -n "$token" ]; then
    local -a headers=(
      -H "Accept: application/vnd.github+json"
      -H "Authorization: Bearer $token"
    )
    local status
    response=$(curl -sSL --retry 3 --retry-all-errors --max-time 30 "${headers[@]}" \
      -w '\n%{http_code}' "https://api.github.com/repos/$slug/releases/latest") || return 1
    status="${response##*$'\n'}"
    case "$status" in
      200) response="${response%$'\n'*}" ;;
      404)
        # 仓库不可访问时也会返回 404，先确认仓库存在再回退。
        curl -fsSL --retry 3 --retry-all-errors --max-time 30 "${headers[@]}" \
          -o /dev/null "https://api.github.com/repos/$slug" || return 1
        return 0
        ;;
      403)
        # API 限流时改用网页重定向，不消耗 API 配额。
        github_latest_release_via_web "$slug"
        return
        ;;
      *)
        echo "error: GitHub releases API returned HTTP $status for $slug" >&2
        return 1
        ;;
    esac
  else
    # 无 gh 且无 token 时直接走网页重定向，避免未鉴权 API 的 60 次/小时限流。
    github_latest_release_via_web "$slug"
    return
  fi

  python3 -c '
import json, sys
tag = json.load(sys.stdin).get("tag_name")
if not isinstance(tag, str) or not tag or "\n" in tag or "\0" in tag:
    sys.exit("Invalid GitHub release tag_name")
print(tag)
' <<< "$response"
}

git_clone() {
  local repo="$1"
  local dir="$2"
  local ref="${3-latest-release}"

  if [ "$ref" = "latest-release" ]; then
    if ! ref=$(github_latest_release "$repo"); then
      echo "error: failed to resolve latest-release for $repo" >&2
      return 1
    fi
    local refspec=HEAD
    if [ -n "$ref" ]; then
      git check-ref-format "refs/tags/$ref" || return 1
      echo "==> $repo -> $dir (latest-release: $ref)"
      # 精确拉取发布标签，避免误用同名分支。
      refspec="refs/tags/$ref:refs/tags/$ref"
    else
      echo "==> $repo -> $dir (no release, using default branch)"
    fi
    if [ ! -d "$dir/.git" ]; then
      git init -q "$dir" || return 1
      git -C "$dir" remote add origin "$repo" || return 1
    fi
    git -C "$dir" fetch --depth=1 origin "$refspec" || return 1
    git -C "$dir" checkout -f --detach FETCH_HEAD
    return
  fi

  echo "==> $repo -> $dir ${ref:+($ref)}"

  if [ -d "$dir/.git" ]; then
    echo "git repo exists, try update"
    git -C "$dir" fetch --tags origin

    if [ -n "$ref" ]; then
      if git -C "$dir" show-ref --verify --quiet "refs/remotes/origin/$ref"; then
        echo "checkout remote branch: $ref"
        git -C "$dir" checkout -B "$ref" "origin/$ref"
        git -C "$dir" reset --hard "origin/$ref"
      elif git -C "$dir" show-ref --verify --quiet "refs/tags/$ref"; then
        echo "checkout tag: $ref"
        git -C "$dir" checkout -f "tags/$ref"
      elif git -C "$dir" rev-parse --verify --quiet "$ref^{commit}" >/dev/null; then
        echo "checkout commit: $ref"
        git -C "$dir" checkout -f "$ref"
      else
        echo "error: ref not found: $ref"
        return 1
      fi
    else
      local current_branch
      current_branch=$(git -C "$dir" symbolic-ref --short -q HEAD || true)
      if [ -n "$current_branch" ] && git -C "$dir" show-ref --verify --quiet "refs/remotes/origin/$current_branch"; then
        git -C "$dir" fetch origin "$current_branch"
        git -C "$dir" reset --hard "origin/$current_branch"
      else
        echo "HEAD is detached and no ref specified, skip update"
      fi
    fi
  else
    echo "git repo not exists or invalid, try clone"
    rm -rf "$dir"

    if [ -z "$ref" ]; then
      git clone --depth=1 "$repo" "$dir"
    else
      # 先尝试按 branch/tag 浅克隆
      if git clone --depth=1 --branch "$ref" "$repo" "$dir" 2>/dev/null; then
        :
      else
        # 说明大概率是 commit id，退回普通 clone 再 checkout
        git clone "$repo" "$dir"
        git -C "$dir" fetch --tags origin
        git -C "$dir" checkout -f "$ref"
      fi
    fi
  fi
}

set -v

# 修改标准目录，本地构建按变体隔离中间文件
cache_dir="${FLAVOR_CACHE_DIR:-/var/cache/openwrt}"
sed -i -E "s|/var/cache/openwrt(/builds/[^/]+)?/staging_dir|$cache_dir/staging_dir|g; s|\\\$\\(TOPDIR\\)/staging_dir|$cache_dir/staging_dir|g" rules.mk
mkdir -p "$cache_dir/staging_dir"
rm -f ./staging_dir
ln -sf "$cache_dir/staging_dir" ./staging_dir

sed -i -E "s|/var/cache/openwrt(/builds/[^/]+)?/build_dir|$cache_dir/build_dir|g; s|\\\$\\(TOPDIR\\)/build_dir|$cache_dir/build_dir|g" rules.mk
mkdir -p "$cache_dir/build_dir"
rm -f ./build_dir
ln -sf "$cache_dir/build_dir" ./build_dir

mkdir -p "$cache_dir/binary"
rm -f ./bin
ln -sf "$cache_dir/binary" ./bin

mkdir -p /var/cache/openwrt/download
mkdir -p /var/cache/openwrt/mirror
mkdir -p /var/cache/openwrt/ccache
mkdir -p /var/cache/openwrt/log
