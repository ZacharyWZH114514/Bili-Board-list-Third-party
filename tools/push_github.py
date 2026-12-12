"""把本地工程同步到 GitHub（blob/tree/commit/ref 全走 REST，不依赖 git 命令行）。

为什么要这么写：这台机器上没装 git，而 GitHub 的 git 数据接口允许直接构造
tree 并提交。做法是「按内容哈希增量」：
  1. 取远端 HEAD 的 tree，得到 path -> blob sha；
  2. 遍历本地文件，算 git blob sha1（sha1("blob <len>\\0" + content)）；
  3. 只上传内容变了 / 新增的文件，删除远端有、本地没有的文件；
  4. 用 base_tree 建新 tree -> 新 commit -> 更新 ref。

用法：
  python push_github.py <token> "<commit message>" [--dry]
"""

import hashlib
import json
import os
import re
import sys
import time
import urllib.error
import urllib.request

REPO = "ZacharyWZH114514/Bili-Board-list-Third-party"
ROOT = r"D:\DSH\DSH\BiliBoard"

# 不往仓库里放的东西：构建产物、本机配置、缓存、工具链
EXCLUDE_DIRS = {
    ".gradle", ".gradle-home", ".android-home", ".kotlin", ".tmp", ".idea",
    ".tools", "build", "app/build", "tools/bin", "shots", ".git",
    ".dsh-project-memory",
}
EXCLUDE_FILES = {
    "local.properties", "app/release/app-release.apk", ".DS_Store",
}
EXCLUDE_SUFFIX = (".apk", ".aab", ".log", ".iml")


def api(path, token, method="GET", payload=None, raw=False):
    url = "https://api.github.com" + path
    data = None
    headers = {
        "Authorization": "token " + token,
        "User-Agent": "VocaloidList-push",
        "Accept": "application/vnd.github+json",
    }
    if payload is not None:
        data = json.dumps(payload).encode("utf-8")
        headers["Content-Type"] = "application/json"
    req = urllib.request.Request(url, data=data, headers=headers, method=method)
    with urllib.request.urlopen(req, timeout=90) as r:
        body = r.read()
        return body if raw else json.loads(body.decode("utf-8"))


SANITIZE = {
    # gradle.properties 里带 -Djava.io.tmpdir=<本机绝对路径>，不能原样推到公开仓库
    "gradle.properties": lambda text: re.sub(r"\s*-Djava\.io\.tmpdir=\S+", "", text),
}


def read_for_upload(rel, full):
    with open(full, "rb") as f:
        data = f.read()
    fix = SANITIZE.get(rel)
    if fix is None:
        return data
    text = data.decode("utf-8", "replace")
    return fix(text).encode("utf-8")


def blob_sha(path):
    data = read_for_upload(os.path.relpath(path, ROOT).replace("\\", "/"), path)
    header = ("blob %d\0" % len(data)).encode("utf-8")
    h = hashlib.sha1(header + data)
    return h.hexdigest()


def walk_local():
    out = {}
    for dirpath, dirnames, filenames in os.walk(ROOT):
        rel_dir = os.path.relpath(dirpath, ROOT).replace("\\", "/")
        if rel_dir == ".":
            rel_dir = ""
        dirnames[:] = [
            d for d in dirnames
            if (rel_dir + "/" + d if rel_dir else d) not in EXCLUDE_DIRS and d not in EXCLUDE_DIRS
        ]
        for name in filenames:
            rel = (rel_dir + "/" + name) if rel_dir else name
            if rel in EXCLUDE_FILES or name in EXCLUDE_FILES:
                continue
            if name.endswith(EXCLUDE_SUFFIX):
                continue
            out[rel] = os.path.join(dirpath, name)
    return out


def main():
    token = sys.argv[1]
    message = sys.argv[2] if len(sys.argv) > 2 else "update"
    dry = "--dry" in sys.argv

    ref = api("/repos/%s/git/ref/heads/main" % REPO, token)
    head = ref["object"]["sha"]
    print("HEAD", head)

    tree = api("/repos/%s/git/trees/%s?recursive=1" % (REPO, head), token)
    remote = {e["path"]: e["sha"] for e in tree["tree"] if e["type"] == "blob"}
    print("远端文件", len(remote))

    local = walk_local()
    print("本地文件", len(local))

    changed, deleted = [], []
    for rel, full in sorted(local.items()):
        sha = blob_sha(full)
        if remote.get(rel) != sha:
            changed.append((rel, full, sha))
    for rel in sorted(remote):
        if rel not in local:
            deleted.append(rel)

    print("需要上传", len(changed), "删除", len(deleted))
    for rel, _, _ in changed[:40]:
        print("   +", rel)
    if len(changed) > 40:
        print("   ... 还有", len(changed) - 40, "个")
    for rel in deleted[:20]:
        print("   -", rel)

    if dry:
        return

    entries = []
    for i, (rel, full, sha) in enumerate(changed):
        content = read_for_upload(rel, full)
        blob = api("/repos/%s/git/blobs" % REPO, token, "POST", {
            "content": __import__("base64").b64encode(content).decode("ascii"),
            "encoding": "base64",
        })
        entries.append({"path": rel, "mode": "100644", "type": "blob", "sha": blob["sha"]})
        if (i + 1) % 20 == 0:
            print("  已上传", i + 1)
        time.sleep(0.05)

    for rel in deleted:
        entries.append({"path": rel, "mode": "100644", "type": "blob", "sha": None})

    if not entries:
        print("没有变化")
        return

    new_tree = api("/repos/%s/git/trees" % REPO, token, "POST", {
        "base_tree": head,
        "tree": entries,
    })
    commit = api("/repos/%s/git/commits" % REPO, token, "POST", {
        "message": message,
        "tree": new_tree["sha"],
        "parents": [head],
    })
    api("/repos/%s/git/refs/heads/main" % REPO, token, "PATCH", {"sha": commit["sha"]})
    print("已推送 commit", commit["sha"])


if __name__ == "__main__":
    main()
