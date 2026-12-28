import os
import sys
import json
import hashlib
import subprocess
from datetime import date

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from changelog_builder import build_changelog, previous_tag  # noqa: E402

REPO_DIR = os.path.abspath(os.path.join(os.path.dirname(os.path.abspath(__file__)), ".."))

def get_apk_meta(apk_path):
    with open(apk_path, 'rb') as f:
        data = f.read()
    md5 = hashlib.md5(data).hexdigest()
    sha256 = hashlib.sha256(data).hexdigest()
    bytes_len = len(data)
    size_mb = f"{bytes_len / (1024 * 1024):.1f} MB"
    return md5, sha256, bytes_len, size_mb

def main():
    apk_path = "output/BinyueCool2022.apk"
    if not os.path.exists(apk_path):
        print(f"Error: {apk_path} not found")
        sys.exit(1)

    md5, sha256, bytes_len, size_mb = get_apk_meta(apk_path)
    tag_name = os.environ.get("TAG_NAME", "")
    env_version_name = os.environ.get("VERSION_NAME", "").strip()
    env_version_code = os.environ.get("VERSION_CODE", "").strip()
    version_name = env_version_name or "0.0.0"
    version_code = int(env_version_code) if env_version_code.isdigit() else 0
    today = date.today().isoformat()

    # 版本号唯一权威来源：Tag（与 .github/workflows/ci.yml 的注入公式 100% 同源）
    # 专用版自有产品线，版本号从 1.0.0 从头起算，不再延续老库 1.8.x 序列。
    #   公式：(主*100000 + 次*1000 + 修订) * 100 + 序号，正式版序号固定 99。
    #   【2026-12-28】修订号位放宽到 3 位（1.0.138 已超过 100，老公式会把 1.1.0 算成降级）。
    # 【2026-12-10】测试版通道已整体删除：只认 binyue-cool-vX.Y.Z 三段号正式 Tag。
    if tag_name:
        if not tag_name.startswith("binyue-cool-v"):
            print(f"!! [FAIL] 本库只发正式版，Tag 必须以 binyue-cool-v 开头，当前: {tag_name}")
            sys.exit(1)
        clean_tag = tag_name[len("binyue-cool-v"):].strip()
        parts = clean_tag.split(".")
        if len(parts) == 3:
            try:
                maj, mi, pa = int(parts[0]), int(parts[1]), int(parts[2])
                derived_code = (maj * 100000 + mi * 1000 + pa) * 100 + 99
                derived_name = f"{maj}.{mi}.{pa}"
                # 与 CI 注入进 build.gradle 的值交叉校验，两者必须完全一致
                if env_version_code.isdigit() and int(env_version_code) != derived_code:
                    print(f"!! [FAIL] 版本号契约失衡：CI 注入 versionCode={env_version_code}，"
                          f"按 Tag {tag_name} 推导应为 {derived_code}。拒绝发布以杜绝幻影升级。")
                    sys.exit(1)
                version_code = derived_code
                version_name = derived_name
            except Exception as e:
                print(f">> Warn: 版本号推导失败，回退使用环境变量值: {e}")
        else:
            print(f"!! [FAIL] 正式版 Tag 必须为三段号 binyue-cool-vX.Y.Z，当前: {tag_name}")
            sys.exit(1)

    print(f">> Executing publish metadata: tag={tag_name}, ver={version_name}, code={version_code}")

    # 更新说明必须与本次版本同源生成（手写覆盖文件优先，其次真实提交记录），
    # 严禁在此硬编码固定文案 —— 否则每次发版都会带出过期的历史更新内容。
    changelog_text = build_changelog(tag_name, REPO_DIR, previous_tag(tag_name, REPO_DIR)) if tag_name else (
        "本版本改动详见仓库提交记录"
    )
    print(f">> changelog 已按真实改动生成 ({len(changelog_text)} 字符)")
    with open("/tmp/release_changelog.txt", "w", encoding="utf-8") as f:
        f.write(changelog_text)

    meta = {
        "version": version_name,
        "version_code": version_code,
        "min_sdk": 28,
        "target_sdk": 28,
        "package_name": "app.onepve.geely2022",
        "size": size_mb,
        "bytes": bytes_len,
        "md5": md5,
        "sha256": sha256,
        "download_url": f"https://dl.onepve.com/BinyueCool2022/BinyueCool2022.apk?v={version_name}",
        "changelog": changelog_text,
        "release_date": today
    }
    with open("/tmp/version.json", "w", encoding="utf-8") as f:
        json.dump(meta, f, ensure_ascii=False, indent=2)
    print(">> /tmp/version.json generated.")

    # 【专用版】商城 apps.json 与全国油价均为两版共享资产，由老库（缤越助手）统一维护。
    # 本仓库只发布自身 APK 与版本元数据，绝不写共享文件，避免两库并发覆盖。
    # 【专用版】不生成 oil-price.json：油价数据由云端 Worker 统一写入 R2，本库只出自身元数据。

if __name__ == "__main__":
    main()