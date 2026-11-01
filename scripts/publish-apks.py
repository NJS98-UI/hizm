#!/usr/bin/env python3
"""一键发版：Release + 资产 + 仓内 APK 快照 + 官网版本同步。
用法: GH_TOKEN=xxx python3 scripts/publish-apks.py [--tag v1.0.xxxxx] [--site] [--repo canfunan/seagull-apks]
幂等：同 tag 重跑=替换资产；不传 --tag 用 v1.0.<git短哈希>。
"""
import argparse, base64, hashlib, json, os, re, subprocess, sys, time, urllib.request, urllib.error
from datetime import date

API = "https://api.github.com"
UP = "https://uploads.github.com"
APKS = [("SeagullLauncher.apk", "app/out/SeagullLauncher.apk"),
        ("SeagullLicAdmin.apk", "admin/out/SeagullLicAdmin.apk")]

def req(m, u, tok, body=None, raw=False, ctype="application/json"):
    data = body if raw else (json.dumps(body).encode() if body is not None else None)
    r = urllib.request.Request(u, data=data, method=m, headers={
        "Authorization": f"token {tok}", "Accept": "application/vnd.github+json",
        "User-Agent": "seagull-publish", "Content-Type": ctype})
    last = None
    for i in range(4):
        try:
            with urllib.request.urlopen(r, timeout=90) as resp:
                t = resp.read()
                if raw: return resp.status, t
                s = t.decode()
                return resp.status, (json.loads(s) if s[:1] in "{[" else s)
        except urllib.error.HTTPError as e:
            if e.code < 500 and e.code != 403: return e.code, e.read().decode()[:400]
            last = e; time.sleep(2 ** i)
        except Exception as e:
            last = e; time.sleep(2 ** i)
    raise SystemExit(f"NET FAIL {m} {u}: {last}")

def git_short():
    return subprocess.check_output(["git", "rev-parse", "--short", "HEAD"], text=True).strip()

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--tag"); ap.add_argument("--site", action="store_true")
    ap.add_argument("--repo", default="canfunan/seagull-apks")
    ap.add_argument("--site-repo", default="canfunan/canfunan.github.io")
    a = ap.parse_args()
    tok = os.environ.get("GH_TOKEN")
    if not tok: raise SystemExit("缺 GH_TOKEN 环境变量（PAT，repo 权限；不要写进文件）")
    tag = a.tag or f"v1.0.{git_short()}"
    for _, p in APKS:
        if not os.path.exists(p): raise SystemExit(f"缺产物 {p}，先构建")
    print(f"== 发版 {tag} -> {a.repo}")

    # 1. Release（已存在则复用）
    st, rel = req("POST", f"{API}/repos/{a.repo}/releases", tok, {
        "tag_name": tag, "target_commitish": "main", "name": tag,
        "body": f"海鸥桌面 {tag}\n\n固定直链：\n- https://github.com/{a.repo}/releases/latest/download/SeagullLauncher.apk\n- https://github.com/{a.repo}/releases/latest/download/SeagullLicAdmin.apk"})
    if st == 201: print("release created", rel["id"])
    else:
        st, rel = req("GET", f"{API}/repos/{a.repo}/releases/tags/{tag}", tok)
        if st != 200: raise SystemExit(f"release fail: {st} {rel}")
        print("release reuse", rel["id"])

    # 2. 资产（同名先删再传）
    st, assets = req("GET", f"{API}/repos/{a.repo}/releases/{rel['id']}/assets", tok)
    for name, p in APKS:
        for x in assets:
            if x["name"] == name: req("DELETE", f"{API}/repos/{a.repo}/releases/assets/{x['id']}", tok); time.sleep(1)
        data = open(p, "rb").read()
        st2, _ = req("POST", f"{UP}/repos/{a.repo}/releases/{rel['id']}/assets?name={name}",
                     tok, data, raw=True, ctype="application/vnd.android.package-archive")
        print(f"asset {name} {st2} sha256={hashlib.sha256(data).hexdigest()[:16]}")

    # 3. 仓内 APK 快照提交（main）
    st, ref = req("GET", f"{API}/repos/{a.repo}/git/ref/heads/main", tok)
    head = ref["object"]["sha"]
    st, c = req("GET", f"{API}/repos/{a.repo}/git/commits/{head}", tok)
    entries = []
    for name, p in APKS:
        data = open(p, "rb").read()
        st, b = req("POST", f"{API}/repos/{a.repo}/git/blobs", tok,
                    {"content": base64.b64encode(data).decode(), "encoding": "base64"})
        entries.append({"path": name, "mode": "100644", "type": "blob", "sha": b["sha"]})
    st, t = req("POST", f"{API}/repos/{a.repo}/git/trees", tok, {"base_tree": c["tree"]["sha"], "tree": entries})
    st, nc = req("POST", f"{API}/repos/{a.repo}/git/commits", tok,
                 {"message": f"apk: {tag}", "tree": t["sha"], "parents": [head]})
    st, _ = req("PATCH", f"{API}/repos/{a.repo}/git/refs/heads/main", tok, {"sha": nc["sha"]})
    print("main ->", nc["sha"][:9])

    # 4. 官网版本号/日期同步（download/index.html 首处）
    if a.site:
        st, d = req("GET", f"{API}/repos/{a.site_repo}/contents/download/index.html?ref=main", tok)
        html = base64.b64decode(d["content"]).decode()
        today = date.today().isoformat()
        html2 = re.sub(r"v1\.0\.[0-9a-f]+", tag, html, count=1)
        html2 = re.sub(r"20\d{2}-\d{2}-\d{2}", today, html2, count=1)
        if html2 != html:
            st, _ = req("PUT", f"{API}/repos/{a.site_repo}/contents/download/index.html", tok, {
                "message": f"download: 同步 {tag} ({today})",
                "content": base64.b64encode(html2.encode()).decode(), "sha": d["sha"]})
            print("site synced", st)
        else:
            print("site: 版本/日期已是最新，未改动")
    print("== DONE")

if __name__ == "__main__":
    main()
